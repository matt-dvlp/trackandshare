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
    /** Lines about the build, the phone and the settings, read afresh for each report. */
    private val header: () -> List<String> = { emptyList() },
    /** Each Java thread's name and stack, taken only when a group of threads is busy. */
    private val stacks: () -> List<Pair<String, List<String>>> = { emptyList() },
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

    private val changes = ArrayDeque<String>()
    private val busy = ArrayList<String>()
    private val capturedAt = HashMap<String, Long>()
    private var windowStart = 0L
    private var windowTicks = emptyMap<String, Long>()

    /** The phase of the newest sample: the caller samples at once when it changes. */
    var lastPhase = ""
        private set

    /** Zero point: later figures are what the recording itself used. */
    fun start(phase: String) {
        // A continued or resumed leg starts a new report; the last one stays beside it.
        if (file.exists()) file.renameTo(previousFile(file))
        CpuTimers.reset()
        samples.clear()
        baseline.clear()
        seen.clear()
        changes.clear()
        busy.clear()
        capturedAt.clear()
        windowStart = 0L
        windowTicks = emptyMap()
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
        note(phase)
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
        watch(now)
        if (phase != lastPhase) note(phase)
        file.writeText(report(points, finished = false))
    }

    private fun note(phase: String) {
        lastPhase = phase
        changes.addLast("${clockTime(wallClock())} $phase")
        if (changes.size > MAX_CHANGES) changes.removeFirst()
    }

    /**
     * Keeps what a busy group of threads was running: the CPU figures alone don't say why. Judged over
     * a window, as samples come closer together when the phase changes.
     */
    private fun watch(now: Long) {
        val millis = now - windowStart
        if (millis < WINDOW_MILLIS) return
        val totals = seen.values.groupBy { group(it.name) }.mapValues { (_, list) -> list.sumOf { it.ticks } }
        totals.forEach { (name, ticks) ->
            val share = (ticks - (windowTicks[name] ?: 0L)) / ticksPerSecond.toDouble() / (millis / 1000.0)
            if (share < BUSY_SHARE || busy.size >= MAX_CAPTURES) return@forEach
            if (capturedAt[name]?.let { now - it < RECAPTURE_MILLIS } == true) return@forEach
            capturedAt[name] = now
            busy += capture(name, Math.round(share * 100))
        }
        windowStart = now
        windowTicks = totals
    }

    private fun capture(name: String, percent: Long): String {
        val out = StringBuilder("  ${clockTime(wallClock())} $name $percent% of one core, $lastPhase")
        val matching = stacks().filter { group(kernelName(it.first)) == name }
            .map { it.second.take(MAX_FRAMES) }
            .groupingBy { it }.eachCount()
        if (matching.isEmpty()) out.append("\n    (no Java stack: a native thread)")
        matching.entries.sortedByDescending { it.value }.take(MAX_STACKS).forEach { (frames, count) ->
            out.append("\n    $count thread(s):")
            frames.forEach { out.append("\n      $it") }
        }
        return out.toString()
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
        header().forEach { out.appendLine(it) }
        out.appendLine(
            "Process CPU ${duration(cpuSeconds)} = ${percent(cpuSeconds, wallSeconds)} of one core " +
                "(0% to 100% is one core, 800% is all eight)",
        )
        out.appendLine()

        if (busy.isNotEmpty()) {
            out.appendLine("Busy threads (over ${Math.round(BUSY_SHARE * 100)}% of one core), with what they were running:")
            busy.forEach { out.appendLine(it) }
            out.appendLine()
        }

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
        out.appendLine("Phase changes (newest last):")
        changes.forEach { out.appendLine("  $it") }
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
        private const val MAX_CHANGES = 100

        /** Just under the sampling interval, so each regular sample closes a window. */
        private const val WINDOW_MILLIS = 25_000L
        private const val BUSY_SHARE = 0.25
        private const val MAX_CAPTURES = 6
        private const val RECAPTURE_MILLIS = 10 * 60_000L
        private const val MAX_STACKS = 3
        private const val MAX_FRAMES = 14
        private const val COMM_LENGTH = 15

        /** Between samples; the files read are a few dozen small lines. */
        const val INTERVAL_MILLIS = 30_000L

        fun reportFile(context: Context) = File(context.filesDir, "cpu-report.txt")

        /** What [reportFile] was before the recording that replaced it. */
        fun previousFile(file: File) = File(file.path + ".prev")

        /** For the running service. */
        fun create(context: Context, elapsed: () -> Long, header: () -> List<String>): CpuProbe {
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
                header = header,
                stacks = {
                    Thread.getAllStackTraces().map { (thread, frames) -> thread.name to frames.map { "at $it" } }
                },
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

        /** The kernel keeps 15 characters of a thread's name; Android keeps the last ones if it has a dot. */
        fun kernelName(name: String) =
            if ('.' in name && '@' !in name) name.takeLast(COMM_LENGTH) else name.take(COMM_LENGTH)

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

        private fun clockTime(millis: Long): String =
            java.text.SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(java.util.Date(millis))

        private fun stamp(millis: Long): String =
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(java.util.Date(millis))
    }
}
