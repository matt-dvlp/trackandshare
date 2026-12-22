package dev.samuelq.gpx.data.record

import android.content.Context
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.Locale

/**
 * Where a recording's CPU time goes, for finding out why the app reads as busy with the screen off.
 * Samples this process's own `/proc` counters while the service lives and keeps a plain-text report
 * in `filesDir`, readable in Settings. Nothing leaves the phone.
 */
internal class CpuProbe(
    private val file: File,
    private val ticksPerSecond: Int,
    private val readProcess: () -> String?,
    private val readThreads: () -> Map<Int, String>,
    private val pid: Int,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val elapsed: () -> Long,
) {
    private class Seen(val name: String, val ticks: Long)

    private class Sample(val atMillis: Long, val ticks: Long, val phase: String)

    private val samples = ArrayList<Sample>()
    private val baseline = HashMap<Int, Long>()
    private val seen = HashMap<Int, Seen>()
    private var baseTicks = 0L
    private var userTicks = 0L
    private var systemTicks = 0L
    private var startedAt = 0L
    private var startWall = 0L
    private var running = false

    /** Zero point: later figures are what the recording itself used. */
    fun start(phase: String) {
        // A continued or resumed leg starts a new report; the last one stays beside it.
        if (file.exists()) file.renameTo(previousFile(file))
        CpuTimers.reset()
        samples.clear()
        baseline.clear()
        seen.clear()
        startedAt = elapsed()
        startWall = wallClock()
        val process = readProcess()?.let { parseStat(it) }
        baseTicks = process?.let { it.user + it.system } ?: 0L
        userTicks = process?.user ?: 0L
        systemTicks = process?.system ?: 0L
        readThreads().forEach { (tid, line) ->
            parseStat(line)?.let { baseline[tid] = it.user + it.system }
        }
        running = true
        samples += Sample(0L, 0L, phase)
        file.writeText(report(0, finished = false))
    }

    /** Reads the counters and rewrites the report, so a killed process still leaves one. */
    fun sample(phase: String, points: Int) {
        if (!running) return
        val process = readProcess()?.let { parseStat(it) } ?: return
        val now = elapsed() - startedAt
        samples += Sample(now, process.user + process.system - baseTicks, phase)
        readThreads().forEach { (tid, line) ->
            val stat = parseStat(line) ?: return@forEach
            val ticks = stat.user + stat.system - (baseline[tid] ?: 0L)
            seen[tid] = Seen(if (tid == pid) "main" else stat.name, ticks)
        }
        userTicks = process.user
        systemTicks = process.system
        file.writeText(report(points, finished = false))
    }

    fun finish(phase: String, points: Int) {
        if (!running) return
        sample(phase, points)
        running = false
        file.writeText(report(points, finished = true))
    }

    internal fun report(points: Int, finished: Boolean): String {
        val last = samples.last()
        val wallSeconds = last.atMillis / 1000.0
        val cpuSeconds = last.ticks / ticksPerSecond.toDouble()
        val out = StringBuilder()
        out.appendLine("Track & Share CPU report (${if (finished) "recording ended" else "recording still running"})")
        out.appendLine("Started ${stamp(startWall)}")
        out.appendLine("Running ${duration(wallSeconds)}, $points points logged")
        out.appendLine(
            "Process CPU ${duration(cpuSeconds)} = ${percent(cpuSeconds, wallSeconds)} of one core " +
                "(0% to 100% is one core, 800% is all eight)",
        )
        out.appendLine()

        out.appendLine("By phase (CPU as % of one core, wall time):")
        phases().forEach { (phase, p) ->
            out.appendLine("  $phase: ${percent(p.cpu, p.wall)} over ${duration(p.wall)}")
        }
        out.appendLine()

        out.appendLine("Every 10 minutes (CPU as % of one core):")
        buckets().forEach { (index, b) ->
            out.appendLine("  min ${index * BUCKET_MINUTES}-${(index + 1) * BUCKET_MINUTES}: ${percent(b.cpu, b.wall)}")
        }
        out.appendLine()

        val steps = CpuTimers.rows()
        if (steps.isNotEmpty()) {
            out.appendLine("Work inside named steps (thread CPU time; calls, total, average):")
            steps.forEach { row ->
                out.appendLine(
                    "  ${row.label}: ${row.calls} calls, ${"%.2f".format(Locale.ROOT, row.nanos / 1e9)} s, " +
                        "${"%.3f".format(Locale.ROOT, row.nanos / 1e6 / row.calls.coerceAtLeast(1))} ms each",
                )
            }
            out.appendLine()
        }

        out.appendLine("By thread (CPU seconds; the busiest first):")
        val named = seen.values.groupBy { group(it.name) }
            .mapValues { (_, list) -> list.sumOf { it.ticks } / ticksPerSecond.toDouble() to list.size }
        named.entries.sortedByDescending { it.value.first }.take(MAX_THREADS).forEach { (name, v) ->
            out.appendLine("  ${"%.1f".format(Locale.ROOT, v.first)} s  $name x${v.second}")
        }
        val attributed = named.values.sumOf { it.first }
        out.appendLine(
            "  ${"%.1f".format(Locale.ROOT, (cpuSeconds - attributed).coerceAtLeast(0.0))} s  " +
                "threads that ended before being seen",
        )
        out.appendLine()
        out.appendLine(
            "User ${duration((userTicks) / ticksPerSecond.toDouble())} / system " +
                "${duration(systemTicks / ticksPerSecond.toDouble())} (whole process since it started)",
        )
        return out.toString()
    }

    private class Span(var cpu: Double = 0.0, var wall: Double = 0.0)

    private fun phases(): Map<String, Span> {
        val spans = LinkedHashMap<String, Span>()
        samples.zipWithNext().forEach { (a, b) ->
            if (b.atMillis <= a.atMillis) return@forEach
            val span = spans.getOrPut(a.phase) { Span() }
            span.cpu += (b.ticks - a.ticks) / ticksPerSecond.toDouble()
            span.wall += (b.atMillis - a.atMillis) / 1000.0
        }
        return spans
    }

    private fun buckets(): Map<Int, Span> {
        val spans = sortedMapOf<Int, Span>()
        samples.zipWithNext().forEach { (a, b) ->
            if (b.atMillis <= a.atMillis) return@forEach
            val span = spans.getOrPut((a.atMillis / BUCKET_MILLIS).toInt()) { Span() }
            span.cpu += (b.ticks - a.ticks) / ticksPerSecond.toDouble()
            span.wall += (b.atMillis - a.atMillis) / 1000.0
        }
        return spans
    }

    companion object {
        private const val BUCKET_MINUTES = 10
        private const val BUCKET_MILLIS = BUCKET_MINUTES * 60_000L
        private const val MAX_THREADS = 12

        /** Between samples; the files read are a few dozen small lines. */
        const val INTERVAL_MILLIS = 30_000L

        fun reportFile(context: Context) = File(context.filesDir, "cpu-report.txt")

        /** What [reportFile] was before the recording that replaced it. */
        fun previousFile(file: File) = File(file.path + ".prev")

        /** For the running service. */
        fun create(context: Context, elapsed: () -> Long): CpuProbe {
            val pid = android.os.Process.myPid()
            val ticks = Os.sysconf(OsConstants._SC_CLK_TCK).toInt().takeIf { it > 0 } ?: 100
            return CpuProbe(
                file = reportFile(context),
                ticksPerSecond = ticks,
                readProcess = { readOrNull(File("/proc/self/stat")) },
                readThreads = {
                    File("/proc/self/task").listFiles().orEmpty().mapNotNull { dir ->
                        val tid = dir.name.toIntOrNull() ?: return@mapNotNull null
                        readOrNull(File(dir, "stat"))?.let { tid to it }
                    }.toMap()
                },
                pid = pid,
                elapsed = elapsed,
            )
        }

        private fun readOrNull(file: File): String? = try {
            file.readText()
        } catch (_: Exception) {
            // A thread can end between listing it and reading it.
            null
        }

        class Stat(val name: String, val user: Long, val system: Long)

        /**
         * One `/proc/.../stat` line: `pid (name) state ...`. The name may hold spaces and
         * brackets, so it runs to the last `)`; utime and stime are fields 14 and 15.
         */
        fun parseStat(line: String): Stat? {
            val open = line.indexOf('(')
            val close = line.lastIndexOf(')')
            if (open < 0 || close < open) return null
            val fields = line.substring(close + 1).trim().split(' ')
            // Fields after the name start at the state, the 3rd.
            val user = fields.getOrNull(UTIME - 3)?.toLongOrNull() ?: return null
            val system = fields.getOrNull(STIME - 3)?.toLongOrNull() ?: return null
            return Stat(line.substring(open + 1, close), user, system)
        }

        private const val UTIME = 14
        private const val STIME = 15

        /** Pool workers differ only by a number. */
        fun group(name: String) = name.replace(Regex("[-_ #]?\\d+$"), "")

        fun percent(cpuSeconds: Double, wallSeconds: Double): String =
            if (wallSeconds <= 0.0) "n/a" else "${Math.round(cpuSeconds / wallSeconds * 100)}%"

        fun duration(seconds: Double): String {
            val total = seconds.toLong()
            val h = total / 3600
            val m = total % 3600 / 60
            val s = total % 60
            return when {
                h > 0 -> "$h h $m m"
                m > 0 -> "$m m $s s"
                else -> "$s s"
            }
        }

        private fun stamp(millis: Long): String =
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(java.util.Date(millis))
    }
}
