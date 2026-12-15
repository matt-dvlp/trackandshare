package dev.samuelq.gpx.data.share

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * One position as it goes to the user's own server. [timeMillis] is when the phone measured it,
 * never when it was sent, so a retried point lands in its own place and the server can recognise it.
 */
data class LiveFix(
    val latitude: Double,
    val longitude: Double,
    val timeMillis: Long,
    val accuracyMeters: Double? = null,
    /** Above sea level, metres. */
    val altitudeMeters: Double? = null,
    val speedMps: Double? = null,
    val bearingDegrees: Double? = null,
    val batteryPercent: Int? = null,
    /** The recording's activity while one runs; null otherwise. */
    val activity: String? = null,
    /** The recording's id on the server, only when the user asked for a partial workout online. */
    val track: String? = null,
) {
    /**
     * The request body. Fixed format, written by hand so no library is needed: unknown or
     * non-finite numbers are left out rather than sent as 0.
     */
    fun toJson(): String = buildString {
        append("{\"kind\":\"live\"")
        number("lat", latitude)
        number("lon", longitude)
        append(",\"time\":").append(timeMillis)
        number("accuracy", accuracyMeters)
        number("altitude", altitudeMeters)
        number("speed", speedMps)
        number("bearing", bearingDegrees)
        if (batteryPercent != null) append(",\"battery\":").append(batteryPercent)
        if (!activity.isNullOrBlank()) {
            append(",\"activity\":\"")
            escape(activity.trim())
            append('"')
        }
        if (!track.isNullOrBlank()) {
            append(",\"track\":\"")
            escape(track.trim())
            append('"')
        }
        append('}')
    }

    private fun StringBuilder.number(name: String, value: Double?) {
        if (value == null || !value.isFinite()) return
        // Six decimals (about 0.1 m of position), plain notation, no exponent.
        val text = BigDecimal(value).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        append(",\"").append(name).append("\":").append(text)
    }

    private fun StringBuilder.escape(text: String) {
        for (c in text) {
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c < ' ' -> append(' ')
                else -> append(c)
            }
        }
    }
}
