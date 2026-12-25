package dev.samuelq.gpx.data.record

/**
 * How often the recorder asks the GPS for a fix. Moving or just stopped it is every second; the longer
 * an auto-pause lasts the slower it gets, so a long stop on a bench doesn't keep the receiver busy.
 * Moving again is judged from the fixes, so the walk off is noticed up to one interval late.
 */
internal object GpsRate {
    const val MOVING_MILLIS = 1_000L
    const val IDLE_MILLIS = 15_000L
    const val LONG_IDLE_MILLIS = 60_000L

    /** How long an auto-pause lasts before each slower rate. */
    const val IDLE_AFTER_MILLIS = 5 * 60_000L
    const val LONG_IDLE_AFTER_MILLIS = 20 * 60_000L

    /** [autoPausedForMillis] is null unless auto-paused. */
    fun intervalMillis(autoPausedForMillis: Long?): Long = when {
        autoPausedForMillis == null || autoPausedForMillis < IDLE_AFTER_MILLIS -> MOVING_MILLIS
        autoPausedForMillis < LONG_IDLE_AFTER_MILLIS -> IDLE_MILLIS
        else -> LONG_IDLE_MILLIS
    }
}
