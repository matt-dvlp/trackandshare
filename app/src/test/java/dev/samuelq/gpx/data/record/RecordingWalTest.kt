package dev.samuelq.gpx.data.record

import dev.samuelq.gpx.core.model.TrackPoint
import dev.samuelq.gpx.core.model.Waypoint
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.util.zip.CRC32
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecordingWalTest {

    private val dir = Files.createTempDirectory("wal").toFile().apply { deleteOnExit() }
    private val at = Instant.parse("2026-09-18T09:00:00Z")

    private fun walFile() = File(dir, "nested/recording.wal")

    @Test
    fun `a log round-trips points, breaks and waypoints`() {
        val file = walFile()
        RecordingWal.open(file).use { wal ->
            wal.append(TrackPoint(51.5, -0.1, 12.5, at, 4.0))
            wal.append(TrackPoint(51.6, -0.2))
            wal.appendBreak()
            wal.append(TrackPoint(51.7, -0.3, time = at.plusSeconds(60)))
            wal.appendWaypoint(Waypoint(TrackPoint(51.55, -0.15, 20.0, at.plusSeconds(5)), "Café, \"top\"\nview"))
            wal.appendWaypoint(Waypoint(TrackPoint(51.56, -0.16)))
        }

        val track = assertNotNull(RecordingWal.recover(file))
        assertNull(track.name)
        assertEquals(3, track.points.size)
        assertContentEquals(intArrayOf(0, 2), track.points.segmentStarts())
        assertEquals(TrackPoint(51.5, -0.1, 12.5, at, 4.0), track.points[0])
        // No time is logged as 0 and read back as none.
        assertEquals(TrackPoint(51.6, -0.2), track.points[1])
        assertEquals(
            listOf(
                Waypoint(TrackPoint(51.55, -0.15, 20.0, at.plusSeconds(5)), "Café, \"top\"\nview"),
                Waypoint(TrackPoint(51.56, -0.16)),
            ),
            track.waypoints,
        )
    }

    @Test
    fun `the first track id logged is the recording's, and a log without one has none`() {
        val file = walFile()
        val id = "3f2b8c1e-5d4a-4e6f-9a7b-0c1d2e3f4a5b"
        RecordingWal.open(file).use { wal ->
            wal.appendTrackId(id)
            wal.append(TrackPoint(51.5, -0.1, 12.5, at, 4.0))
            wal.appendTrackId("00000000-0000-4000-8000-000000000000")
        }
        assertEquals(id, RecordingWal.trackId(file))
        // A track id line is not a point: the log still reads back the same.
        assertEquals(1, assertNotNull(RecordingWal.recover(file)).points.size)

        val plain = File(dir, "plain.wal")
        RecordingWal.open(plain).use { it.append(TrackPoint(1.0, 2.0)) }
        assertNull(RecordingWal.trackId(plain))
        assertNull(RecordingWal.trackId(File(dir, "missing.wal")))
    }

    @Test
    fun `a saved track seeds a log that reads back as it was, with a gap before what comes next`() {
        val first = File(dir, "first.wal")
        RecordingWal.open(first).use { wal ->
            wal.append(TrackPoint(51.5, -0.1, 12.5, at))
            wal.append(TrackPoint(51.6, -0.2, 13.0, at.plusSeconds(30)))
            wal.appendBreak()
            wal.append(TrackPoint(51.7, -0.3, 14.0, at.plusSeconds(90)))
            wal.appendWaypoint(Waypoint(TrackPoint(51.55, -0.15, 20.0, at.plusSeconds(5)), "Top"))
        }
        val saved = assertNotNull(RecordingWal.recover(first))

        val seeded = walFile()
        val id = "3f2b8c1e-5d4a-4e6f-9a7b-0c1d2e3f4a5b"
        RecordingWal.open(seeded).use { wal ->
            wal.appendTrackId(id)
            wal.appendContinues(42)
            wal.appendTrack(saved, "Blue", "Running")
        }
        assertEquals(id, RecordingWal.trackId(seeded))
        assertEquals(42L, RecordingWal.continuedRow(seeded))

        // The new leg's points go after it, and start a segment of their own.
        RecordingWal.open(seeded).use { it.append(TrackPoint(51.8, -0.4, 15.0, at.plusSeconds(7_200))) }
        val again = assertNotNull(RecordingWal.recover(seeded))
        assertEquals(4, again.points.size)
        assertContentEquals(intArrayOf(0, 2, 3), again.points.segmentStarts())
        assertEquals(saved.points[2], again.points[2])
        assertEquals(saved.waypoints, again.waypoints)
        assertEquals("Blue", again.displayColor)
        assertEquals("Running", again.type)
    }

    @Test
    fun `a log of its own continues no row, and a torn or odd row line is ignored`() {
        val file = walFile()
        RecordingWal.open(file).use { wal ->
            wal.appendTrackId("3f2b8c1e-5d4a-4e6f-9a7b-0c1d2e3f4a5b")
            wal.append(TrackPoint(51.5, -0.1, 12.5, at))
        }
        assertNull(RecordingWal.continuedRow(file))
        file.appendText("R,notanumber*00000000\n")
        file.appendText("R,7\n")
        assertNull(RecordingWal.continuedRow(file))
        assertNull(RecordingWal.continuedRow(File(dir, "missing.wal")))
        // And a log that has one still recovers its points.
        RecordingWal.open(file).use { it.appendContinues(9) }
        assertEquals(9L, RecordingWal.continuedRow(file))
        assertEquals(1, assertNotNull(RecordingWal.recover(file)).points.size)
    }

    @Test
    fun `a torn or odd track id line is ignored`() {
        val file = walFile()
        RecordingWal.open(file).use { it.appendTrackId("not-a-uuid") }
        assertNull(RecordingWal.trackId(file))
        file.appendText("T,3f2b8c1e-5d4a-4e6f-9a7b-0c1d2e3f4a5b*00000000\n")
        assertNull(RecordingWal.trackId(file))
    }

    @Test
    fun `the last colour logged is the track's`() {
        val file = walFile()
        RecordingWal.open(file).use { wal ->
            wal.appendColor("Red")
            wal.append(TrackPoint(1.0, 2.0, time = at))
            wal.appendColor("Blue")
        }
        assertEquals("Blue", RecordingWal.recover(file)?.displayColor)
    }

    @Test
    fun `the last activity logged is the track's type`() {
        val file = walFile()
        RecordingWal.open(file).use { wal ->
            wal.appendActivity("Walking")
            wal.append(TrackPoint(1.0, 2.0, time = at))
            wal.appendActivity("Hiking, \"steep\"\nday")
        }
        assertEquals("Hiking, \"steep\"\nday", RecordingWal.recover(file)?.type)
    }

    @Test
    fun `a blank activity clears the type and a log without one has none`() {
        val file = walFile()
        RecordingWal.open(file).use { wal ->
            wal.appendActivity("Walking")
            wal.append(TrackPoint(1.0, 2.0, time = at))
            wal.appendActivity("  ")
        }
        assertNull(RecordingWal.recover(file)?.type)

        val plain = File(dir, "plain.wal")
        RecordingWal.open(plain).use { it.append(TrackPoint(1.0, 2.0, time = at)) }
        assertNull(RecordingWal.recover(plain)?.type)
    }

    @Test
    fun `reopening appends rather than truncating`() {
        val file = walFile()
        RecordingWal.open(file).use { it.append(TrackPoint(1.0, 2.0, time = at)) }
        RecordingWal.open(file).use {
            assertEquals(file, it.file)
            it.append(TrackPoint(1.1, 2.1, time = at.plusSeconds(1)))
        }
        assertEquals(2, RecordingWal.recover(file)?.points?.size)
        assertEquals(1, file.readLines().count { it.startsWith("V,") })
    }

    @Test
    fun `a log from a newer version isn't read`() {
        val file = File(dir, "newer.wal").apply {
            writeText(listOf("V,2", "1000,51.5,-0.1,,").joinToString("\n") { "$it*${crc(it)}" })
        }
        assertNull(RecordingWal.recover(file))
        file.writeText(listOf("V,x", "1000,51.5,-0.1,,").joinToString("\n") { "$it*${crc(it)}" })
        assertNull(RecordingWal.recover(file))
    }

    @Test
    fun `each line is on disk before the next fix, without closing`() {
        val file = walFile()
        val wal = RecordingWal.open(file)
        wal.append(TrackPoint(1.0, 2.0, time = at))
        // As after a crash: the writer is never closed.
        assertEquals(1, RecordingWal.recover(file)?.points?.size)
        wal.close()
    }

    /** Checksummed but malformed, as only a bug would write: fields are still checked. */
    @Test
    fun `malformed lines are dropped`() {
        val file = File(dir, "malformed.wal").apply {
            writeText(
                listOf(
                    "1000,51.5,-0.1,,",
                    "",
                    "  ",
                    "2000,51.6", // too few fields
                    "x,51.6,-0.1,,", // bad time
                    "3000,north,-0.1,,", // bad latitude
                    "3000,51.6,east,,", // bad longitude
                    "3000,95.0,-0.1,,", // off the globe
                    "4000,51.7,-0.3,abc,def", // bad optional fields are just absent
                    "W,1000,51.5,-0.1,", // too few fields
                    "W,x,51.5,-0.1,,",
                    "W,1000,north,-0.1,,",
                    "W,1000,51.5,east,,",
                    "W,1000,51.5,200.0,,",
                    "W,1000,51.5,-0.1,,!!not base64!!",
                    "W,0,51.5,-0.1,10.0,",
                    "4500,51.75,-0.35,,",
                    "W,2000,51.6,-0.2,,",
                    "5000,51.8,-0.4,1,",
                    "6000,51.9,-0.4,,,", // too many fields
                ).joinToString("\n") { if (it.isBlank()) it else "$it*${crc(it)}" },
            )
        }

        val track = assertNotNull(RecordingWal.recover(file))
        assertEquals(4, track.points.size)
        val second = track.points[1]
        assertNull(second.elevation)
        assertNull(second.accuracyMeters)
        assertEquals(TrackPoint(51.75, -0.35, time = Instant.ofEpochMilli(4500)), track.points[2])
        assertEquals(1.0, track.points[3].elevation)
        assertEquals(
            listOf(
                Waypoint(TrackPoint(51.5, -0.1, time = Instant.ofEpochMilli(1000)), null),
                Waypoint(TrackPoint(51.5, -0.1, 10.0), null),
                Waypoint(TrackPoint(51.6, -0.2, time = Instant.ofEpochMilli(2000)), null),
            ),
            track.waypoints,
        )
    }

    private fun crc(line: String) = "%08x".format(CRC32().apply { update(line.toByteArray()) }.value)

    private fun writeThree(file: File) = RecordingWal.open(file).use { wal ->
        wal.append(TrackPoint(51.5, -0.1, 12.5, at, 4.0))
        wal.append(TrackPoint(51.6, -0.2, 13.5, at.plusSeconds(1), 4.0))
        wal.append(TrackPoint(51.7, -0.3, 14.5, at.plusSeconds(2), 4.0))
    }

    @Test
    fun `a last line cut short by a power cut is dropped`() {
        val file = walFile()
        writeThree(file)
        // Every cut into the last line; without just its newline it's whole, so kept.
        val whole = file.readText()
        val lastStart = whole.dropLast(1).lastIndexOf('\n') + 1
        for (end in lastStart + 1 until whole.length - 1) {
            file.writeText(whole.substring(0, end))
            val track = assertNotNull(RecordingWal.recover(file), "cut at $end")
            assertEquals(2, track.points.size, "cut at $end")
        }
        file.writeText(whole)
        assertEquals(3, RecordingWal.recover(file)?.points?.size)
    }

    @Test
    fun `a corrupted line in the middle is dropped`() {
        val file = walFile()
        writeThree(file)
        val lines = file.readLines().toMutableList()
        // One digit of the latitude changed, as a bad sector might: still a valid number.
        lines[2] = lines[2].replaceFirst("51.6", "51.9")
        file.writeText(lines.joinToString("\n", postfix = "\n"))

        val track = assertNotNull(RecordingWal.recover(file))
        assertEquals(listOf(51.5, 51.7), (0 until track.points.size).map { track.points[it].latitude })
    }

    @Test
    fun `no log, or one with no points, recovers nothing`() {
        assertNull(RecordingWal.recover(File(dir, "missing.wal")))
        val waypointsOnly = File(dir, "waypoints.wal")
        RecordingWal.open(waypointsOnly).use {
            it.appendBreak()
            it.appendWaypoint(Waypoint(TrackPoint(1.0, 2.0), "x"))
        }
        assertTrue(waypointsOnly.exists())
        assertNull(RecordingWal.recover(waypointsOnly))
    }
}
