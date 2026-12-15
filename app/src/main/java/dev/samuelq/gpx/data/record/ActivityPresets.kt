package dev.samuelq.gpx.data.record

import java.util.Locale

/**
 * The activities offered by the chip while recording. The name is the track's category and goes
 * into the GPX `<type>` as is, in English on purpose: the server matches it by keyword
 * (walk, hik, run, cycl, swim, row) to classify the workout, so don't translate or reword them.
 */
data class ActivityPreset(val name: String, val emoji: String)

object ActivityPresets {
    val DEFAULT = ActivityPreset("Walking", "🚶")

    val ALL: List<ActivityPreset> = listOf(
        DEFAULT,
        ActivityPreset("Hiking", "🥾"),
        ActivityPreset("Running", "🏃"),
        ActivityPreset("Cycling", "🚴"),
        ActivityPreset("Swimming", "🏊"),
        ActivityPreset("Other", "📍"),
    )

    private const val CUSTOM_EMOJI = "🏷️"

    /** The preset named [name], ignoring case, else null. */
    fun find(name: String): ActivityPreset? = ALL.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

    /** A symbol for any category: a preset's own, else one for a custom name that says what it is. */
    fun emojiFor(name: String): String {
        find(name)?.let { return it.emoji }
        val lower = name.lowercase(Locale.ROOT)
        return when {
            "walk" in lower -> ALL[0].emoji
            "hik" in lower || "trek" in lower -> ALL[1].emoji
            "run" in lower || "jog" in lower -> ALL[2].emoji
            "cycl" in lower || "bik" in lower || "ride" in lower -> ALL[3].emoji
            "swim" in lower -> ALL[4].emoji
            else -> CUSTOM_EMOJI
        }
    }
}
