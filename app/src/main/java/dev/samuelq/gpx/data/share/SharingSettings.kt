package dev.samuelq.gpx.data.share

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How long a tap on "share" runs. Stored by name. */
enum class ShareOption(val minutes: Int?) {
    /** For the running workout, then the tail. */
    WORKOUT(null),
    MIN_10(10),
    MIN_30(30),
    HOUR_1(60),
    HOUR_2(120),
    INDEFINITE(null),
}

data class SharingSettings(
    /** The live section is switched on. */
    val liveEnabled: Boolean = false,
    val liveUrl: String = "",
    /** Whether a token is stored; the token itself is never in state, so it can't be logged. */
    val hasLiveToken: Boolean = false,
    /** Minutes between positions: 1 or 2. */
    val intervalMinutes: Int = DEFAULT_INTERVAL_MINUTES,
    /** Every workout starts sharing by itself. */
    val shareWithEveryWorkout: Boolean = false,
    /** Sharing carries on this long after the workout ends. 0 stops with it. */
    val tailMinutes: Int = DEFAULT_TAIL_MINUTES,
    /** What the share button offers first. */
    val defaultOption: ShareOption = ShareOption.MIN_30,
    /** Finished recordings are sent to [uploadUrl]. */
    val uploadEnabled: Boolean = false,
    val uploadUrl: String = "",
    val hasUploadToken: Boolean = false,
    /** Counts every change to the upload's address, token or switch, so a refused upload tries again. */
    val uploadVersion: Int = 0,
    /** The server builds the workout while it is still going, from positions that carry the recording's id. */
    val partialWorkout: Boolean = false,
    /** Those positions go to [partialUrl] on their own, with no sharing session; off: they ride on the live pings. */
    val partialOwnUrl: Boolean = false,
    val partialUrl: String = "",
) {
    /** Sharing can be started: on, with a web address to send to. */
    val available: Boolean get() = liveEnabled && isHttpsUrl(liveUrl)

    /** Finished workouts can be uploaded: on, with a web address to send to. */
    val uploadAvailable: Boolean get() = uploadEnabled && isHttpsUrl(uploadUrl)

    /**
     * The live pings carry the recording's id. Only when the finished upload will follow to replace the partial, and
     * never when a separate address is chosen, even one not yet filled in: the id must not reach the live endpoint.
     */
    val partialViaSharing: Boolean get() = partialWorkout && !partialOwnUrl && uploadAvailable

    /** The recording sends its own positions to [partialUrl], whether or not anything is shared. */
    val partialSeparate: Boolean get() = partialWorkout && partialOwnUrl && uploadAvailable && isHttpsUrl(partialUrl)

    companion object {
        const val DEFAULT_INTERVAL_MINUTES = 1

        /** How often a position is sent, in minutes. */
        val INTERVAL_CHOICES = listOf(1, 2, 5, 15, 30, 60)

        /** The choice nearest [minutes] (the shorter on a tie), so a value an older version stored (2) lands on one. */
        fun intervalChoice(minutes: Int): Int = INTERVAL_CHOICES.minBy { abs(it - minutes) }
        const val DEFAULT_TAIL_MINUTES = 10
        val TAIL_CHOICES = listOf(0, 5, 10, 20, 30, 60)

        /** Secure only: the token travels with every position, and Android blocks plain http anyway. */
        fun isHttpsUrl(url: String): Boolean {
            val trimmed = url.trim()
            return trimmed.startsWith("https://") && trimmed.substringAfter("://").isNotBlank()
        }
    }
}

