package dev.samuelq.gpx.data.share

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class SendResult {
    /** The server took it. */
    OK,

    /** The server refused it for good (bad token, bad position): sending it again won't help. */
    REJECTED,

    /** No network, a timeout, or a server error: try again later. */
    RETRY,
}

/** Posts one body; a seam so the queue is tested without a network. */
fun interface PositionTransport {
    suspend fun post(url: String, token: String, body: String): SendResult
}

/**
 * The live positions waiting to go out, newest first: where the person is now matters most, and
 * the older points then fill the gap a dead zone left. A bounded queue in memory only: a sharing
 * session isn't resumed after the app dies, so a saved queue would only send stale points to
 * nobody. Safe to retry, since a fix keeps its own measured time and the server keeps each one once.
 *
 * Without the network-state permission there is no telling when the network is back, so it just
 * tries again with a growing pause, never longer than the sending interval.
 */
class LiveSender(
    private val transport: PositionTransport,
    private val clock: () -> Long = System::currentTimeMillis,
    private val capacity: Int = CAPACITY,
    /** Called after every attempt: true when the server took a point, at [clock] time. */
    private val onResult: (ok: Boolean, atMillis: Long) -> Unit,
) {
    private val lock = Any()
    private val queue = ArrayDeque<LiveFix>()
    private val flushing = Mutex()
    private var failures = 0
    private var nextAttemptMillis = 0L

    val pending: Int get() = synchronized(lock) { queue.size }

    fun offer(fix: LiveFix) = synchronized(lock) {
        queue.addLast(fix)
        while (queue.size > capacity) queue.removeFirst()
    }

    /** Forgets what's waiting, and any pause a failure caused. */
    fun clear() {
        synchronized(lock) { queue.clear() }
        failures = 0
        nextAttemptMillis = 0
    }

    /** Sends what's waiting, newest first, until it's empty or a send fails. */
    suspend fun flush(url: String, token: String, intervalMillis: Long) {
        flushing.withLock {
            if (clock() < nextAttemptMillis) return
            while (true) {
                val fix = synchronized(lock) { queue.lastOrNull() } ?: return
                when (transport.post(url, token, fix.toJson())) {
                    SendResult.OK -> {
                        synchronized(lock) { queue.remove(fix) }
                        failures = 0
                        nextAttemptMillis = 0
                        onResult(true, clock())
                    }
                    SendResult.REJECTED -> {
                        synchronized(lock) { queue.remove(fix) }
                        failed(intervalMillis)
                        return
                    }
                    SendResult.RETRY -> {
                        failed(intervalMillis)
                        return
                    }
                }
            }
        }
    }

    private fun failed(intervalMillis: Long) {
        failures++
        val pause = (BASE_PAUSE_MILLIS shl (failures - 1).coerceAtMost(MAX_DOUBLINGS)).coerceAtMost(intervalMillis)
        nextAttemptMillis = clock() + pause
        onResult(false, clock())
    }

    companion object {
        /** About half a day at one a minute. */
        const val CAPACITY = 720
        private const val BASE_PAUSE_MILLIS = 15_000L
        private const val MAX_DOUBLINGS = 6
    }
}
