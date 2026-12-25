package dev.samuelq.gpx.data.settings

import android.app.UiModeManager
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.samuelq.gpx.core.model.UnitSystem
import dev.samuelq.gpx.data.track.CategoryStyles
import dev.samuelq.gpx.data.track.RouteColor
import dev.samuelq.gpx.data.track.RouteColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Settings(
    val units: UnitSystem = UnitSystem.METRIC,
    val theme: AppTheme = AppTheme.SYSTEM,
    val mapStyle: MapStyle = MapStyle.FLAT,
    /** ARGB by [RouteColor.ordinal], for the light and dark themes. */
    val routeColorsLight: List<Int> = RouteColors.LIGHT,
    val routeColorsDark: List<Int> = RouteColors.DARK,
    /** While following, the direction of travel is up. */
    val turnToHeading: Boolean = true,
    /** 0 is off; 1 to 3 pick one of [AutoPause]'s speeds, in the units' own. */
    val autoPauseLevel: Int = 0,
    /** Colour and map visibility per category. */
    val categoryStyles: CategoryStyles = CategoryStyles(),
    /** How far from a followed track, in metres, counts as off it; one of [OffTrackLimit.OPTIONS]. */
    val offTrackMeters: Int = OffTrackLimit.DEFAULT,
)

/** The distances the off-track warning can be set to. */
object OffTrackLimit {
    const val DEFAULT = 50
    val OPTIONS = listOf(30, 50, 100, 200)

    /** The nearest option, so a stored value that was once offered still means something. */
    fun coerce(meters: Int): Int = OPTIONS.minByOrNull { kotlin.math.abs(it - meters) } ?: DEFAULT
}

/** The speed a recording pauses itself below, which it needs to pick up again 1.5 times over. */
object AutoPause {
    const val LEVELS = 3
    private val KMH = doubleArrayOf(2.0, 3.0, 5.0)
    private val MPH = doubleArrayOf(1.0, 2.0, 3.0)

    /** What the level is named in [units]: 2 km/h or 1 mph. Null for off. */
    fun label(level: Int, units: UnitSystem): Int? =
        if (level in 1..LEVELS) (if (units == UnitSystem.METRIC) KMH else MPH)[level - 1].toInt() else null

    /** Null for off. */
    fun metersPerSecond(level: Int, units: UnitSystem): Double? = label(level, units)?.let {
        it * (if (units == UnitSystem.METRIC) 1000.0 else 1609.344) / 3600.0
    }
}

/** Light or dark, or the system's. Stored by name. */
enum class AppTheme {
    SYSTEM,
    LIGHT,
    DARK,
}

/**
 * How the basemap is coloured; each follows the light or dark theme. Flat takes the app's own
 * colours and one green for all vegetation, natural uses atlas colours. Stored by name.
 */
enum class MapStyle {
    FLAT,
    NATURAL,
}

/** The library's order, which the map stacks by too, the list's top drawn on top. */
enum class TrackSort(
    /** The way it runs when picked: newest and longest first, names A to Z. */
    val naturallyDescending: Boolean,
) {
    RECENT(true),
    DATE(true),
    DISTANCE(true),
    DURATION(true),
    NAME(false),
}

/** A sort and which way it runs. */
data class TrackOrder(val sort: TrackSort, val descending: Boolean = sort.naturallyDescending)

