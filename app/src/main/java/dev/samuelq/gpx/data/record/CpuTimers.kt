package dev.samuelq.gpx.data.record

import android.os.Debug
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.LongAdder

/**
 * Thread CPU time spent inside named steps, for [CpuProbe]'s report: thread names alone can't
 * tell apart the coroutine work that shares the pool's threads.
 */
internal object CpuTimers {
    class Row(val label: String, val calls: Long, val nanos: Long)

    private class Total {
        val nanos = LongAdder()
        val calls = LongAdder()
    }

    private val totals = ConcurrentHashMap<String, Total>()

    /** Whether a map view is resumed, for the report's phases; kept by the map layers. */
    @Volatile var mapShown = false

    /** For things only worth knowing how often they happen. */
    fun count(label: String) = add(label, 0L)

    fun add(label: String, nanos: Long) {
        val total = totals.getOrPut(label) { Total() }
        total.nanos.add(nanos)
        total.calls.increment()
    }

    /** Not for code that suspends: the thread may change halfway. */
    inline fun <T> time(label: String, block: () -> T): T {
        val start = Debug.threadCpuTimeNanos()
        try {
            return block()
        } finally {
            add(label, Debug.threadCpuTimeNanos() - start)
        }
    }

    fun reset() = totals.clear()

    fun rows(): List<Row> = totals.map { (label, total) -> Row(label, total.calls.sum(), total.nanos.sum()) }
        .sortedByDescending { it.nanos }
}
