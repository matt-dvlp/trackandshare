package dev.samuelq.gpx.data.track

import dev.samuelq.gpx.data.db.TrackEntity
import java.util.Locale

/**
 * What the user decided about each category: the colour its tracks are drawn in, and whether
 * they always show on the map. Categories ignore case, so both are kept by [keyOf].
 */
data class CategoryStyles(
    /** ARGB the user picked, by [keyOf]; a category without one has its [defaultColor]. */
    val colors: Map<String, Int> = emptyMap(),
    /** The [keyOf] of each category whose tracks always show on the map. */
    val alwaysOn: Set<String> = emptySet(),
) {
    fun isAlwaysOn(category: String?): Boolean = keyOf(category) in alwaysOn

    /** Whether the track is on the map: switched on itself, or in a category that always is. */
    fun shown(track: TrackEntity): Boolean = track.visible || isAlwaysOn(track.category)

    fun hasCustomColor(category: String?): Boolean = keyOf(category) in colors

    /** ARGB the category's tracks are drawn in; [palette] is the theme's route colours, for the defaults. */
    fun colorOf(category: String?, palette: List<Int>): Int =
        colors[keyOf(category)] ?: defaultColor(category, palette)

    companion object {
        /** The key of a category, blank for none. */
        fun keyOf(category: String?): String = category?.trim()?.lowercase(Locale.ROOT).orEmpty()

        /** Uncategorised, or a category nobody coloured: not a hue that means something else. */
        val NEUTRAL: Int = 0xFF7D8590.toInt()

        // The presets, by palette slot. Red stays free, and nothing is near the live track's orange.
        private val PRESET_SLOTS = mapOf(
            "walking" to RouteColor.Green.ordinal,
            "hiking" to RouteColor.Yellow.ordinal,
            "running" to RouteColor.Magenta.ordinal,
            "cycling" to RouteColor.Blue.ordinal,
            "swimming" to RouteColor.Cyan.ordinal,
        )

        fun defaultColor(category: String?, palette: List<Int>): Int =
            PRESET_SLOTS[keyOf(category)]?.let { palette.getOrNull(it) } ?: NEUTRAL
    }
}

/** The colour of the track being recorded, until it's saved and takes its category's. */
object LiveRouteColor {
    val LIGHT: Int = 0xFFE65100.toInt()
    val DARK: Int = 0xFFFF9800.toInt()
}
