package dev.samuelq.gpx.data.share

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import dev.samuelq.gpx.GpxApplication
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Samples GPS on its own request while [SharingController] says sharing is on, apart from any
 * recording. Never sticky: a background restart couldn't get location, so a cut-short session is
 * reported at the next launch instead.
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
                while (true) {
                    delay(TICK_MILLIS)
                    controller.tick()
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
                    .collect { controller.onFix(it) }
            }
        }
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
        private const val MINUTE_MILLIS = 60_000L
    }
}