/** `SharedPreferences` rather than DataStore, to avoid a dependency for a handful of keys. */
class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private val uiModeManager = context.getSystemService(UiModeManager::class.java)

    private val _settings = MutableStateFlow(read())

    val settings: StateFlow<Settings> = _settings.asStateFlow()

    /** Apart from [settings] so a re-sort doesn't recompose everything that reads them. */
    private val _trackOrder = MutableStateFlow(readTrackOrder())
    val trackOrder: StateFlow<TrackOrder> = _trackOrder.asStateFlow()

    /** Runs its natural way; [setTrackSortDescending] turns it round. */
    fun setTrackSort(sort: TrackSort) = setTrackOrder(TrackOrder(sort))

    fun setTrackSortDescending(descending: Boolean) = setTrackOrder(_trackOrder.value.copy(descending = descending))

    private fun setTrackOrder(order: TrackOrder) {
        prefs.edit {
            putString(KEY_TRACK_SORT, order.sort.name)
            putBoolean(KEY_TRACK_SORT_DESCENDING, order.descending)
        }
        _trackOrder.value = order
    }

    private fun readTrackOrder(): TrackOrder {
        val sort = prefs.getString(KEY_TRACK_SORT, null)
            ?.let { name -> TrackSort.entries.firstOrNull { it.name == name } }
            ?: TrackSort.DATE
        return TrackOrder(sort, prefs.getBoolean(KEY_TRACK_SORT_DESCENDING, sort.naturallyDescending))
    }

    fun setUnits(units: UnitSystem) = update { putString(KEY_UNITS, units.name) }

    fun setTheme(theme: AppTheme) {
        update { putString(KEY_THEME, theme.name) }
        applyTheme()
    }

    /**
     * The platform's per-app night mode rather than Compose alone, so system bars, platform
     * dialogs and `values-night` follow too. The system keeps it, but not through a restore, so
     * it's reapplied at launch.
     */
    fun applyTheme() {
        uiModeManager.setApplicationNightMode(
            when (_settings.value.theme) {
                AppTheme.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
                AppTheme.LIGHT -> UiModeManager.MODE_NIGHT_NO
                AppTheme.DARK -> UiModeManager.MODE_NIGHT_YES
            },
        )
    }

    fun setMapStyle(style: MapStyle) = update { putString(KEY_MAP_STYLE, style.name) }

    fun setTurnToHeading(turn: Boolean) = update { putBoolean(KEY_TURN_TO_HEADING, turn) }

    fun setOffTrackMeters(meters: Int) = update { putInt(KEY_OFF_TRACK, OffTrackLimit.coerce(meters)) }

    fun setAutoPauseLevel(level: Int) = update { putInt(KEY_AUTO_PAUSE, level.coerceIn(0, AutoPause.LEVELS)) }

    /** Null restores the default. Keyed by the slot's name, which is never renamed. */
    fun setRouteColor(dark: Boolean, slot: RouteColor, argb: Int?) = update {
        val key = routeColorKey(dark, slot)
        if (argb == null) remove(key) else putInt(key, argb)
    }

    /** Null restores the category's default colour. A blank [category] is the uncategorised tracks. */
    fun setCategoryColor(category: String?, argb: Int?) = update {
        val key = KEY_CATEGORY_COLOR + CategoryStyles.keyOf(category)
        if (argb == null) remove(key) else putInt(key, argb)
    }

    /** Whether tracks saved or imported into [category] start on the map. */
    fun setCategoryOnByDefault(category: String?, on: Boolean) = update {
        val key = KEY_CATEGORY_ON_BY_DEFAULT + CategoryStyles.keyOf(category)
        if (on) putBoolean(key, true) else remove(key)
    }

    /** Whether the tracks that were on the map before categories decided that have been taken off it. */
    fun hasHiddenExistingTracks(): Boolean = prefs.getBoolean(KEY_HID_EXISTING_TRACKS, false)

    fun markExistingTracksHidden() = prefs.edit { putBoolean(KEY_HID_EXISTING_TRACKS, true) }

    /** The category the last saved recording had, which the next one is offered. */
    private val _lastRecordingCategory = MutableStateFlow(prefs.getString(KEY_LAST_RECORDING_CATEGORY, null))
    val lastRecordingCategory: StateFlow<String?> = _lastRecordingCategory.asStateFlow()

    fun setLastRecordingCategory(category: String?) {
        prefs.edit { putString(KEY_LAST_RECORDING_CATEGORY, category) }
        _lastRecordingCategory.value = category
    }

    private inline fun update(crossinline edits: SharedPreferences.Editor.() -> Unit) {
        prefs.edit { edits() }
        _settings.value = read()
    }

    private fun read(): Settings = Settings(
        units = prefs.getString(KEY_UNITS, null)
            ?.let { name -> UnitSystem.entries.firstOrNull { it.name == name } }
            ?: Settings().units,
        theme = prefs.getString(KEY_THEME, null)
            ?.let { name -> AppTheme.entries.firstOrNull { it.name == name } }
            ?: AppTheme.SYSTEM,
        mapStyle = prefs.getString(KEY_MAP_STYLE, null)
            ?.let { name -> MapStyle.entries.firstOrNull { it.name == name } }
            ?: MapStyle.FLAT,
        routeColorsLight = readRouteColors(dark = false),
        routeColorsDark = readRouteColors(dark = true),
        turnToHeading = prefs.getBoolean(KEY_TURN_TO_HEADING, Settings().turnToHeading),
        autoPauseLevel = prefs.getInt(KEY_AUTO_PAUSE, 0).coerceIn(0, AutoPause.LEVELS),
        categoryStyles = readCategoryStyles(),
        offTrackMeters = OffTrackLimit.coerce(prefs.getInt(KEY_OFF_TRACK, OffTrackLimit.DEFAULT)),
    )

    private fun readCategoryStyles(): CategoryStyles {
        val colors = HashMap<String, Int>()
        val onByDefault = HashSet<String>()
        for ((key, value) in prefs.all) {
            when {
                key.startsWith(KEY_CATEGORY_COLOR) && value is Int -> colors[key.removePrefix(KEY_CATEGORY_COLOR)] = value
                key.startsWith(KEY_CATEGORY_ON_BY_DEFAULT) && value == true -> onByDefault += key.removePrefix(KEY_CATEGORY_ON_BY_DEFAULT)
            }
        }
        return CategoryStyles(colors, onByDefault)
    }

    private fun readRouteColors(dark: Boolean): List<Int> {
        val defaults = if (dark) RouteColors.DARK else RouteColors.LIGHT
        return RouteColor.entries.map { prefs.getInt(routeColorKey(dark, it), defaults[it.ordinal]) }
    }

    private companion object {
        const val FILE = "settings"

        const val KEY_UNITS = "units"
        const val KEY_TRACK_SORT = "track_sort"
        const val KEY_TRACK_SORT_DESCENDING = "track_sort_descending"
        const val KEY_LAST_RECORDING_CATEGORY = "last_recording_category"
        const val KEY_THEME = "theme"
        const val KEY_MAP_STYLE = "map_style"
        const val KEY_TURN_TO_HEADING = "turn_to_heading"
        const val KEY_AUTO_PAUSE = "auto_pause_level"
        const val KEY_OFF_TRACK = "off_track_meters"
        const val KEY_CATEGORY_COLOR = "category_color:"
        // Named for the first build's "always on map", whose stored switches it keeps.
        const val KEY_CATEGORY_ON_BY_DEFAULT = "category_always_on:"
        const val KEY_HID_EXISTING_TRACKS = "hid_existing_tracks"

        fun routeColorKey(dark: Boolean, slot: RouteColor) = "route_color_${if (dark) "dark" else "light"}_${slot.name}"
    }
}
