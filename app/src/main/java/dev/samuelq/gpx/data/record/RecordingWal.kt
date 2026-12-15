package dev.samuelq.gpx.data.record

import dev.samuelq.gpx.core.model.Track
import dev.samuelq.gpx.core.model.TrackPoint
import dev.samuelq.gpx.core.model.TrackPointsBuilder
import dev.samuelq.gpx.core.model.Waypoint
import dev.samuelq.gpx.core.model.isValidCoordinate
import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.FileWriter
import java.io.IOException
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.zip.CRC32

/**
 * Append-only recording log, one flushed line per fix, so a crash mid-recording stays
 * recoverable (a half-written GPX would not be).
 *
 * ```
 * V,<version>*<crc>                                            the format, the first line
 * <epochMillis>,<lat>,<lon>,[<ele>],[<accuracyMeters>]*<crc>   a fix
 * -*<crc>                                                      a segment break
 * W,<epochMillis>,<lat>,<lon>,[<ele>],[<base64 name>]*<crc>    a waypoint
 * C,<Garmin colour name>*<crc>                                 the line's colour; the last holds
 * A,<base64 activity>*<crc>                                    the activity (the GPX type); the last holds
 * T,<uuid>*<crc>                                              the id the server knows it by; the first holds
 * R,<row id>*<crc>                                             the saved track this carries on; the first holds
 * ```
 *
 * The CRC-32 of the line before the `*` drops one a power cut tore or storage corrupted.
 * Base64 keeps commas and newlines in names from breaking the format. A log from a newer
 * [VERSION], which an update may change the format for, isn't read.
 */
class RecordingWal private constructor(val file: File, private val writer: BufferedWriter) : Closeable {

    fun append(point: TrackPoint, flush: Boolean = true) {
        val elevation = point.elevation?.toString() ?: ""
        val accuracy = point.accuracyMeters?.toString() ?: ""
        writeLine(
            "${point.time?.toEpochMilli() ?: 0},${point.latitude},${point.longitude},$elevation,$accuracy",
            flush,
        )
    }

    fun appendBreak() = writeLine(BREAK)

    fun appendWaypoint(waypoint: Waypoint, flush: Boolean = true) {
        val point = waypoint.point
        val elevation = point.elevation?.toString() ?: ""
        val name = waypoint.name
            ?.let { Base64.getEncoder().encodeToString(it.toByteArray(Charsets.UTF_8)) }
            ?: ""
        writeLine(
            "$WAYPOINT,${point.time?.toEpochMilli() ?: 0},${point.latitude},${point.longitude},$elevation,$name",
            flush,
        )
    }

    fun appendColor(garminName: String, flush: Boolean = true) = writeLine("$COLOR_PREFIX$garminName", flush)

    /** Blank clears it. Base64, as a free-text name may hold commas. */
    fun appendActivity(name: String, flush: Boolean = true) {
        val encoded = Base64.getEncoder().encodeToString(name.toByteArray(Charsets.UTF_8))
        writeLine("$ACTIVITY_PREFIX$encoded", flush)
    }

    /** The id this recording goes by on the user's server (live pings and the final upload). */
    fun appendTrackId(id: String) = writeLine("$TRACK_PREFIX$id")

    /** The saved track (its row) this recording carries on; Stop writes over it rather than adding another. */
    fun appendContinues(row: Long) = writeLine("$ROW_PREFIX$row")

    /**
     * Writes what [track] holds as a log would have: its segments (a break between each, and one after, for
     * the gap before what comes next), waypoints, [colorName] and [activity]. One flush, not one a line.
     */
    fun appendTrack(track: Track, colorName: String, activity: String) {
        val points = track.points
        for (segment in 0 until points.segmentCount) {
            if (segment > 0) writeLine(BREAK, flush = false)
            for (i in points.segmentStart(segment) until points.segmentEnd(segment)) append(points[i], flush = false)
        }
        writeLine(BREAK, flush = false)
        track.waypoints.forEach { appendWaypoint(it, flush = false) }
        appendColor(colorName, flush = false)
        appendActivity(activity, flush = false)
        writer.flush()
    }

    private fun writeLine(line: String, flush: Boolean = true) {
        writer.write("$line$CHECK${checksum(line)}")
        writer.newLine()
        if (flush) writer.flush()
    }

    override fun close() = writer.close()

