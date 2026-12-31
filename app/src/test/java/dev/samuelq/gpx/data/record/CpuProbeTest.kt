package dev.samuelq.gpx.data.record

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CpuProbeTest {

    private fun stat(pid: Int, name: String, user: Long, system: Long) =
        "$pid ($name) S 1 1 1 0 -1 0 0 0 0 0 $user $system 0 0 20 0 1 0 0"

    @Test
    fun `a name with spaces and brackets does not shift the fields`() {
        val parsed = assertNotNull(CpuProbe.parseStat(stat(7, "Binder:7_1 (x)", 250, 30)))
        assertEquals("Binder:7_1 (x)", parsed.name)
        assertEquals(250L, parsed.user)
        assertEquals(30L, parsed.system)
    }

    @Test
    fun `a short or broken line is skipped`() {
        assertNull(CpuProbe.parseStat("garbage"))
        assertNull(CpuProbe.parseStat("1 (x) S 1 2"))
    }

    @Test
    fun `pool workers are one group`() {
        assertEquals("DefaultDispatcher-worker", CpuProbe.group("DefaultDispatcher-worker-12"))
        assertEquals("RenderThread", CpuProbe.group("RenderThread"))
    }

    @Test
    fun `the report says where the time went since the start`() {
        var clock = 0L
        var main = 400L
        var worker = 0L
        val other = 50L
        val file = File.createTempFile("cpu", ".txt").apply { delete() }
        file.deleteOnExit()
        val probe = CpuProbe(
            file = file,
            ticksPerSecond = 100,
            readProcess = { stat(1, "app", main + worker + other, 0) },
            readThreads = {
                mapOf(
                    1 to stat(1, "app", main, 0),
                    2 to stat(2, "DefaultDispatcher-worker-1", worker, 0),
                    3 to stat(3, "Other", other, 0),
                )
            },
            pid = 1,
            wallClock = { 0L },
            elapsed = { clock },
        )
        probe.start("RECORDING")
        CpuTimers.add("recorder.onFix", 1_000_000_000L)
        CpuTimers.add("recorder.onFix", 1_000_000_000L)

        clock = 300_000
        main += 1_000
        worker += 3_000
        probe.sample("AUTO_PAUSED", points = 280)
        clock = 600_000
        main += 100
        probe.sample("AUTO_PAUSED", points = 290)
        probe.finish("AUTO_PAUSED", points = 290)

        val report = file.readText()
        // 41 s of CPU in 10 minutes is a fraction of one core.
        assertContains(report, "Process CPU 41 s = 7%")
        assertContains(report, "290 points")
        assertContains(report, "recording ended")
        // An interval counts under the phase it began in.
        assertContains(report, "RECORDING: 13% over 5 m 0 s")
        assertContains(report, "AUTO_PAUSED: 0% over 5 m 0 s")
        assertContains(report, "30.0 s  DefaultDispatcher-worker x1")
        assertContains(report, "11.0 s  main x1")
        assertContains(report, "recorder.onFix: 2 calls, 2.00 s, 1000.000 ms each")
        assertContains(report, "min 0-10: 7%")
        assertTrue(!report.contains("min 10-20"))
    }

    @Test
    fun `a new recording keeps the last report beside it`() {
        val file = File.createTempFile("cpu", ".txt").apply { writeText("old report") }
        val previous = CpuProbe.previousFile(file).apply { deleteOnExit() }
        file.deleteOnExit()
        val probe = CpuProbe(file, 100, { stat(1, "app", 0, 0) }, { emptyMap() }, pid = 1, elapsed = { 0L })
        probe.start("RECORDING")
        assertEquals("old report", previous.readText())
        assertContains(file.readText(), "recording still running")
    }

    @Test
    fun `thread names are shortened as Android does it`() {
        assertEquals("VtmAsyncExecuto", CpuProbe.kernelName("VtmAsyncExecutor"))
        assertEquals("ps://host.local", CpuProbe.kernelName("OkHttp https://host.local"))
    }

    @Test
    fun `a busy group of threads is reported with what it was running`() {
        var clock = 0L
        var ticks = 0L
        val file = File.createTempFile("cpu", ".txt").apply { delete() }
        file.deleteOnExit()
        val probe = CpuProbe(
            file = file,
            ticksPerSecond = 100,
            readProcess = { stat(1, "app", ticks, 0) },
            readThreads = { mapOf(2 to stat(2, "VtmAsyncExecuto", ticks, 0)) },
            pid = 1,
            wallClock = { 0L },
            elapsed = { clock },
            header = { listOf("Build 7") },
            stacks = { listOf("VtmAsyncExecutor" to listOf("at Worker.run"), "main" to listOf("at Looper.loop")) },
        )
        probe.start("RECORDING, screen on")
        clock = 1_000
        probe.sample("RECORDING, screen off", points = 1)
        // A core for the rest of the window.
        clock = 30_000
        ticks = 3_000
        probe.sample("RECORDING, screen off", points = 2)

        val report = file.readText()
        assertContains(report, "Build 7")
        assertContains(report, "VtmAsyncExecuto 100% of one core, RECORDING, screen off")
        assertContains(report, "at Worker.run")
        assertTrue(!report.contains("at Looper.loop"))
        assertContains(report, "Phase changes")
        assertEquals("RECORDING, screen off", probe.lastPhase)
    }

    @Test
    fun `nothing is written before a recording starts`() {
        val file = File.createTempFile("cpu", ".txt").apply { delete() }
        val probe = CpuProbe(file, 100, { null }, { emptyMap() }, pid = 1, elapsed = { 0L })
        probe.sample("RECORDING", points = 1)
        probe.finish("RECORDING", points = 1)
        assertTrue(!file.exists())
    }
}
