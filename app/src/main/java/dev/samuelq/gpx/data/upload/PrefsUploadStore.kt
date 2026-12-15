package dev.samuelq.gpx.data.upload

import android.content.Context
import androidx.core.content.edit

/**
 * The upload list in one small preferences entry, a line per workout. Kept out of Room on
 * purpose: a database change would need a migration of the track table for a few bytes a track.
 */
class PrefsUploadStore(context: Context) : UploadStore {

    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun load(): Map<Long, UploadEntry> = decode(prefs.getString(KEY, null).orEmpty())

    override fun save(entries: Map<Long, UploadEntry>) = prefs.edit { putString(KEY, encode(entries)) }

    companion object {
        private const val FILE = "workout_uploads"
        private const val KEY = "entries"

        /** `trackId,uuid,STATUS` per line. */
        fun encode(entries: Map<Long, UploadEntry>): String =
            entries.values.sortedBy { it.trackId }.joinToString("\n") { "${it.trackId},${it.uuid},${it.status.name}" }

        /** Skips any line it can't read. */
        fun decode(text: String): Map<Long, UploadEntry> = text.lineSequence().mapNotNull { line ->
            val parts = line.split(',')
            if (parts.size != 3) return@mapNotNull null
            val id = parts[0].toLongOrNull() ?: return@mapNotNull null
            val status = UploadStatus.entries.firstOrNull { it.name == parts[2] } ?: return@mapNotNull null
            if (parts[1].isBlank()) return@mapNotNull null
            UploadEntry(id, parts[1], status)
        }.associateBy { it.trackId }
    }
}
