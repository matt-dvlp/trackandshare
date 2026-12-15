package dev.samuelq.gpx.data.share

import dev.samuelq.gpx.core.model.TrackPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where a partial workout's positions go; the same token as the finished upload. */
data class PartialTarget(val url: String, val token: String)

/** How the partial workout's sending is going, for the recording sheet. */
data class PartialStatus(
    /** Epoch millis the server last took a position, null before the first. */
    val lastSentMillis: Long? = null,
    /** The newest send didn't get through: no network, or the server said no. */
    val failed: Boolean = false,
)

/**
 * Sends the recording's own accepted points, about one a minute, to the address chosen for partial
 * workouts, so the server can show the workout as it goes. It needs no sharing session and no extra
 * GPS request: the recording already has the points. Each carries the recording's id, so the finished
 * upload replaces what the server built. In memory only: if the app dies the finished upload still
 * arrives (or the server marks the partial unfinished), so a saved queue would add nothing.
 *
 * [target] says where to send, or null when partial workouts are off; it is read at each send, so a
 * change in Settings takes effect without a restart.
 */
class PartialSender(
    transport: PositionTransport,
    private val target: () -> PartialTarget?,
    scope: CoroutineScope,
    private val spacingMillis: Long = SPACING_MILLIS,
    clock: () -> Long = System::currentTimeMillis,
) {
    private val _status = MutableStateFlow(PartialStatus())
    val status: StateFlow<PartialStatus> = _status.asStateFlow()

    private val sender = LiveSender(transport, clock) { ok, at ->
        _status.update { if (ok) PartialStatus(lastSentMillis = at) else it.copy(failed = true) }
    }

    // Conflated, so a slow network never holds up the recording.
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var lastOfferedAt: Long? = null

    init {
        scope.launch {
            for (ping in wake) {
                target()?.let { sender.flush(it.url, it.token, spacingMillis) }
            }
        }
    }

    /** From the recording, on its own thread: one of its logged points, with the recording's id and activity. */
    fun onPoint(point: TrackPoint, activity: String?, trackId: String?) {
        if (trackId.isNullOrBlank() || target() == null) return
        val at = point.time?.toEpochMilli() ?: return
        val last = lastOfferedAt
        // A clock set back is let through rather than silencing the rest of the recording.
        if (last != null && at >= last && at - last < spacingMillis) return
        lastOfferedAt = at
        sender.offer(
            LiveFix(
                latitude = point.latitude,
                longitude = point.longitude,
                timeMillis = at,
                accuracyMeters = point.accuracyMeters,
                altitudeMeters = point.elevation,
                activity = activity?.takeIf { it.isNotBlank() },
                track = trackId,
            ),
        )
        wake.trySend(Unit)
    }

    /** Tries again what a failed send left, once its pause is over. */
    fun retry() {
        if (sender.pending > 0) wake.trySend(Unit)
    }

    /** At the end of a recording, so nothing of it carries into the next. */
    fun clear() {
        sender.clear()
        lastOfferedAt = null
        _status.value = PartialStatus()
    }

    companion object {
        const val SPACING_MILLIS = 60_000L
    }
}