    companion object {
        private const val BREAK = "-"
        private const val WAYPOINT = "W"
        private const val WAYPOINT_PREFIX = "$WAYPOINT,"
        private const val COLOR_PREFIX = "C,"
        private const val ACTIVITY_PREFIX = "A,"
        private const val TRACK_PREFIX = "T,"
        private const val ROW_PREFIX = "R,"
        private const val VERSION_PREFIX = "V,"
        private const val VERSION = 1
        private const val CHECK = '*'

        /** Opens [file] for appending, never truncating. */
        fun open(file: File): RecordingWal {
            file.parentFile?.mkdirs()
            val fresh = file.length() == 0L
            return RecordingWal(file, FileWriter(file, true).buffered()).apply {
                if (fresh) writeLine("$VERSION_PREFIX$VERSION")
            }
        }

        private fun checksum(line: String): String =
            "%08x".format(CRC32().apply { update(line.toByteArray(Charsets.UTF_8)) }.value)

        /** The line without its checksum, or null if that doesn't match or is missing. */
        private fun verified(line: String): String? {
            val at = line.lastIndexOf(CHECK)
            if (at < 0) return null
            val content = line.substring(0, at)
            return content.takeIf { line.substring(at + 1) == checksum(it) }
        }

        /** The server id logged at the start of [file], or null for a log without one (older, or unreadable). */
        fun trackId(file: File): String? {
            if (!file.exists()) return null
            return try {
                file.useLines { lines ->
                    lines.mapNotNull { verified(it.trim()) }
                        .firstOrNull { it.startsWith(TRACK_PREFIX) }
                        ?.removePrefix(TRACK_PREFIX)
                        ?.takeIf { runCatching { UUID.fromString(it) }.isSuccess && it == it.lowercase() }
                }
            } catch (_: IOException) {
                null
            }
        }

        /** The saved track's row this log carries on, or null for a recording of its own. */
        fun continuedRow(file: File): Long? {
            if (!file.exists()) return null
            return try {
                file.useLines { lines ->
                    lines.mapNotNull { verified(it.trim()) }
                        .firstOrNull { it.startsWith(ROW_PREFIX) }
                        ?.removePrefix(ROW_PREFIX)
                        ?.toLongOrNull()
                }
            } catch (_: IOException) {
                null
            }
        }

        /** Rebuilds a track from a log, dropping torn, corrupt or malformed lines. */
        fun recover(file: File): Track? {
            if (!file.exists()) return null

            val points = TrackPointsBuilder()
            val waypoints = mutableListOf<Waypoint>()
            var color: String? = null
            var activity: String? = null

            file.useLines { lines ->
                for (line in lines) {
                    val text = verified(line.trim()) ?: continue
                    when {
                        text.startsWith(VERSION_PREFIX) ->
                            if (text.removePrefix(VERSION_PREFIX).toIntOrNull() != VERSION) return null
                        text == BREAK -> points.startSegment()
                        text.startsWith(WAYPOINT_PREFIX) -> parseWaypoint(text)?.let(waypoints::add)
                        text.startsWith(COLOR_PREFIX) -> color = text.removePrefix(COLOR_PREFIX)
                        text.startsWith(ACTIVITY_PREFIX) -> activity = parseActivity(text.removePrefix(ACTIVITY_PREFIX))
                        else -> parsePoint(text)?.let(points::add)
                    }
                }
            }
            if (points.size == 0) return null
            return Track(name = null, type = activity, points = points.build(), waypoints = waypoints, displayColor = color)
        }

        /** The decoded name, or null if blank or not valid base64. */
        private fun parseActivity(encoded: String): String? =
            runCatching { String(Base64.getDecoder().decode(encoded), Charsets.UTF_8) }.getOrNull()
                ?.trim()?.takeIf(String::isNotEmpty)

        private fun parsePoint(line: String): TrackPoint? {
            val parts = line.split(',')
            if (parts.size != 5) return null
            val millis = parts[0].toLongOrNull() ?: return null
            val latitude = parts[1].toDoubleOrNull() ?: return null
            val longitude = parts[2].toDoubleOrNull() ?: return null
            if (!isValidCoordinate(latitude, longitude)) return null
            return TrackPoint(
                latitude = latitude,
                longitude = longitude,
                elevation = parts[3].toDoubleOrNull(),
                time = millis.takeIf { it > 0 }?.let(Instant::ofEpochMilli),
                accuracyMeters = parts[4].toDoubleOrNull(),
            )
        }

        private fun parseWaypoint(line: String): Waypoint? {
            val parts = line.split(',', limit = 6)
            if (parts.size < 6) return null
            val millis = parts[1].toLongOrNull() ?: return null
            val latitude = parts[2].toDoubleOrNull() ?: return null
            val longitude = parts[3].toDoubleOrNull() ?: return null
            if (!isValidCoordinate(latitude, longitude)) return null
            val name = parts[5].takeIf(String::isNotEmpty)?.let {
                runCatching { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }.getOrNull()
            }
            return Waypoint(
                TrackPoint(
                    latitude = latitude,
                    longitude = longitude,
                    elevation = parts[4].toDoubleOrNull(),
                    time = millis.takeIf { it > 0 }?.let(Instant::ofEpochMilli),
                ),
                name,
            )
        }
    }
}
