package dev.samuelq.gpx.data.record

import dev.samuelq.gpx.core.analysis.FixFilter
import dev.samuelq.gpx.core.analysis.SpeedWindow
import dev.samuelq.gpx.core.analysis.TrackAnalyzer
import dev.samuelq.gpx.core.analysis.haversineMeters
import dev.samuelq.gpx.core.model.Track
import dev.samuelq.gpx.core.model.TrackPoint
import dev.samuelq.gpx.core.model.TrackPoints
import dev.samuelq.gpx.core.model.TrackPointsBuilder
import dev.samuelq.gpx.core.model.Waypoint
import java.time.Duration
import java.time.Instant
import kotlin.math.max

/**
 * One recording's running numbers and route for the UI; the WAL is the record of truth.
 * Thresholds are fixed for the run so both halves of a track mean the same thing.
 *
 * @param clock monotonic milliseconds.
 */
internal class RecordingSession(private val clock: () -> Long) {
    private val filter = FixFilter()
    private val speedWindow = SpeedWindow()

    var paused = false
        private set
    var distanceMeters = 0.0
        private set
    var pointCount = 0
        private set

    /** Kept through a pause, so a waypoint can still be dropped where the recording stopped. */
    private var lastPoint: TrackPoint? = null

    /** What the next point's distance is measured from; a pause clears it so the gap isn't bridged. */
    private var distanceFrom: TrackPoint? = null
    private var currentSpeedMps: Double? = null
    private var lastAccuracyMeters: Double? = null
    private val waypoints = mutableListOf<Waypoint>()

    /** Where the next waypoint goes, from when it was asked for rather than named. */
    private var marked: TrackPoint? = null

    /** First logged point, on [clock]; the recording starts where its data does. */
    private var startedAt: Long? = null

    private val tracePoints = TrackPointsBuilder()
    private var tracePublishedAt = 0

    /** On [clock]; elapsed stands still from either, as the log ends there. */
    private var pausedAt: Long? = null
    private var heldAt: Long? = null

    /** The route palette slot it's drawn in and will be saved with. */
    var colorSlot = 0

    /** What is being done, saved as the track's category; changeable at any time. Blank is none. */
    var activity = ""

    /** What the user's server knows this recording by; set once at the start. */
    var trackId: String? = null

    /** Set by the service as the provider goes and comes back. */
    var locationOff = false

    /** Another leg of a saved track, started from it rather than from a crash's log. */
    var continuing = false

    /** A continued track's new leg has no point or waypoint yet, so there is nothing to save over the row. */
    var untouched = false

    /**
     * The speed below which the recording pauses itself, and above [RESUME_FACTOR] times which it carries on;
     * null for off. Set before each fix, so a change in settings applies at once.
     */
    var autoPauseMps: Double? = null

    /** Slowed to a stop: nothing is logged and the clock stands still, but fixes still come to notice moving again. */
    var autoPaused = false
        private set

    /** When the current auto-pause began, on [clock]; only meaningful while [autoPaused]. */
    private var autoPausedAt = 0L

    /** How long the current auto-pause has lasted, or null if not auto-paused. */
    fun autoPausedForMillis(): Long? = if (autoPaused) clock() - autoPausedAt else null

    /** Fix time in seconds since speed first fell below the limit. */
    private var belowSince: Double? = null

    /**
     * While auto-paused: where it stopped, and what the filter let through since, unlogged. A run of
     * points at one place is kept as the latest of them, so the line picks up where it was last still.
     */
    private var stoppedAt: TrackPoint? = null
    private val shadow = ArrayList<TrackPoint>()

    /** Fix seconds of the first reading since stopping; the speed isn't trusted before a few seconds of them. */
    private var shadowSince = 0.0

    /** What the service has yet to write to the log after a fix. */
    private var autoPauseEvent: AutoPauseEvent? = null

    /** Stop was asked for; fixes wait on the answer. */
    private val held: Boolean get() = heldAt != null

