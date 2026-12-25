package dev.samuelq.gpx.core.analysis

import dev.samuelq.gpx.core.model.TrackPoint
import dev.samuelq.gpx.core.model.TrackPoints
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OffTrackTest {

    private val lat = 51.5
    private val lon = -0.1
    private val metersPerDegreeLat = 111_195.0

    private fun north(meters: Double) = TrackPoint(lat + meters / metersPerDegreeLat, lon)

    /** East of the origin by [meters] at the origin's latitude. */
    private fun east(meters: Double, northMeters: Double = 0.0) = TrackPoint(
        lat + northMeters / metersPerDegreeLat,
        lon + meters / (metersPerDegreeLat * kotlin.math.cos(Math.toRadians(lat))),
    )

    private fun distance(points: TrackPoints, point: TrackPoint) =
        distanceToTrackMeters(points, point.latitude, point.longitude)

    @Test
    fun `a position beside a segment is measured to the line, not to its ends`() {
        val line = TrackPoints.of(listOf(north(0.0), north(1000.0)))
        // Halfway along, 40 m to the side; the nearest recorded point is 500 m away.
        assertEquals(40.0, distance(line, east(40.0, northMeters = 500.0)), 0.5)
    }

    @Test
    fun `past the end of a segment the distance is to the end`() {
        val line = TrackPoints.of(listOf(north(0.0), north(100.0)))
        assertEquals(50.0, distance(line, north(150.0)), 0.5)
    }

    @Test
    fun `on the track is zero`() {
        val line = TrackPoints.of(listOf(north(0.0), north(100.0)))
        assertEquals(0.0, distance(line, north(30.0)), 0.01)
    }

    @Test
    fun `nothing connects across a gap between segments`() {
        val gapped = TrackPoints.of(listOf(north(0.0), north(100.0)), listOf(north(900.0), north(1000.0)))
        // Midway between the legs: a joined line would pass through here, a gapped one is 400 m from both.
        assertEquals(400.0, distance(gapped, north(500.0)), 1.0)
    }

    @Test
    fun `a track of one point is the distance to it`() {
        val single = TrackPoints.of(listOf(north(0.0)))
        assertEquals(30.0, distance(single, north(30.0)), 0.5)
    }

    @Test
    fun `a lone point segment among others still counts`() {
        val mixed = TrackPoints.of(listOf(north(0.0), north(100.0)), listOf(east(500.0)))
        assertEquals(10.0, distance(mixed, east(490.0)), 0.5)
    }

    @Test
    fun `an empty track is infinitely far`() {
        assertEquals(Double.POSITIVE_INFINITY, distance(TrackPoints.EMPTY, north(0.0)))
    }

    @Test
    fun `longitude across the antimeridian is the short way`() {
        val line = TrackPoints.of(listOf(TrackPoint(0.0, 179.9999), TrackPoint(0.001, 179.9999)))
        val across = distanceToTrackMeters(line, 0.0005, -179.9999)
        assertEquals(22.2, across, 1.0)
    }

    private var now = 0L

    /** Already on the track at the start, as most of the tests below want. */
    private fun monitor() = OffTrackMonitor(clock = { now }).also {
        now = 0
        it.onFix(0.0, null, 50.0)
    }

    private fun unarmedMonitor() = OffTrackMonitor(clock = { now })

    private fun OffTrackMonitor.fix(seconds: Long, distance: Double, accuracy: Double? = 5.0, limit: Double = 50.0): OffTrackEvent? {
        now = seconds * 1000
        return onFix(distance, accuracy, limit)
    }

    @Test
    fun `a detour has to last 15 seconds`() {
        val monitor = monitor()
        assertNull(monitor.fix(0, 100.0))
        assertNull(monitor.fix(14, 100.0))
        assertEquals(OffTrackEvent.WentOff(100.0), monitor.fix(15, 100.0))
        assertTrue(monitor.isOff)
    }

    @Test
    fun `coming back inside the limit restarts the 15 seconds`() {
        val monitor = monitor()
        assertNull(monitor.fix(0, 100.0))
        assertNull(monitor.fix(10, 20.0))
        assertNull(monitor.fix(12, 100.0))
        assertNull(monitor.fix(26, 100.0))
        assertEquals(OffTrackEvent.WentOff(100.0), monitor.fix(27, 100.0))
    }

    @Test
    fun `the fix's own accuracy is given the benefit of the doubt`() {
        val monitor = monitor()
        // 70 m off, but could be 40: not clearly over a 50 m limit.
        assertNull(monitor.fix(0, 70.0, accuracy = 30.0))
        assertNull(monitor.fix(30, 70.0, accuracy = 30.0))
        assertFalse(monitor.isOff)
    }

    @Test
    fun `a fix with no accuracy counts as exact`() {
        val monitor = monitor()
        assertNull(monitor.fix(0, 60.0, accuracy = null))
        assertEquals(OffTrackEvent.WentOff(60.0), monitor.fix(15, 60.0, accuracy = null))
    }

    @Test
    fun `exactly at the limit is on track`() {
        val monitor = monitor()
        assertNull(monitor.fix(0, 50.0, accuracy = null))
        assertNull(monitor.fix(30, 50.0, accuracy = null))
    }

    @Test
    fun `while off it reports the distance once a minute, not each fix`() {
        val monitor = monitor()
        monitor.fix(0, 100.0)
        assertEquals(OffTrackEvent.WentOff(100.0), monitor.fix(15, 100.0))
        assertNull(monitor.fix(16, 110.0))
        assertNull(monitor.fix(74, 120.0))
        assertEquals(OffTrackEvent.StillOff(130.0), monitor.fix(75, 130.0))
        assertNull(monitor.fix(76, 130.0))
        assertEquals(OffTrackEvent.StillOff(140.0), monitor.fix(135, 140.0))
    }

    @Test
    fun `back on track needs half the limit, so the edge doesn't flap`() {
        val monitor = monitor()
        monitor.fix(0, 100.0)
        monitor.fix(15, 100.0)
        // Inside the limit but not inside half of it: still off, and quiet.
        assertNull(monitor.fix(20, 40.0))
        assertTrue(monitor.isOff)
        assertEquals(OffTrackEvent.Back, monitor.fix(21, 25.0))
        assertFalse(monitor.isOff)
    }

    @Test
    fun `after coming back a new detour starts its grace again`() {
        val monitor = monitor()
        monitor.fix(0, 100.0)
        monitor.fix(15, 100.0)
        monitor.fix(20, 10.0)
        assertNull(monitor.fix(21, 100.0))
        assertNull(monitor.fix(35, 100.0))
        assertEquals(OffTrackEvent.WentOff(100.0), monitor.fix(36, 100.0))
    }

    @Test
    fun `a changed limit applies to the next fix`() {
        val monitor = monitor()
        assertNull(monitor.fix(0, 80.0, limit = 100.0))
        assertNull(monitor.fix(20, 80.0, limit = 100.0))
        assertNull(monitor.fix(21, 80.0, limit = 50.0))
        assertEquals(OffTrackEvent.WentOff(80.0), monitor.fix(36, 80.0, limit = 50.0))
    }

    @Test
    fun `reset forgets a detour`() {
        val monitor = monitor()
        monitor.fix(0, 100.0)
        monitor.fix(15, 100.0)
        monitor.reset()
        assertFalse(monitor.isOff)
        assertNull(monitor.fix(16, 100.0))
    }

    @Test
    fun `starting away from the track says nothing until it has been on it`() {
        val monitor = unarmedMonitor()
        assertNull(monitor.fix(0, 150.0))
        assertNull(monitor.fix(60, 150.0))
        assertNull(monitor.fix(120, 150.0))
        assertFalse(monitor.isArmed)
        assertFalse(monitor.isOff)
    }

    @Test
    fun `joining the track and then leaving it is a detour`() {
        val monitor = unarmedMonitor()
        assertNull(monitor.fix(0, 150.0))
        assertNull(monitor.fix(30, 20.0))
        assertTrue(monitor.isArmed)
        assertNull(monitor.fix(31, 100.0))
        assertEquals(OffTrackEvent.WentOff(100.0), monitor.fix(46, 100.0))
    }

    @Test
    fun `a poor fix far away does not arm it`() {
        val monitor = unarmedMonitor()
        // 80 m off with 100 m of doubt: not within the limit, however it might be.
        assertNull(monitor.fix(0, 80.0, accuracy = 100.0))
        assertFalse(monitor.isArmed)
    }

    @Test
    fun `reset disarms it`() {
        val monitor = monitor()
        assertTrue(monitor.isArmed)
        monitor.reset()
        assertFalse(monitor.isArmed)
    }
}
