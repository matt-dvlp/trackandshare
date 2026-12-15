package dev.samuelq.gpx.data.share

import android.content.Context
import android.content.Intent
import android.location.Location
import androidx.core.content.edit
import dev.samuelq.gpx.data.record.RecordingController
import dev.samuelq.gpx.data.record.RecordingState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the UI and the notification show of sharing. */
data class SharingState(
    val phase: SharingPhase = SharingPhase.Off,
    /** Epoch millis of the newest fix, null before the first. */
    val lastFixMillis: Long? = null,
    val locationOff: Boolean = false,
    /** Epoch millis the server last took a position, null before the first. */
    val lastSentMillis: Long? = null,
    /** The newest send didn't get through: no network, or the server said no. */
    val sendFailed: Boolean = false,
) {
    val active: Boolean get() = phase != SharingPhase.Off
}

enum class StartResult { STARTED, NOT_AVAILABLE, NOTIFICATIONS_BLOCKED }

/**
 * Where the UI sends sharing commands and observes it. One per process, so the state outlives
 * any screen; [SharingService] only does the sampling and shows the notification.
 *
 * Starts only come from the app in the foreground, tail and expiry just move times, so the
 * service is never started from the background.
 */
class SharingController(
    context: Context,
    private val settings: SharingSettingsRepository,
    private val recording: RecordingController,
    scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private val session = SharingSession(clock)
    private val lock = Any()

    /** The previous run's sharing was cut short; told once, by [reportInterrupted]. */
    private var interrupted = false

    private val _state = MutableStateFlow(SharingState())
    val state: StateFlow<SharingState> = _state.asStateFlow()

    init {
        // Nothing resumes it: a restarted app can't start a location service from the background.
        val stored = readSnapshot()
        interrupted = SharingSession.wasInterrupted(stored, clock())
        if (stored.active) clearStored()

        scope.launch {
            // From the first emission, which is Idle, so only a change is an end.
            var was = false
            recording.state.collect {
                val running = it is RecordingState.Active
                synchronized(lock) {
                    if (running && !was) session.onRecordingStarted()
                    if (!running && was) session.onRecordingEnded()
                    was = running
                    publish()
                }
            }
        }
    }

    /** At launch: says so if the last run's sharing was cut short. */
    fun reportInterrupted() {
        val tell = synchronized(lock) { interrupted.also { interrupted = false } }
        if (tell) appContext.notifyShareInterrupted()
    }

    /** Where it runs from now. */
    fun start(option: ShareOption): StartResult = synchronized(lock) {
        startLocked(option)
    }

    private fun startLocked(option: ShareOption): StartResult {
        val config = settings.settings.value
        if (!config.available) return StartResult.NOT_AVAILABLE
        if (!appContext.canShowSharing()) return StartResult.NOTIFICATIONS_BLOCKED
        val wasActive = session.active
        when (option) {
            ShareOption.WORKOUT -> session.startWithWorkout(
                tailMillis = config.tailMinutes * MINUTE,
                recordingActive = recording.state.value is RecordingState.Active,
            )
            ShareOption.INDEFINITE -> session.startIndefinite()
            else -> session.startTimed((option.minutes ?: 0) * MINUTE)
        }
        changed(startService = !wasActive)
        return StartResult.STARTED
    }

    /** For a workout about to start, if the user wants every one shared; null if they don't. */
    fun startWithWorkoutIfAuto(): StartResult? {
        val config = settings.settings.value
        return if (config.available && config.shareWithEveryWorkout) start(ShareOption.WORKOUT) else null
    }

    fun addTime(minutes: Int) {
        synchronized(lock) {
            session.addTime(minutes * MINUTE)
            changed(startService = false)
        }
    }

    /** Immediately, even in the tail. */
    fun stop() {
        synchronized(lock) {
            session.stop()
            changed(startService = false)
        }
    }

    /** From the service's clock. */
    fun tick() {
        synchronized(lock) {
            val before = session.snapshot
            session.tick(recordingActive = recording.state.value is RecordingState.Active)
            if (session.snapshot != before) changed(startService = false)
        }
    }

    fun onFix(location: Location) {
        synchronized(lock) {
            if (!session.active) return
            _state.value = _state.value.copy(
                lastFixMillis = location.time.takeIf { it > 0 } ?: clock(),
                locationOff = false,
            )
        }
    }

    /** From the sender, after each attempt. */
    fun onSent(ok: Boolean, atMillis: Long) {
        synchronized(lock) {
            if (!session.active) return
            _state.value = _state.value.copy(
                lastSentMillis = if (ok) atMillis else _state.value.lastSentMillis,
                sendFailed = !ok,
            )
        }
    }

    fun onLocationAvailable(available: Boolean) {
        synchronized(lock) {
            if (!session.active) return
            _state.value = _state.value.copy(locationOff = !available)
        }
    }

    private fun changed(startService: Boolean) {
        persist()
        publish()
        if (startService && session.active) {
            appContext.startForegroundService(
                Intent(appContext, SharingService::class.java).setAction(SharingService.ACTION_START),
            )
        }
    }

    private fun publish() {
        val phase = session.phase()
        val current = _state.value
        _state.value = if (phase == SharingPhase.Off) {
            SharingState()
        } else {
            current.copy(phase = phase)
        }
    }

    private fun persist() {
        val s = session.snapshot
        if (!s.active) return clearStored()
        prefs.edit {
            putBoolean(KEY_ACTIVE, true)
            putBoolean(KEY_INDEFINITE, s.indefinite)
            putBoolean(KEY_FOLLOWS, s.followsRecording)
            putLong(KEY_UNTIL, s.untilMillis ?: NONE)
            putLong(KEY_TAIL, s.tailMillis)
        }
    }

    private fun readSnapshot() = SharingSnapshot(
        active = prefs.getBoolean(KEY_ACTIVE, false),
        indefinite = prefs.getBoolean(KEY_INDEFINITE, false),
        followsRecording = prefs.getBoolean(KEY_FOLLOWS, false),
        untilMillis = prefs.getLong(KEY_UNTIL, NONE).takeIf { it != NONE },
        tailMillis = prefs.getLong(KEY_TAIL, 0),
    )

    private fun clearStored() = prefs.edit { clear() }

    private companion object {
        const val FILE = "sharing_state"
        const val KEY_ACTIVE = "active"
        const val KEY_INDEFINITE = "indefinite"
        const val KEY_FOLLOWS = "follows"
        const val KEY_UNTIL = "until"
        const val KEY_TAIL = "tail"
        const val NONE = -1L
        const val MINUTE = 60_000L
    }
}