    /** [totalSeconds] is counting. */
    val timing: Boolean get() = startedAt != null && pausedAt == null && heldAt == null

    /** Pauses and the gaps between legs left out, matching the saved track's `totalDurationSeconds`. */
    val totalSeconds: Double
        get() = startedAt?.let { ((listOfNotNull(pausedAt, heldAt).minOrNull() ?: clock()) - it) / 1000.0 } ?: 0.0

    /** Also on the first point, so the map shows a position as soon as there is one. */
    val traceDue: Boolean
        get() = tracePoints.size - tracePublishedAt >= TRACE_PUBLISH_EVERY ||
            (tracePublishedAt == 0 && tracePoints.size > 0)

    /**
     * Carries on [track], a log an interruption left, before any fix: its line, waypoints and
     * [distanceMeters], and the time its segments add up to, with a gap before what comes next.
     * The time since it ended is not counted: the clock carries on from where the track stopped.
     */
    fun continueFrom(track: Track, distanceMeters: Double) {
        val points = track.points
        for (segment in 0 until points.segmentCount) {
            tracePoints.startSegment()
            for (i in points.segmentStart(segment) until points.segmentEnd(segment)) logged(points[i])
        }
        tracePoints.startSegment()
        waypoints += track.waypoints
        this.distanceMeters = distanceMeters
        var recordedMillis = 0L
        for (segment in 0 until points.segmentCount) {
            val first = points.segmentStart(segment)
            val last = points.segmentEnd(segment) - 1
            if (last > first && points.hasTime(first) && points.hasTime(last)) {
                recordedMillis += points.timeMillis(last) - points.timeMillis(first)
            }
        }
        if (points.size > 0) startedAt = clock() - recordedMillis
    }

    /** Returns the point to log, or null if rejected or paused. */
    fun onFix(fix: TrackPoint): TrackPoint? {
        if (paused || held) return null
        val at = fix.time ?: return null
        lastAccuracyMeters = fix.accuracyMeters

        // A still point is the anchor re-stamped, so it gets this fix's accuracy, not the anchor's.
        val point = filter.pointFor(fix)?.copy(accuracyMeters = fix.accuracyMeters)
        val autoPause = autoPauseMps
        if (autoPaused) {
            if (autoPause != null && !movingAgain(point, at, autoPause)) return null
            endAutoPause(point)
        }
        if (point != null) {
            untouched = false
            record(point)
        }

        speedWindow.add(at.toEpochMilli() / 1000.0, distanceMeters)
        currentSpeedMps = speedWindow.speedMps
        if (autoPause != null) checkAutoPause(at, autoPause)
        return point
    }

    /** Adds [point] to the line and its distance, with a break if signal was lost before it. */
    private fun record(point: TrackPoint) {
        if (startedAt == null) startedAt = clock()
        val from = distanceFrom
        if (from != null && isGap(from, point)) {
            tracePoints.startSegment()
        } else if (from != null) {
            distanceMeters += haversineMeters(from, point)
        }
        distanceFrom = point
        logged(point)
    }

    /** Takes what the last fix did to the auto-pause, to write to the log. */
    fun takeAutoPause(): AutoPauseEvent? = autoPauseEvent.also { autoPauseEvent = null }

    /** Slow for [AUTO_PAUSE_DWELL_SECONDS] on end, so a light or a pause for breath doesn't cut a segment. */
    private fun checkAutoPause(at: Instant, limit: Double) {
        if (untouched || lastPoint == null) return
        val seconds = at.toEpochMilli() / 1000.0
        val speed = currentSpeedMps
        if (speed == null || speed >= limit) {
            belowSince = null
            return
        }
        val since = belowSince ?: seconds.also { belowSince = it }
        if (seconds - since < AUTO_PAUSE_DWELL_SECONDS) return

        // The log ends where it stood still, as Pause does; the filter and its anchor stay, to see the next step.
        autoPauseEvent = AutoPauseEvent(closing = closeAt(at), paused = true)
        autoPaused = true
        val now = clock()
        pausedAt = now
        autoPausedAt = now
        tracePoints.startSegment()
        distanceFrom = null
        currentSpeedMps = null
        speedWindow.reset()
        belowSince = null
        stoppedAt = lastPoint
        shadow.clear()
        lastPoint?.let(shadow::add)
        shadowSince = seconds
    }

