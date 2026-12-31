package dev.samuelq.gpx.data.record

import android.app.Service
import android.content.Intent
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
import dev.samuelq.gpx.GpxApplication
import dev.samuelq.gpx.BuildConfig
import dev.samuelq.gpx.R
import dev.samuelq.gpx.data.share.SharingPhase
import dev.samuelq.gpx.core.analysis.OffTrackEvent
import dev.samuelq.gpx.core.analysis.OffTrackMonitor
import dev.samuelq.gpx.core.analysis.TrackAnalyzer
import dev.samuelq.gpx.core.analysis.distanceToTrackMeters
import dev.samuelq.gpx.core.model.TrackPoint
import dev.samuelq.gpx.core.model.TrackPoints
import dev.samuelq.gpx.data.settings.AutoPause
import dev.samuelq.gpx.data.track.RouteColor
import dev.samuelq.gpx.data.track.TrackLabel
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Foreground service owning a recording; commands arrive as intents from [RecordingController]. */
class RecordingService : Service() {

    private val container get() = (application as GpxApplication).container
    private val controller get() = container.recordingController

    /** All fields below and the WAL are confined to this; IO since each fix is a flushed write. */
    private val recorder = Dispatchers.IO.limitedParallelism(1)

    /** A failed write ends the recording rather than the process. */
    private val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + recorder + CoroutineExceptionHandler { _, e ->
            Log.e(TAG, "Recording failed", e)
            scope.launch { fail() }
        },
    )

    /** Commands suspend and must not interleave. */
    private val commands = Mutex()

    private val notifications = RecordingNotifications(this)

    /** Non-null while paused too, so a START then can't reopen the WAL over the recording. */
    private var session: RecordingSession? = null
    private var collection: Job? = null
    private var wal: RecordingWal? = null

    /** The saved track this recording carries on, which Stop writes over; null for a recording of its own. */
    private var continuingRow: Long? = null

    /** Keeps the duration moving between fixes. */
    private var ticker: Job? = null

    /** Judges each fix against the followed track; confined to [recorder] like the rest. */
    private val offTrack = OffTrackMonitor(SystemClock::elapsedRealtime)
    private val offTrackAlerts = OffTrackAlerts(this)

    /** The followed track [offTrack] has been watching, so a different one starts it afresh. */
    private var offTrackFor: Long? = null

    private var cpuProbe: CpuProbe? = null
    private var cpuSampler: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A restart after the process died with a recording, which the launch has claimed.
        if (intent == null) {
            scope.launch {
                commands.withLock {
                    container.recordingRecovery.interrupted()?.let { notifyInterrupted(it) }
                    if (session == null) stopSelf(startId)
                }
            }
            // Never resume location sampling unasked.
            return START_NOT_STICKY
        }
        val action = intent.action
        // Immediately: a START queued behind a save would miss the startForegroundService deadline.
        if (action == ACTION_START && !notifications.startForeground(notificationContent())) {
            scope.launch {
                commands.withLock {
                    if (session == null) {
                        controller.emit(RecordingEvent.Failed(R.string.record_location_denied))
                        stopSelf(startId)
                    }
                }
            }
            return START_NOT_STICKY
        }
        scope.launch {
            commands.withLock {
                when (action) {
                    ACTION_START -> start(
                        resume = intent.getStringExtra(EXTRA_RESUME),
                        continueRow = intent.getLongExtra(EXTRA_CONTINUE, NO_ROW).takeIf { it != NO_ROW },
                    )
                    ACTION_PAUSE -> pause()
                    ACTION_RESUME -> resume()
                    ACTION_HOLD -> hold()
                    ACTION_RELEASE -> release()
                    ACTION_STOP -> stop(save = true, label = intent.label())
                    ACTION_DISCARD -> stop(save = false, label = intent.label())
                    ACTION_MARK_WAYPOINT -> session?.markWaypoint(Instant.now())
                    ACTION_WAYPOINT -> addWaypoint(intent.getStringExtra(EXTRA_WAYPOINT_NAME) ?: "")
                    ACTION_COLOR -> setColor(intent.getIntExtra(EXTRA_COLOR, 0))
                    ACTION_ACTIVITY -> setActivity(intent.getStringExtra(EXTRA_ACTIVITY).orEmpty())
                }
                // By id, so a START queued behind a stop still gets its recording.
                if (session == null) stopSelf(startId)
            }
        }
        // Restarted with no intent if the process dies, to say so.
        return START_STICKY
    }

    /**
     * [resume] names a claimed log to carry on rather than starting afresh. [continueRow] is a saved
     * track to add another leg to, which Stop then writes over instead of adding a track.
     */
    private suspend fun start(resume: String?, continueRow: Long?) {
        if (session != null) return
        session = RecordingSession(clock = SystemClock::elapsedRealtime)

        // Again: a preceding stop's finish() may have removed the first one.
        if (!notifications.startForeground(notificationContent())) {
            abandon(R.string.record_location_denied)
            return
        }

        val source = container.locationSource
        // With location off, requestLocationUpdates succeeds but never calls back.
        if (!source.isGpsEnabled) {
            abandon(R.string.record_location_off)
            return
        }

        val recovery = container.recordingRecovery
        cancelInterrupted()
        val continuing = continueRow?.let { container.trackRepository.forContinuing(it) }
        if (continueRow != null && continuing == null) {
            abandon(R.string.record_continue_failed)
            return
        }
        val resumed = if (resume != null) {
            when (val reopened = recovery.reopen(resume)) {
                is Reopened.Resumed -> reopened.recording
                is Reopened.TooOld -> {
                    // Again, without the Resume it can no longer take.
                    notifyInterrupted(reopened.recording)
                    abandon(R.string.record_resume_too_old)
                    return
                }
                Reopened.Gone -> {
                    abandon(R.string.record_resume_failed)
                    return
                }
            }
        } else if (continuing != null && continueRow != null) {
            // The saved track goes into the live log, so a crash from here on can be recovered, and carried on, too.
            if (!recovery.seedContinuation(continueRow, continuing)) {
                abandon(R.string.record_start_failed)
                return
            }
            null
        } else if (!recovery.claim()) {
            // Set aside any unsaved recording for recovery so this one starts from an empty log.
            abandon(R.string.record_start_failed)
            return
        } else {
            null
        }

        // A resumed or continued recording keeps the id it has; a fresh one gets its own, as the log's first line.
        val existingId = if (resumed != null) RecordingWal.trackId(recovery.liveLog) else continuing?.recordingId
        wal = RecordingWal.open(recovery.liveLog)
        continuingRow = RecordingWal.continuedRow(recovery.liveLog)
        session?.continuing = continuingRow != null
        val trackId = existingId ?: UUID.randomUUID().toString().also { wal?.appendTrackId(it) }
        session?.trackId = trackId
        if (resumed != null) {
            // Lost signal: a new segment, so nothing spans the gap.
            wal?.appendBreak()
            session?.continueFrom(resumed.track, resumed.profile.stats.distanceMeters)
            session?.let(::publishTrace)
        } else if (continuing != null) {
            session?.untouched = true
            // The seeded log already ends in a break, so nothing spans the time between the legs.
            session?.continueFrom(continuing.loaded.track, continuing.loaded.profile.stats.distanceMeters)
            session?.let(::publishTrace)
        }
        // Fixed now, so recolouring other tracks mid-recording doesn't move it; a resumed one keeps its own.
        val color = resumed?.track?.displayColor?.let(RouteColor::ofGarmin)
            ?: continuing?.color
            ?: container.trackRepository.nextColor()
        setColor(color.ordinal)
        // A resumed one keeps its own; else what the last recording was, so a repeat outing needs no tap.
        setActivity(
            resumed?.track?.type?.takeIf(String::isNotBlank)
                ?: continuing?.category?.takeIf(String::isNotBlank)
                ?: container.settingsRepository.lastRecordingCategory.value?.takeIf(String::isNotBlank)
                ?: ActivityPresets.DEFAULT.name,
        )

        publish()
        startTicker()
        startCpuProbe()
        collectFixes(source)
    }

    /** What the running collection asked the GPS for, to see when the auto-pause has lasted long enough to change it. */
    private var gpsIntervalMillis = GpsRate.MOVING_MILLIS

    private fun collectFixes(source: LocationSource, intervalMillis: Long = GpsRate.MOVING_MILLIS) {
        gpsIntervalMillis = intervalMillis
        collection = source
            .fixes(onAvailable = ::onLocationAvailable, intervalMillis = intervalMillis)
            .onEach { CpuTimers.time("recorder.onFix") { onFix(it) } }
            .launchIn(scope)
    }

    private fun abandon(@StringRes messageRes: Int) {
        controller.emit(RecordingEvent.Failed(messageRes))
        finish()
    }

    /** The log stopped taking writes. Whatever reached it stays on disk for recovery. */
    private fun fail() {
        if (session == null) return
        collection?.cancel()
        collection = null
        wal?.let { runCatching(it::close) }
        wal = null
        controller.emit(RecordingEvent.Failed(R.string.record_save_failed))
        finish()
        stopSelf()
    }

    private fun finish() {
        finishCpuProbe()
        endOffTrack()
        // The next outing shouldn't follow this one's track without being asked to.
        controller.stopFollowing()
        session = null
        continuingRow = null
        container.partialSender.clear()
        ticker?.cancel()
        ticker = null
        controller.update(RecordingState.Idle)
        controller.updateTrace(TrackPoints.EMPTY)
        notifications.remove()
    }

    /** Keeps recording, but says so since it otherwise looks like standing still. Called on the main thread. */
    private fun onLocationAvailable(available: Boolean) {
        scope.launch {
            val session = session ?: return@launch
            if (session.locationOff == !available) return@launch
            session.locationOff = !available
            if (!available) controller.emit(RecordingEvent.Failed(R.string.record_location_lost))
            publish()
            notifications.update(notificationContent())
        }
    }

    /** Stops watching and clears any alert, for a pause, an end, or a track no longer followed. */
    private fun endOffTrack() {
        offTrackFor = null
        offTrack.reset()
        offTrackAlerts.cancel()
        controller.updateFollowStatus(FollowStatus.Waiting)
    }

    /** From every raw fix, even ones the recording drops for being too close or auto-paused. */
    private fun checkFollowed(fix: TrackPoint) {
        val followed = controller.followed.value
        if (followed == null || followed.points.size == 0) {
            if (offTrackFor != null) endOffTrack()
            return
        }
        if (offTrackFor != followed.id) {
            endOffTrack()
            offTrackFor = followed.id
        }
        val settings = container.settingsRepository.settings.value
        val distance = distanceToTrackMeters(followed.points, fix.latitude, fix.longitude)
        when (val event = offTrack.onFix(distance, fix.accuracyMeters, settings.offTrackMeters.toDouble())) {
            is OffTrackEvent.WentOff -> offTrackAlerts.wentOff(followed.name, event.meters, settings.units)
            is OffTrackEvent.StillOff -> offTrackAlerts.update(followed.name, event.meters, settings.units)
            OffTrackEvent.Back -> offTrackAlerts.back()
            null -> Unit
        }
        controller.updateFollowStatus(
            when {
                offTrack.isOff -> FollowStatus.Off(OffTrackAlerts.roundedTo10(distance).toInt())
                // Not on it yet: heading for the start, which isn't straying.
                offTrack.isArmed -> FollowStatus.OnTrack
                else -> FollowStatus.Waiting
            },
        )
    }

    private fun onFix(fix: TrackPoint) {
        val session = session ?: return
        checkFollowed(fix)
        container.settingsRepository.settings.value.let {
            session.autoPauseMps = AutoPause.metersPerSecond(it.autoPauseLevel, it.units)
        }
        val point = session.onFix(fix)
        val event = session.takeAutoPause()
        // On the way back the line starts where it was last still, before the point that returned it.
        event?.opening?.forEach { wal?.append(it) }
        point?.let { fixed ->
            wal?.append(fixed)
            // Not for a continued track: the server already has its file, so it would ignore them.
            container.partialSender.onPoint(fixed, session.activity, session.trackId.takeIf { continuingRow == null })
            notifications.update(notificationContent())
            if (session.traceDue) {
                publishTrace(session)
                // With the line, so the first fix flips the status as the puck appears.
                publish()
            }
        }
        if (event != null) {
            event.closing?.let { wal?.append(it) }
            // Marked now, so a recovered file shows the break even if the app dies waiting.
            if (event.paused) wal?.appendBreak()
            publishTrace(session)
            publish()
            notifications.update(notificationContent())
        }
        // Otherwise the ticker publishes: fixes come about as often, but out of step with it.
    }

    /** While Stop's dialog is up, so the recording ends when Stop was tapped, not answered. */
    private fun hold() {
        val session = session ?: return
        session.hold(Instant.now())?.let { wal?.append(it) }
        publish()
        notifications.update(notificationContent())
    }

    private fun release() {
        session?.release()
        publish()
        notifications.update(notificationContent())
    }

    private fun addWaypoint(name: String) {
        val waypoint = session?.addWaypoint(name, Instant.now()) ?: return
        wal?.appendWaypoint(waypoint)
        publish()
    }

    private fun setColor(slot: Int) {
        val session = session ?: return
        val color = RouteColor.at(slot)
        session.colorSlot = color.ordinal
        wal?.appendColor(color.name)
        publish()
    }

    private fun setActivity(name: String) {
        val session = session ?: return
        val trimmed = name.trim()
        session.activity = trimmed
        wal?.appendActivity(trimmed)
        publish()
    }

    /** The one regular publish: elapsed time and each fix's numbers alike. */
    private fun startTicker() {
        ticker = scope.launch {
            var ticks = 0
            while (true) {
                delay(TICK_INTERVAL_MILLIS)
                CpuTimers.time("ticker.publish") { publish() }
                adjustGpsRate()
                // At once on a change, so each phase gets its own CPU and its time in the report.
                cpuProbe?.let { if (probePhase() != it.lastPhase) it.sample(probePhase(), probePoints()) }
                // Tries again what a failed partial send left, once its pause is over.
                if (++ticks % PARTIAL_RETRY_TICKS == 0) container.partialSender.retry()
            }
        }
    }

    /**
     * Slows the GPS the longer an auto-pause lasts, and goes back to every second once moving again.
     * Not while paused by hand: there is no collection then.
     */
    private fun adjustGpsRate() {
        val session = session ?: return
        if (collection == null || session.paused) return
        val wanted = GpsRate.intervalMillis(session.autoPausedForMillis())
        if (wanted == gpsIntervalMillis) return
        collection?.cancel()
        collectFixes(container.locationSource, wanted)
    }

    /** Reads this process's CPU use now and then, for the report in Settings. */
    private fun startCpuProbe() {
        val probe = CpuProbe.create(this, SystemClock::elapsedRealtime, ::probeHeader).also { cpuProbe = it }
        probe.start(probePhase())
        cpuSampler?.cancel()
        cpuSampler = scope.launch {
            while (true) {
                delay(CpuProbe.INTERVAL_MILLIS)
                probe.sample(probePhase(), probePoints())
            }
        }
    }

    private fun finishCpuProbe() {
        cpuSampler?.cancel()
        cpuSampler = null
        cpuProbe?.finish(probePhase(), probePoints())
        cpuProbe = null
    }

    private fun probePhase(): String {
        val status = session?.state()?.status?.name ?: "STARTING"
        val screen = if (getSystemService(PowerManager::class.java).isInteractive) "on" else "off"
        val map = if (CpuTimers.mapShown) "shown" else "hidden"
        return "$status, screen $screen, map $map"
    }

    private fun probeHeader(): List<String> {
        val sharing = container.sharingSettings.settings.value
        val battery = getSystemService(BatteryManager::class.java)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        fun yes(on: Boolean) = if (on) "yes" else "no"
        return listOf(
            "Build ${BuildConfig.VERSION_CODE} ${BuildConfig.GIT_HASH} on ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, " +
                "${Runtime.getRuntime().availableProcessors()} cores",
            "Live sharing ${sharingWord()} (set up: ${yes(sharing.liveEnabled)}), " +
                "upload ${yes(sharing.uploadEnabled)}, partial workout ${yes(sharing.partialWorkout)}",
            "Following a track ${yes(controller.followed.value != null)}, GPS every ${gpsIntervalMillis / 1000} s, " +
                "battery $battery%",
        )
    }

    private fun sharingWord() = when (container.sharingController.state.value.phase) {
        SharingPhase.Off -> "off"
        SharingPhase.Indefinite -> "on until stopped"
        is SharingPhase.WithWorkout -> "on with the workout"
        is SharingPhase.Until -> "on until a set time"
    }

    private fun probePoints() = session?.pointCount ?: 0

    /** Stops sampling to save battery and writes a real `<trkseg>` boundary. */
    private suspend fun pause() {
        val session = session ?: return
        if (session.paused) return
        session.pause(Instant.now())?.let { wal?.append(it) }
        // No fixes while paused, so nothing could say it was back.
        endOffTrack()

        collection?.cancelAndJoin()
        collection = null

        // Marked now, so the recovered file shows the break even if the app dies paused.
        wal?.appendBreak()
        publishTrace(session)
        publish()
        notifications.update(notificationContent())
    }

    private fun resume() {
        val session = session ?: return
        if (!session.paused) return

        val source = container.locationSource
        // Stay paused and say so rather than resuming into silence.
        if (!source.isGpsEnabled) {
            controller.emit(RecordingEvent.Failed(R.string.record_location_off))
            return
        }

        session.resume()
        session.locationOff = false
        collectFixes(source)
        publish()
        notifications.update(notificationContent())
    }

    private fun Intent.label() =
        TrackLabel(getStringExtra(EXTRA_NAME).orEmpty(), getStringExtra(EXTRA_CATEGORY).orEmpty())

    /** A blank name uses the default; a discard keeps [label] for an undo. */
    private suspend fun stop(save: Boolean, label: TrackLabel) {
        if (session == null) return

        // Joined, not just cancelled: a fix mid-append must land before the log closes.
        collection?.cancelAndJoin()
        collection = null

        val log = wal ?: return finish()
        wal = null

        try {
            log.close()
            if (!save) {
                val aside = container.recordingRecovery.setAside(log.file, label)
                controller.emit(RecordingEvent.Discarded(aside))
                return
            }
            val row = RecordingWal.continuedRow(log.file)
            if (row != null && session?.untouched == true) {
                // Stopped before the new leg got a point: the saved track is as it was, so leave it, and its upload.
                log.file.delete()
                controller.emit(RecordingEvent.Saved(row))
                return
            }
            // What was logged, analysed as it will be saved, rather than the running numbers.
            val track = RecordingWal.recover(log.file)
            val profile = track?.let(TrackAnalyzer::analyze)
            if (track == null || profile == null || !RecordingRecovery.isSaveable(profile)) {
                log.file.delete()
                controller.emit(
                    RecordingEvent.Failed(
                        if (track == null) R.string.record_nothing_recorded else R.string.record_no_distance,
                    ),
                )
                return
            }
            val trackId = RecordingWal.trackId(log.file)
            val saved = if (row != null && trackId != null) {
                container.trackRepository.saveContinuation(row, track.labelled(label), profile, trackId)
            } else {
                container.trackRepository.saveRecording(track.labelled(label), profile, trackId)
            }
            saved.fold(
                onSuccess = {
                    log.file.delete()
                    controller.emit(RecordingEvent.Saved(it))
                },
                onFailure = { keepForRecovery() },
            )
        } catch (e: IOException) {
            Log.e(TAG, "Could not read back the recording", e)
            keepForRecovery()
        } finally {
            finish()
        }
    }

    /** Claimed as a crash's log would be, so recovery offers it without waiting for a relaunch. */
    private suspend fun keepForRecovery() {
        container.recordingRecovery.claim()
        controller.emit(RecordingEvent.Unsaved)
    }

    private fun publishTrace(session: RecordingSession) = controller.updateTrace(session.trace())

    private fun publish() {
        session?.let { controller.update(it.state()) }
    }

    private fun notificationContent() = NotificationContent(
        status = session?.state()?.status ?: RecordingStatus.WAITING,
        timing = session?.timing == true,
        distanceMeters = session?.distanceMeters ?: 0.0,
        totalSeconds = session?.totalSeconds ?: 0.0,
        units = container.settingsRepository.settings.value.units,
    )

    override fun onDestroy() {
        scope.cancel()
        // Not in scope, which is cancelled, nor blocking, as this is the main thread. On the
        // recorder, so it queues behind an append still running. Lost if the process dies
        // first, which costs nothing: every line is already flushed.
        CoroutineScope(recorder).launch { wal?.let { runCatching(it::close) } }
        super.onDestroy()
    }

    companion object {
        internal const val ACTION_START = "dev.samuelq.gpx.RECORD_START"
        internal const val ACTION_PAUSE = "dev.samuelq.gpx.RECORD_PAUSE"
        internal const val ACTION_RESUME = "dev.samuelq.gpx.RECORD_RESUME"
        internal const val ACTION_HOLD = "dev.samuelq.gpx.RECORD_HOLD"
        internal const val ACTION_RELEASE = "dev.samuelq.gpx.RECORD_RELEASE"
        internal const val ACTION_STOP = "dev.samuelq.gpx.RECORD_STOP"
        internal const val ACTION_DISCARD = "dev.samuelq.gpx.RECORD_DISCARD"
        internal const val ACTION_MARK_WAYPOINT = "dev.samuelq.gpx.RECORD_MARK_WAYPOINT"
        internal const val ACTION_WAYPOINT = "dev.samuelq.gpx.RECORD_WAYPOINT"
        internal const val ACTION_COLOR = "dev.samuelq.gpx.RECORD_COLOR"
        internal const val ACTION_ACTIVITY = "dev.samuelq.gpx.RECORD_ACTIVITY"
        internal const val EXTRA_NAME = "name"
        internal const val EXTRA_CATEGORY = "category"
        internal const val EXTRA_WAYPOINT_NAME = "waypoint_name"
        internal const val EXTRA_COLOR = "color"
        internal const val EXTRA_ACTIVITY = "activity"
        internal const val EXTRA_RESUME = "resume"
        internal const val EXTRA_CONTINUE = "continue_row"
        private const val NO_ROW = -1L

        private const val TAG = "RecordingService"

        private const val TICK_INTERVAL_MILLIS = 1_000L
        private const val PARTIAL_RETRY_TICKS = 15
    }
}
