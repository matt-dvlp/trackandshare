package dev.samuelq.gpx.core.analysis

import dev.samuelq.gpx.core.model.TrackPoints
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot

private const val EARTH_RADIUS_METERS = 6_371_008.8
private const val RADIANS_PER_DEGREE = PI / 180.0

/**
 * How far, in metres, ([latitude], [longitude]) is from the nearest part of [points]: the nearest
 * point on any segment's line, not just the nearest recorded point, so a sparse track has no
 * false gaps. Nothing connects across a segment start. Infinity for an empty track.
 *
 * A flat projection around the position: exact enough over the few hundred metres that matter,
 * and far from the trigonometry a great-circle distance to every segment would cost each second.
 */
public fun distanceToTrackMeters(points: TrackPoints, latitude: Double, longitude: Double): Double {
    if (points.size == 0) return Double.POSITIVE_INFINITY
    val metersPerDegreeLatitude = EARTH_RADIUS_METERS * RADIANS_PER_DEGREE
    val metersPerDegreeLongitude = metersPerDegreeLatitude * cos(latitude * RADIANS_PER_DEGREE)

    fun x(i: Int): Double {
        var d = points.longitude(i) - longitude
        // The short way round the antimeridian.
        if (d > 180.0) d -= 360.0 else if (d < -180.0) d += 360.0
        return d * metersPerDegreeLongitude
    }

    fun y(i: Int): Double = (points.latitude(i) - latitude) * metersPerDegreeLatitude

    var best = Double.POSITIVE_INFINITY
    for (segment in 0 until points.segmentCount) {
        val start = points.segmentStart(segment)
        val end = points.segmentEnd(segment)
        if (end - start == 1) {
            best = minOf(best, hypot(x(start), y(start)))
            continue
        }
        var ax = x(start)
        var ay = y(start)
        for (i in start + 1 until end) {
            val bx = x(i)
            val by = y(i)
            best = minOf(best, distanceToSegment(ax, ay, bx, by))
            ax = bx
            ay = by
        }
    }
    return best
}

/** From the origin to the segment a to b, in the plane. */
private fun distanceToSegment(ax: Double, ay: Double, bx: Double, by: Double): Double {
    val dx = bx - ax
    val dy = by - ay
    val lengthSquared = dx * dx + dy * dy
    if (lengthSquared == 0.0) return hypot(ax, ay)
    // Where the origin's shadow falls along a to b, held to the segment.
    val t = ((-ax * dx) + (-ay * dy)) / lengthSquared
    val along = t.coerceIn(0.0, 1.0)
    return hypot(ax + along * dx, ay + along * dy)
}

/** What [OffTrackMonitor] says changed; nothing is said while it stays as it was. */
public sealed interface OffTrackEvent {
    /** Away from the track for long enough to say so, [meters] off it. */
    public data class WentOff(val meters: Double) : OffTrackEvent

    /** Still away, [meters] off it, at most once a [OffTrackMonitor.REPEAT_MILLIS]. */
    public data class StillOff(val meters: Double) : OffTrackEvent

    public data object Back : OffTrackEvent
}

/**
 * Turns a stream of distances from a track into the few moments worth telling the user about.
 * Off track once the distance, less the fix's own uncertainty, has stayed over the limit for
 * [GRACE_MILLIS]; back only within half the limit, so wandering along the edge doesn't flap.
 * Says nothing until it has seen a fix within the limit ([isArmed]): setting off from a car park
 * 150 m from the trail isn't straying from it. [clock] is in milliseconds and only has to run forward.
 */
public class OffTrackMonitor(private val clock: () -> Long) {

    private var overSince: Long? = null
    private var alertedAt = 0L

    /** Whether it has said [OffTrackEvent.WentOff] and not yet [OffTrackEvent.Back]. */
    public var isOff: Boolean = false
        private set

    /** Whether a fix has been within the limit yet, so that leaving the track can be told from not having reached it. */
    public var isArmed: Boolean = false
        private set

    /** Forgets everything, for a different track or a new recording. */
    public fun reset() {
        clearDetour()
        isArmed = false
    }

    private fun clearDetour() {
        overSince = null
        alertedAt = 0L
        isOff = false
    }

    /** [accuracyMeters] is the fix's, or null if it gave none. */
    public fun onFix(distanceMeters: Double, accuracyMeters: Double?, limitMeters: Double): OffTrackEvent? {
        val now = clock()
        if (isOff) {
            if (distanceMeters <= limitMeters / 2.0) {
                // Still armed: it is on the track, and the next detour counts.
                clearDetour()
                return OffTrackEvent.Back
            }
            if (now - alertedAt >= REPEAT_MILLIS) {
                alertedAt = now
                return OffTrackEvent.StillOff(distanceMeters)
            }
            return null
        }
        if (!isArmed) {
            if (distanceMeters > limitMeters) return null
            isArmed = true
        }
        val effective = (distanceMeters - (accuracyMeters ?: 0.0)).coerceAtLeast(0.0)
        if (effective <= limitMeters) {
            overSince = null
            return null
        }
        val since = overSince ?: now.also { overSince = it }
        if (now - since < GRACE_MILLIS) return null
        isOff = true
        alertedAt = now
        return OffTrackEvent.WentOff(distanceMeters)
    }

    public companion object {
        /** Over the limit this long before it counts, so a bad fix or a corner cut isn't a detour. */
        public const val GRACE_MILLIS: Long = 15_000L

        /** Between updates of how far off it is. */
        public const val REPEAT_MILLIS: Long = 60_000L
    }
}
