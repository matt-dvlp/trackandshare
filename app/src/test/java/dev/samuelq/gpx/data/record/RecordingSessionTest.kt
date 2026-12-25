package dev.samuelq.gpx.data.record

import dev.samuelq.gpx.core.analysis.FixFilter
import dev.samuelq.gpx.core.analysis.TrackAnalyzer
import dev.samuelq.gpx.core.model.Track
import dev.samuelq.gpx.core.model.TrackPoint
import dev.samuelq.gpx.core.model.TrackPoints
import dev.samuelq.gpx.core.model.Waypoint
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecordingSessionTest {

    private val origin = Instant.parse("2026-09-18T09:00:00Z")
    private var now = 0L

    private fun session() = RecordingSession(clock = { now })

    private fun fix(second: Long, metersNorth: Double, accuracy: Double = 5.0) = TrackPoint(
        latitude = 51.5 + metersNorth / 111_320.0,
        longitude = -0.1,
        time = origin.plusSeconds(second),
        accuracyMeters = accuracy,
    )

    @Test
    fun `accepted fixes accumulate distance and carry their accuracy`() {
        val session = session()
        session.onFix(fix(0, 0.0))
        val point = session.onFix(fix(1, 10.0, accuracy = 4.0))

        assertEquals(4.0, point?.accuracyMeters)
        assertEquals(10.0, session.distanceMeters, 0.1)
        assertEquals(2, session.state().pointCount)
    }

    @Test
    fun `lost signal breaks the line and adds no distance, as the saved track's analysis won't`() {
        val session = session()
        session.onFix(fix(0, 0.0))
        session.onFix(fix(1, 10.0))
        // Over the analysis's 30 s floor since the last point, 500 m on.
        session.onFix(fix(60, 510.0))
        session.onFix(fix(61, 520.0))

        assertEquals(20.0, session.distanceMeters, 0.1)
        assertContentEquals(intArrayOf(0, 2), session.trace().segmentStarts())
    }

    @Test
    fun `a rejected fix is not logged but its accuracy is shown`() {
        val session = session()
        assertNull(session.onFix(fix(0, 0.0, accuracy = 50.0)))
        val state = session.state()
        assertEquals(50.0, state.accuracyMeters)
        assertEquals(FixFilter.MAX_ACCURACY_METERS, state.accuracyLimitMeters)
        assertNull(state.lastPoint)
    }

    @Test
    fun `duration starts at the first accepted point`() {
        val session = session()
        now = 1_000
        session.onFix(fix(0, 0.0, accuracy = 50.0))
        assertEquals(0.0, session.totalSeconds)

        now = 2_000
        session.onFix(fix(1, 0.0))
        now = 7_000
        assertEquals(5.0, session.totalSeconds)
    }

    @Test
    fun `a pause starts a new trace segment and does not bridge the gap`() {
        val session = session()
        session.onFix(fix(0, 0.0))
        session.onFix(fix(1, 10.0))
        session.pause(origin.plusSeconds(1))
        assertTrue(session.paused)
        assertNull(session.onFix(fix(2, 20.0)), "paused fixes are dropped")

        assertTrue(session.resume())
        session.onFix(fix(60, 1_000.0))
        session.onFix(fix(61, 1_010.0))

        val trace = session.trace()
        assertEquals(4, trace.size)
        assertContentEquals(intArrayOf(0, 2), trace.segmentStarts())
        assertEquals(20.0, session.distanceMeters, 0.1)
    }

    @Test
    fun `the trace is due on the first point, then every few points`() {
        val session = session()
        assertFalse(session.traceDue)
        session.onFix(fix(0, 0.0))
        assertTrue(session.traceDue)
        session.trace()
        repeat(4) { session.onFix(fix(it + 1L, (it + 1) * 10.0)) }
        assertFalse(session.traceDue)
        session.onFix(fix(5, 50.0))
        assertTrue(session.traceDue)
        session.trace()
        assertFalse(session.traceDue)
    }

    @Test
    fun `a waypoint needs a position and trims its name`() {
        val session = session()
        val at = origin.plusSeconds(30)
        assertNull(session.addWaypoint("early", at))

        session.onFix(fix(0, 0.0))
        val waypoint = assertNotNull(session.addWaypoint("  summit ", at))
        assertEquals("summit", waypoint.name)
        assertEquals(at, waypoint.point.time)
        assertNull(session.addWaypoint("   ", at)?.name)
        assertEquals(2, session.state().waypoints.size)
    }

    @Test
    fun `a waypoint goes where it was asked for, not where it was named`() {
        val session = session()
        session.onFix(fix(0, 0.0))
        session.markWaypoint(origin.plusSeconds(5))
        session.onFix(fix(30, 260.0))

        val waypoint = assertNotNull(session.addWaypoint("view", origin.plusSeconds(40)))
        assertEquals(fix(0, 0.0).latitude, waypoint.point.latitude)
        assertEquals(origin.plusSeconds(5), waypoint.point.time)

        // Used once: the next is at the latest position.
        val next = assertNotNull(session.addWaypoint("", origin.plusSeconds(50)))
        assertEquals(fix(30, 260.0).latitude, next.point.latitude)
    }

    @Test
    fun `a waypoint asked for before the first fix goes where it's named`() {
        val session = session()
        session.markWaypoint(origin)
        session.onFix(fix(0, 0.0))

        val at = origin.plusSeconds(10)
        assertEquals(at, assertNotNull(session.addWaypoint("", at)).point.time)
    }

    @Test
    fun `a waypoint can be added while paused, where the ride stopped`() {
        val session = session()
        session.onFix(fix(0, 0.0))
        session.onFix(fix(1, 10.0))
        session.pause(origin.plusSeconds(1))

        val waypoint = assertNotNull(session.addWaypoint("lunch", origin.plusSeconds(90)))
        assertEquals(session.state().lastPoint?.latitude, waypoint.point.latitude)
    }

    @Test
    fun `a pause ends the segment and elapsed time at the moment it was tapped`() {
        val session = session()
        now = 0
        session.onFix(fix(0, 0.0))
        now = 30_000
        val closing = assertNotNull(session.pause(origin.plusSeconds(30)))
        assertEquals(origin.plusSeconds(30), closing.time)
        assertEquals(0.0, closing.latitude - fix(0, 0.0).latitude)
        now = 90_000
        assertEquals(30.0, session.totalSeconds)
        assertEquals(2, session.trace().size)
    }

    @Test
    fun `stopping holds fixes and elapsed time until it is answered`() {
        val session = session()
        now = 0
        session.onFix(fix(0, 0.0))
        now = 20_000
        assertEquals(origin.plusSeconds(20), session.hold(origin.plusSeconds(20))?.time)
        assertNull(session.onFix(fix(25, 50.0)), "fixes wait on the answer")
        now = 60_000
        assertEquals(20.0, session.totalSeconds)

        session.release()
        now = 61_000
        assertNotNull(session.onFix(fix(61, 50.0)))
        assertEquals(61.0, session.totalSeconds)
    }

    @Test
    fun `nothing closes the log while paused`() {
        val session = session()
        session.onFix(fix(0, 0.0))
        session.pause(origin.plusSeconds(1))
        assertNull(session.hold(origin.plusSeconds(10)))
    }

    @Test
    fun `timing runs only between the first point and a pause or hold`() {
        val session = session()
        assertFalse(session.timing)
        session.onFix(fix(0, 0.0))
        assertTrue(session.timing)
        session.hold(origin.plusSeconds(1))
        assertFalse(session.timing)
        session.release()
        assertTrue(session.timing)
        session.pause(origin.plusSeconds(2))
        assertFalse(session.timing)
        assertTrue(session.resume())
        assertTrue(session.timing)
        assertFalse(session.resume(), "already running")
    }

    @Test
    fun `a fix without a time is ignored`() {
        val session = session()
        assertNull(session.onFix(fix(0, 0.0).copy(time = null)))
        assertEquals(0, session.state().pointCount)
        assertNull(session.state().accuracyMeters)
    }

    @Test
    fun `holding twice keeps the first hold's time and closes the log once`() {
        val session = session()
        now = 0
        session.onFix(fix(0, 0.0))
        now = 10_000
        assertNotNull(session.hold(origin.plusSeconds(10)))
        now = 20_000
        assertNull(session.hold(origin.plusSeconds(20)), "already held")
        now = 30_000
        assertEquals(10.0, session.totalSeconds)
        assertEquals(2, session.state().pointCount)
    }

    @Test
    fun `the log isn't closed at or before its last point`() {
        val session = session()
        session.onFix(fix(5, 0.0))
        assertNull(session.pause(origin.plusSeconds(5)))
        assertEquals(1, session.state().pointCount)
    }

    @Test
    fun `nothing closes the log before the first point`() {
        assertNull(session().hold(origin))
    }

    @Test
    fun `speed shows once moving and clears on a pause`() {
        val session = session()
        for (s in 0L..20L) session.onFix(fix(s, s * 5.0))
        assertEquals(5.0, assertNotNull(session.state().currentSpeedMps), 0.5)
        session.pause(origin.plusSeconds(21))
        assertNull(session.state().currentSpeedMps)
    }

    @Test
    fun `status waits for a fix, records, and says when location is off`() {
        val session = session()
        assertEquals(RecordingStatus.WAITING, session.state().status)
        session.onFix(fix(0, 0.0, accuracy = 50.0))
        assertEquals(RecordingStatus.WAITING, session.state().status)
        session.onFix(fix(1, 0.0))
        assertEquals(RecordingStatus.RECORDING, session.state().status)

        session.locationOff = true
        assertEquals(RecordingStatus.LOCATION_OFF, session.state().status)
        session.locationOff = false
        assertEquals(RecordingStatus.RECORDING, session.state().status)

        session.locationOff = true
        session.pause(origin.plusSeconds(2))
        assertEquals(RecordingStatus.PAUSED, session.state().status)
    }

    @Test
    fun `location off before the first fix is said too`() {
        val session = session()
        session.locationOff = true
        assertEquals(RecordingStatus.LOCATION_OFF, session.state().status)
    }

    @Test
    fun `the activity is published and starts blank`() {
        val session = session()
        assertEquals("", session.state().activity)
        session.activity = "Hiking"
        assertEquals("Hiking", session.state().activity)
    }

    @Test
    fun `the colour slot is published`() {
        val session = session()
        session.colorSlot = 3
        assertEquals(3, session.colorSlot)
        assertEquals(3, session.state().colorSlot)
        assertFalse(session.locationOff)
    }

    /** A resumed log keeps its line, numbers and clock, and the gap to the next fix is a break. */
    @Test
    fun `continuing a log carries its numbers on, with a break before the next fix`() {
        val track = Track(
            name = null,
            points = TrackPoints.of(listOf(fix(0, 0.0), fix(10, 50.0)), listOf(fix(20, 60.0), fix(30, 100.0))),
            waypoints = listOf(Waypoint(fix(10, 50.0), "Gate")),
        )
        val session = session()
        now = 5_000
        session.continueFrom(track, distanceMeters = 90.0)

        // The two segments' own time (10 s each), not the gap between them nor the time since.
        assertEquals(20.0, session.totalSeconds, 0.001)
        assertEquals(4, session.state().pointCount)
        assertEquals(1, session.state().waypoints.size)
        assertEquals(fix(30, 100.0), session.state().lastPoint)

        session.onFix(fix(600, 2_000.0))
        session.onFix(fix(601, 2_010.0))
        assertEquals(100.0, session.distanceMeters, 0.1)
        assertContentEquals(intArrayOf(0, 2, 4), session.trace().segmentStarts())
    }

    @Test
    fun `continuing an empty log starts the clock at the first fix as usual`() {
        val session = session()
        session.continueFrom(Track(name = null, points = TrackPoints.EMPTY), distanceMeters = 0.0)
        assertFalse(session.timing)
        now = 1_000
        session.onFix(fix(0, 0.0))
        assertTrue(session.timing)
    }

    private fun savedLeg(session: RecordingSession) {
        val track = Track(
            name = null,
            points = TrackPoints.of(listOf(fix(0, 0.0), fix(30, 100.0))),
        )
        session.continueFrom(track, distanceMeters = 100.0)
        session.untouched = true
    }

    @Test
    fun `a continued leg with no point yet writes nothing when held or paused`() {
        val session = session()
        savedLeg(session)
        assertNull(session.hold(origin.plusSeconds(7_200)))
        session.release()
        assertNull(session.pause(origin.plusSeconds(7_201)))
    }

    @Test
    fun `its first accepted point, or a waypoint, makes the leg real`() {
        val first = session()
        savedLeg(first)
        assertTrue(first.untouched)
        first.onFix(fix(7_200, 5_000.0))
        assertFalse(first.untouched)
        assertNotNull(first.hold(origin.plusSeconds(7_260)))

        val second = session()
        savedLeg(second)
        second.addWaypoint("Café", origin.plusSeconds(7_200))
        assertFalse(second.untouched)
    }

    @Test
    fun `a rejected fix leaves the leg untouched`() {
        val session = session()
        savedLeg(session)
        assertNull(session.onFix(fix(7_200, 5_000.0, accuracy = 500.0)))
        assertTrue(session.untouched)
    }

    @Test
    fun `a continued leg's clock picks up where the saved track ended, not after the gap`() {
        val session = session()
        now = 1_000_000
        savedLeg(session)
        // The saved leg ran 30 s; hours may have passed since.
        assertEquals(30.0, session.totalSeconds, 0.001)
        now = 1_010_000
        assertEquals(40.0, session.totalSeconds, 0.001)
    }

    @Test
    fun `time spent paused is not counted once recording resumes`() {
        val session = session()
        now = 0
        session.onFix(fix(0, 0.0))
        now = 30_000
        session.pause(origin.plusSeconds(30))
        now = 330_000
        assertEquals(30.0, session.totalSeconds, 0.001)
        assertTrue(session.resume())
        assertEquals(30.0, session.totalSeconds, 0.001)
        now = 340_000
        assertEquals(40.0, session.totalSeconds, 0.001)
    }

    private val walking = 1.4
    private val limit = 2.0 / 3.6

    /** Seconds the auto-pause began and ended at, in the order they happened. */
    private val paused = mutableListOf<Long>()
    private val resumed = mutableListOf<Long>()

    /** One fix a second from [from] to [to], [mps] on from [startMeters]; returns where it ends up. */
    private fun go(session: RecordingSession, from: Long, to: Long, startMeters: Double, mps: Double): Double {
        for (second in from..to) {
            now = second * 1_000
            session.onFix(fix(second, startMeters + mps * (second - from)))
            session.takeAutoPause()?.let { if (it.paused) paused.add(second) else resumed.add(second) }
        }
        return startMeters + mps * (to - from)
    }

    @Test
    fun `an auto-pause says how long it has lasted`() {
        val session = session().apply { autoPauseMps = limit }
        val end = go(session, 0, 30, 0.0, walking)
        assertNull(session.autoPausedForMillis(), "walking")
        go(session, 31, 70, end, 0.0)
        assertTrue(session.autoPaused)
        assertEquals((70 - paused.single()) * 1_000, session.autoPausedForMillis())

        // Sparse fixes, as at the slower GPS rates: the walk off is still noticed, within a couple of fixes.
        for (i in 1..3) {
            val second = 70L + 15 * i
            now = second * 1_000
            session.onFix(fix(second, end + walking * 15 * i))
            session.takeAutoPause()?.let { if (!it.paused) resumed.add(second) }
        }
        assertFalse(session.autoPaused)
        assertEquals(1, resumed.size)
        assertNull(session.autoPausedForMillis())
    }

    @Test
    fun `without the setting a stop is never paused`() {
        val session = session()
        val end = go(session, 0, 30, 0.0, walking)
        go(session, 31, 120, end, 0.0)
        assertFalse(session.autoPaused)
        assertTrue(paused.isEmpty())
    }

    @Test
    fun `standing still pauses itself, and the clock and log stand still with it`() {
        val session = session().apply { autoPauseMps = limit }
        val end = go(session, 0, 30, 0.0, walking)
        assertFalse(session.autoPaused, "walking is not a stop")
        go(session, 31, 70, end, 0.0)

        assertTrue(session.autoPaused)
        assertEquals(1, paused.size)
        assertTrue(session.state().autoPaused)
        assertEquals(RecordingStatus.AUTO_PAUSED, session.state().status)
        val frozen = session.totalSeconds
        val points = session.state().pointCount
        assertTrue(frozen in 35.0..60.0, "stopped at $frozen s")

        go(session, 71, 200, end, 0.0)
        assertEquals(frozen, session.totalSeconds, 0.001)
        assertEquals(points, session.state().pointCount, "nothing is logged while paused")
        assertNull(session.hold(origin.plusSeconds(200)), "Stop doesn't stretch the log over the wait")
    }

    @Test
    fun `moving again carries on in a new segment with the wait left out`() {
        val session = session().apply { autoPauseMps = limit }
        val end = go(session, 0, 30, 0.0, walking)
        go(session, 31, 100, end, 0.0)
        go(session, 101, 130, end, walking)

        assertFalse(session.autoPaused)
        assertEquals(1, resumed.size)
        assertEquals(2, session.trace().segmentCount)
        val waited = (resumed.single() - paused.single()).toDouble()
        // The wait is out, bar the steps that told it was moving again, which the new segment starts with.
        assertTrue(session.totalSeconds in (130.0 - waited)..(130.0 - waited + 25.0), "${session.totalSeconds}")
        // And the clock says what the saved track will.
        val saved = TrackAnalyzer.analyze(Track(name = null, points = session.trace())).stats.totalDurationSeconds
        assertEquals(saved, session.totalSeconds, 5.0)
        assertEquals(RecordingStatus.RECORDING, session.state().status)
    }

    @Test
    fun `a slow stroll off from where it stopped still gets going`() {
        val session = session().apply { autoPauseMps = limit }
        val end = go(session, 0, 30, 0.0, walking)
        go(session, 31, 80, end, 0.0)
        assertTrue(session.autoPaused)
        // 0.4 m/s is under the limit: only the distance from the stop brings it back.
        go(session, 81, 140, end, 0.4)
        assertFalse(session.autoPaused)
        assertEquals(1, resumed.size)
    }

    @Test
    fun `Pause while auto-paused is a full pause that keeps the clock where it stopped`() {
        val session = session().apply { autoPauseMps = limit }
        val end = go(session, 0, 30, 0.0, walking)
        go(session, 31, 80, end, 0.0)
        val frozen = session.totalSeconds

        now = 100_000
        assertNull(session.pause(origin.plusSeconds(100)), "the log already ends where it stopped")
        assertTrue(session.paused)
        assertFalse(session.autoPaused)
        assertEquals(frozen, session.totalSeconds, 0.001)

        now = 200_000
        assertTrue(session.resume())
        assertEquals(frozen, session.totalSeconds, 0.001)
        now = 210_000
        assertEquals(frozen + 10.0, session.totalSeconds, 0.001)
    }

    @Test
    fun `turning it off mid-pause carries on at the next fix`() {
        val session = session().apply { autoPauseMps = limit }
        val end = go(session, 0, 30, 0.0, walking)
        go(session, 31, 80, end, 0.0)
        assertTrue(session.autoPaused)

        session.autoPauseMps = null
        go(session, 81, 82, end, 0.0)
        assertFalse(session.autoPaused)
        assertTrue(session.timing)
    }

    @Test
    fun `a continued leg is not auto-paused before it has a point`() {
        val session = session().apply { autoPauseMps = limit }
        savedLeg(session)
        now = 100_000
        assertNull(session.takeAutoPause())
        assertFalse(session.autoPaused)
    }

    @Test
    fun `a stop and a start lose none of the distance`() {
        fun distance(pauseBelow: Double?): Double {
            val session = session().apply { autoPauseMps = pauseBelow }
            var end = go(session, 0, 30, 0.0, walking)
            end = go(session, 31, 90, end, 0.0)
            go(session, 91, 130, end, walking)
            return session.distanceMeters
        }
        val plain = distance(null)
        assertEquals(plain, distance(limit), 5.0)
        assertEquals(1, resumed.size)
    }

    @Test
    fun `the line picks up where it was last still`() {
        val session = session().apply { autoPauseMps = limit }
        val end = go(session, 0, 30, 0.0, walking)
        go(session, 31, 90, end, 0.0)
        val events = mutableListOf<AutoPauseEvent>()
        for (second in 91L..130L) {
            now = second * 1_000
            session.onFix(fix(second, end + walking * (second - 91)))
            session.takeAutoPause()?.let { if (!it.paused) events += it }
        }
        val opening = events.single().opening
        assertTrue(opening.isNotEmpty())
        val first = opening.first()
        assertTrue(first.time!! >= origin.plusSeconds(80), "starts at the last still re-stamp, not the pause")
        assertEquals(fix(0, end).latitude, first.latitude, 0.0001)
    }

    @Test
    fun `jitter while stopped does not read as moving again`() {
        // Out and back by 6 m, and by 8 m: each fix is a move to the filter, but the net distance from the stop
        // never builds, even though the stop sits a few metres off from where the phone stands.
        for (jitter in listOf(6.0, 8.0)) {
            val session = session().apply { autoPauseMps = limit }
            val end = go(session, 0, 30, 0.0, walking)
            go(session, 31, 70, end, 0.0)
            assertTrue(session.autoPaused)
            for (second in 71L..140L) {
                now = second * 1_000
                session.onFix(fix(second, end + if (second % 2 == 0L) jitter else 0.0))
                session.takeAutoPause()
            }
            assertTrue(session.autoPaused, "jitter of $jitter m")
        }
    }
}