    /**
     * Whether [point] says it is on the move again: how far it is from where it stopped, over the last
     * 10 s, back over the limit's 1.5 times, or [AUTO_PAUSE_DRIFT_METERS] away, so a slow stroll isn't lost.
     * Net distance, so jitter out and back doesn't add up.
     */
    private fun movingAgain(point: TrackPoint?, at: Instant, limit: Double): Boolean {
        val origin = stoppedAt ?: return true
        if (point != null) {
            val last = shadow.lastOrNull()
            if (last != null && last.latitude == point.latitude && last.longitude == point.longitude) {
                shadow[shadow.lastIndex] = point
            } else {
                shadow += point
                if (shadow.size > SHADOW_MAX) shadow.removeAt(0)
            }
        }
        val seconds = at.toEpochMilli() / 1000.0
        val away = shadow.lastOrNull()?.let { haversineMeters(origin, it) } ?: 0.0
        speedWindow.add(seconds, away)
        val error = 2 * (point?.accuracyMeters ?: lastAccuracyMeters ?: 0.0)
        if (point != null && away >= max(AUTO_PAUSE_DRIFT_METERS, error)) return true
        // The speed is only trusted with distance behind it: one jittery jump is brisk over 10 s, but not 15 m away.
        val speed = speedWindow.speedMps
        return seconds - shadowSince >= RESUME_MIN_SECONDS && speed != null &&
            speed >= limit * RESUME_FACTOR && away >= max(RESUME_MIN_METERS, error)
    }

    /**
     * The clock carries on from where it stopped, less the walk that is about to be logged, and the line
     * from where it was last still, so nothing between the stop and moving again is lost.
     */
    private fun endAutoPause(triggering: TrackPoint?) {
        autoPaused = false
        val opening = shadow.toList()
        val from = pausedAt
        if (from != null) {
            val first = opening.firstOrNull()?.time
            val last = opening.lastOrNull()?.time
            val replayed = if (first != null && last != null) Duration.between(first, last).toMillis() else 0L
            startedAt = startedAt?.plus((clock() - from - replayed).coerceAtLeast(0))
        }
        pausedAt = null
        clearAutoPause()
        speedWindow.reset()
        // All but the point that triggered it, which the caller logs as usual.
        val replay = if (triggering != null && opening.lastOrNull() === triggering) opening.dropLast(1) else opening
        for (point in replay) record(point)
        autoPauseEvent = AutoPauseEvent(closing = null, paused = false, opening = replay)
    }

    private fun clearAutoPause() {
        belowSince = null
        stoppedAt = null
        shadow.clear()
    }

    /**
     * Lost signal, which the saved track's analysis won't count as travel either. Its floor
     * only: the analysis also scales with the median interval, which a recording has yet to show.
     */
    private fun isGap(from: TrackPoint, to: TrackPoint): Boolean {
        val seconds = Duration.between(from.time ?: return false, to.time ?: return false).seconds
        return seconds > TrackAnalyzer.MIN_GAP_SECONDS
    }

    private fun logged(point: TrackPoint) {
        lastPoint = point
        pointCount++
        tracePoints.add(point)
    }

    /**
     * The last point again at [at], so the log ends where it stood still rather than
     * at the last fix to move. Null if paused or there is nothing to repeat.
     */
    private fun closeAt(at: Instant): TrackPoint? {
        if (paused || held || untouched || autoPaused) return null
        val last = lastPoint?.takeIf { it.time?.isBefore(at) == true } ?: return null
        return last.copy(time = at).also(::logged)
    }