/** Tokens live in their own file, kept out of backups, and never in a log line. */
class SharingSettingsRepository(context: Context) {

    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    private val secrets: SharedPreferences = appContext.getSharedPreferences(SECRETS_FILE, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<SharingSettings> = _settings.asStateFlow()

    fun setLiveEnabled(on: Boolean) = update { putBoolean(KEY_LIVE_ENABLED, on) }

    fun setLiveUrl(url: String) = update { putString(KEY_LIVE_URL, url.trim()) }

    /** Blank removes it. */
    fun setLiveToken(token: String) {
        secrets.edit { if (token.isBlank()) remove(KEY_LIVE_TOKEN) else putString(KEY_LIVE_TOKEN, token.trim()) }
        _settings.value = read()
    }

    /** For the editor and the sender only. */
    fun liveToken(): String = secrets.getString(KEY_LIVE_TOKEN, null).orEmpty()

    fun setUploadEnabled(on: Boolean) = update {
        putBoolean(KEY_UPLOAD_ENABLED, on)
        bumpUploadVersion()
    }

    fun setUploadUrl(url: String) = update {
        putString(KEY_UPLOAD_URL, url.trim())
        bumpUploadVersion()
    }

    /** Blank removes it. */
    fun setUploadToken(token: String) {
        secrets.edit { if (token.isBlank()) remove(KEY_UPLOAD_TOKEN) else putString(KEY_UPLOAD_TOKEN, token.trim()) }
        update { bumpUploadVersion() }
    }

    /** For the editor and the uploader only. */
    fun uploadToken(): String = secrets.getString(KEY_UPLOAD_TOKEN, null).orEmpty()

    fun setPartialWorkout(on: Boolean) = update { putBoolean(KEY_PARTIAL, on) }

    fun setPartialOwnUrl(on: Boolean) = update { putBoolean(KEY_PARTIAL_OWN, on) }

    fun setPartialUrl(url: String) = update { putString(KEY_PARTIAL_URL, url.trim()) }

    private fun SharedPreferences.Editor.bumpUploadVersion() {
        putInt(KEY_UPLOAD_VERSION, prefs.getInt(KEY_UPLOAD_VERSION, 0) + 1)
    }

    fun setIntervalMinutes(minutes: Int) = update { putInt(KEY_INTERVAL, SharingSettings.intervalChoice(minutes)) }

    fun setShareWithEveryWorkout(on: Boolean) = update { putBoolean(KEY_AUTO, on) }

    fun setTailMinutes(minutes: Int) = update { putInt(KEY_TAIL, minutes.coerceAtLeast(0)) }

    fun setDefaultOption(option: ShareOption) = update { putString(KEY_DEFAULT_OPTION, option.name) }

    private inline fun update(crossinline edits: SharedPreferences.Editor.() -> Unit) {
        prefs.edit { edits() }
        _settings.value = read()
    }

    private fun read() = SharingSettings(
        liveEnabled = prefs.getBoolean(KEY_LIVE_ENABLED, false),
        liveUrl = prefs.getString(KEY_LIVE_URL, null).orEmpty(),
        hasLiveToken = secrets.getString(KEY_LIVE_TOKEN, null).isNullOrBlank().not(),
        intervalMinutes = SharingSettings.intervalChoice(
            prefs.getInt(KEY_INTERVAL, SharingSettings.DEFAULT_INTERVAL_MINUTES),
        ),
        shareWithEveryWorkout = prefs.getBoolean(KEY_AUTO, false),
        tailMinutes = prefs.getInt(KEY_TAIL, SharingSettings.DEFAULT_TAIL_MINUTES).coerceAtLeast(0),
        defaultOption = prefs.getString(KEY_DEFAULT_OPTION, null)
            ?.let { name -> ShareOption.entries.firstOrNull { it.name == name } }
            ?: ShareOption.MIN_30,
        uploadEnabled = prefs.getBoolean(KEY_UPLOAD_ENABLED, false),
        uploadUrl = prefs.getString(KEY_UPLOAD_URL, null).orEmpty(),
        hasUploadToken = secrets.getString(KEY_UPLOAD_TOKEN, null).isNullOrBlank().not(),
        uploadVersion = prefs.getInt(KEY_UPLOAD_VERSION, 0),
        partialWorkout = prefs.getBoolean(KEY_PARTIAL, false),
        partialOwnUrl = prefs.getBoolean(KEY_PARTIAL_OWN, false),
        partialUrl = prefs.getString(KEY_PARTIAL_URL, null).orEmpty(),
    )

    private companion object {
        const val FILE = "sharing_settings"
        const val SECRETS_FILE = "sharing_secrets"
        const val KEY_LIVE_ENABLED = "live_enabled"
        const val KEY_LIVE_URL = "live_url"
        const val KEY_LIVE_TOKEN = "live_token"
        const val KEY_INTERVAL = "interval_minutes"
        const val KEY_AUTO = "share_with_every_workout"
        const val KEY_TAIL = "tail_minutes"
        const val KEY_DEFAULT_OPTION = "default_option"
        const val KEY_UPLOAD_ENABLED = "upload_enabled"
        const val KEY_UPLOAD_URL = "upload_url"
        const val KEY_UPLOAD_TOKEN = "upload_token"
        const val KEY_UPLOAD_VERSION = "upload_version"
        const val KEY_PARTIAL = "partial_workout"
        const val KEY_PARTIAL_OWN = "partial_own_url"
        const val KEY_PARTIAL_URL = "partial_url"
    }
}
