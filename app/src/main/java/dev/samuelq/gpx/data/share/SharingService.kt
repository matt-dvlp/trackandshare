package dev.samuelq.gpx.data.share

import android.app.Service
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.os.BatteryManager
import android.os.IBinder
import android.util.Log
import dev.samuelq.gpx.GpxApplication
import dev.samuelq.gpx.data.record.CpuTimers
import dev.samuelq.gpx.data.record.RecordingState
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Samples GPS on its own request while [SharingController] says sharing is on, apart from any
 * recording, and posts each position to the user's own server ([LiveSender]). Never sticky: a
 * background restart couldn't get location, so a cut-short session is reported at the next launch
 * instead.
 */
class SharingService : Service() {

    private val container get() = (application as GpxApplication).container
    private val controller get() = container.sharingController

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
            Log.e(TAG, "Sharing failed", e)
            fail()
        },
    )

    private val notifications = SharingNotifications(this)
    private var running: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                // At once, before anything else: the system gives a few seconds.
                if (!notifications.startForeground(controller.state.value)) {
                    controller.stop()
                    notifyShareInterrupted()
                    stopSelf(startId)
                } else {
                    begin()
                }
            }
            ACTION_STOP -> {
                controller.stop()
                // The state collector ends it; this is for a service that wasn't running.
                if (running == null) stopSelf(startId)
            }
            else -> stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun begin() {
        if (running != null) return
        running = scope.launch {
            val settings = container.sharingSettings
            val sender = LiveSender(HttpPositionTransport()) { ok, at -> controller.onSent(ok, at) }
            // Wakes the sender; conflated, so a slow network never holds up a fix.
            val wake = Channel<Unit>(Channel.CONFLATED)
            launch {
                for (ping in wake) {
                    val config = settings.settings.value
                    sender.flush(config.liveUrl, settings.liveToken(), config.intervalMinutes * MINUTE_MILLIS)
                }
            }
            launch {
                controller.state.collect { state ->
                    if (!state.active) {
                        notifications.remove()
                        stopSelf()
                    } else {
                        notifications.update(state)
                    }
                }
            }
            launch {
                var ticks = 0
                while (true) {
                    delay(TICK_MILLIS)
                    controller.tick()
                    // Retries what's waiting once a failed send's pause is over.
                    if (sender.pending > 0) wake.trySend(Unit)
                    // A finished workout that couldn't be uploaded (no network) goes while this is still running.
                    if (++ticks % UPLOAD_EVERY_TICKS == 0) container.workoutUploader.kick()
                }
            }
            launch {
                val source = container.locationSource
                if (!source.isGpsEnabled) controller.onLocationAvailable(false)
                container.sharingSettings.settings
                    .map { it.intervalMinutes }
                    .distinctUntilChanged()
                    .flatMapLatest { minutes ->
                        source.locations(minutes * MINUTE_MILLIS, onAvailable = controller::onLocationAvailable)
                    }
                    .catch {
                        Log.w(TAG, "Location unavailable", it)
                        fail()
                    }
                    .collect { location ->
                        CpuTimers.time("share.onFix") { controller.onFix(location) }
                        sender.offer(liveFix(location))
                        wake.trySend(Unit)
                    }
            }
        }
    }

    /** The position as sent: sea-level altitude, battery, and while recording the activity and, if asked, its id. */
    private suspend fun liveFix(location: Location): LiveFix {
        val recording = container.recordingController.state.value as? RecordingState.Active
        val settings = container.sharingSettings.settings.value
        return LiveFix(
            latitude = location.latitude,
            longitude = location.longitude,
            timeMillis = location.time.takeIf { it > 0 } ?: System.currentTimeMillis(),
            accuracyMeters = location.accuracy.toDouble().takeIf { location.hasAccuracy() },
            altitudeMeters = container.locationSource.altitudeOf(location),
            speedMps = location.speed.toDouble().takeIf { location.hasSpeed() },
            bearingDegrees = location.bearing.toDouble().takeIf { location.hasBearing() },
            batteryPercent = batteryPercent(),
            activity = recording?.activity?.takeIf { it.isNotBlank() },
            // Only worth sending when the finished workout will follow to replace it, and not with a separate address.
            track = recording?.trackId?.takeIf { settings.partialViaSharing },
        )
    }

    /** From the sticky battery broadcast, which needs no permission. */
    private fun batteryPercent(): Int? {
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        return if (level < 0 || scale <= 0) null else level * 100 / scale
    }

    /** Location refused or lost for good: end it and say so. */
    private fun fail() {
        controller.stop()
        notifyShareInterrupted()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        internal const val ACTION_START = "dev.samuelq.gpx.SHARE_START"
        internal const val ACTION_STOP = "dev.samuelq.gpx.SHARE_STOP"

        private const val TAG = "SharingService"
        private const val TICK_MILLIS = 15_000L

        /** A minute: often enough to catch the network coming back, not so often it cuts a retry pause short. */
        private const val UPLOAD_EVERY_TICKS = 4
        private const val MINUTE_MILLIS = 60_000L
    }
}