    /** Waits for Stop's answer; returns the point that ends the log at [at], if any. */
    fun hold(at: Instant): TrackPoint? {
        val closing = closeAt(at)
        if (heldAt == null) heldAt = clock()
        return closing
    }

    /** Stop was cancelled. */
    fun release() {
        heldAt = null
    }

    /**
     * Starts a gap so resuming elsewhere doesn't count as travel. Returns the point that
     * ends the segment at [at], if any. Callers check [paused] first.
     */
    fun pause(at: Instant): TrackPoint? {
        val closing = closeAt(at)
        paused = true
        // From the auto-pause's own start, if there was one: the clock has stood still since.
        if (pausedAt == null) pausedAt = clock()
        autoPaused = false
        autoPauseEvent = null
        clearAutoPause()
        tracePoints.startSegment()
        distanceFrom = null
        currentSpeedMps = null
        filter.reset()
        speedWindow.reset()
        return closing
    }

    /** False if not paused. */
    fun resume(): Boolean {
        if (!paused) return false
        paused = false
        // The pause is not part of the workout: the clock carries on from where it stopped.
        val from = pausedAt
        if (from != null) startedAt = startedAt?.plus(clock() - from)
        pausedAt = null
        return true
    }

    /** Holds the last known position at [at] (the button press) for the next [addWaypoint]. */
    fun markWaypoint(at: Instant) {
        marked = lastPoint?.copy(time = at)
    }

    /** Where [markWaypoint] held, else the last known position at [at]. Null before the first fix. */
    fun addWaypoint(name: String, at: Instant): Waypoint? {
        val point = marked ?: lastPoint?.copy(time = at) ?: return null
        marked = null
        untouched = false
        val waypoint = Waypoint(point, name.trim().takeIf(String::isNotEmpty))
        waypoints += waypoint
        return waypoint
    }

    /** A snapshot sharing the builder's arrays, so publishing doesn't copy the recording. */
    fun trace(): TrackPoints {
        tracePublishedAt = tracePoints.size
        return tracePoints.snapshot()
    }

    fun state() = RecordingState.Active(
        paused = paused,
        autoPaused = autoPaused,
        pointCount = pointCount,
        distanceMeters = distanceMeters,
        totalSeconds = totalSeconds,
        lastPoint = lastPoint,
        currentSpeedMps = currentSpeedMps,
        accuracyMeters = lastAccuracyMeters,
        accuracyLimitMeters = FixFilter.MAX_ACCURACY_METERS,
        waypoints = waypoints.toList(),
        locationOff = locationOff,
        colorSlot = colorSlot,
        activity = activity,
        trackId = trackId,
        continuing = continuing,
    )

    private companion object {
        /** Fixes between live-trace snapshots, since each re-projects every route on the map. */
        const val TRACE_PUBLISH_EVERY = 5

        /** On top of the speed's own 10 s window. */
        const val AUTO_PAUSE_DWELL_SECONDS = 10.0

        /** Pauses at the limit and carries on a good step faster, so it doesn't flicker around it. */
        const val RESUME_FACTOR = 1.5

        /** Walking away from where it stopped carries on whatever the speed, so slow steps are not lost. */
        const val AUTO_PAUSE_DRIFT_METERS = 25.0

        /** The least net distance from the stop that the speed alone may resume on; a stand's jitter is under it. */
        const val RESUME_MIN_METERS = 15.0

        /** A single jittery step over a couple of seconds reads as brisk, so the speed waits for this. */
        const val RESUME_MIN_SECONDS = 8.0

        /** Of unlogged points, which a café's worth of standing re-stamps would otherwise fill. */
        const val SHADOW_MAX = 120
    }
}

/** The log's part in an auto-pause: the point that ends the segment, then its break; or just the way back. */
internal class AutoPauseEvent(
    val closing: TrackPoint?,
    val paused: Boolean,
    /** On the way back: the points from where it was last still, which come before the one that returned it. */
    val opening: List<TrackPoint> = emptyList(),
)
