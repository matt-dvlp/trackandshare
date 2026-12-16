package dev.samuelq.gpx.ui.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import java.util.Locale

/**
 * Basemap render theme, built at runtime so it can take the user's theme colours. Written in
 * the mapsforge dialect against raw OSM tags; with no expression language, zoom-varying widths
 * are nested per-band rules. Zooms are on 256 px tiles. The background is transparent so the
 * land overlay underneath shows only where the file has data.
 */
object MapRenderTheme {

    /**
     * @param textScale the user's font scale, which VTM's fixed label sizes don't follow.
     * @param contourLabels whether to print heights, which files store in metres.
     * @param natural atlas colours, each kind of ground with its own: dark forest, light grass,
     * rock, orange main roads. Off, the flat theme: one pale green and roads from [land].
     */
    fun xml(
        land: Color,
        label: Color,
        background: Color,
        textScale: Float = 1f,
        contourLabels: Boolean = true,
        natural: Boolean = false,
    ): String {
        // Derived colours move away from the background, not toward black, or roads vanish in dark mode.
        val dark = background.luminance() < DARK_THRESHOLD

        return buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?>""")
            append("""<rendertheme xmlns="http://mapsforge.org/renderTheme" version="6" """)
            // Outside is what VTM clears the screen to.
            append("""map-background="#00000000" map-background-outside="${background.css()}">""")

            // Rules paint in document order, so this is the stacking order.
            sea(land, dark, natural)
            if (natural) naturalGround(dark) else vegetation(dark)
            contours(dark, natural)
            water(dark, natural)
            buildings(land, dark)
            roads(land, dark, natural)
            labels(label, background, textScale, contourLabels, dark)

            append("</rendertheme>")
        }
    }

    // --- Ground ----------------------------------------------------------------------

    /**
     * The sea isn't a feature: coastal tiles get `sea`/`nosea` polygons and all-water tiles
     * `issea`. Undrawn, the ocean reads as land.
     */
    private fun StringBuilder.sea(land: Color, dark: Boolean, natural: Boolean) {
        area("natural", "issea|sea", waterBlue(dark, natural))
        area("natural", "nosea", land.css())
    }

    /** One green for every vegetated or protected kind; the app has no reason to tell them apart. */
    private fun StringBuilder.vegetation(dark: Boolean) {
        val green = greenVegetation(dark)
        area("natural", "wood|scrub|heath|fell|grassland|scree", green)
        area(
            "landuse",
            "forest|farmland|farmyard|meadow|grass|orchard|recreation_ground|cemetery|greenfield",
            green,
        )
        area("leisure", "park|garden|golf_course|nature_reserve|pitch|playground|dog_park", green)
        area("boundary", "protected_area|national_park", green)
        area("tourism", "camp_site", green)
    }

    /**
     * The natural style's ground, one colour per kind, under everything else. Painted widest
     * first so the specific wins where kinds overlap: a park's tint never covers a forest or rock
     * inside it. Rock and ice go last because they sit within the others.
     */
    private fun StringBuilder.naturalGround(dark: Boolean) {
        val p = NaturalPalette
        area("boundary", "protected_area|national_park", p.reserve(dark))
        area("leisure", "nature_reserve", p.reserve(dark))
        area("landuse", "farmland|farmyard|greenfield", p.farmland(dark))
        area("landuse", "meadow|grass|orchard|recreation_ground|cemetery", p.grass(dark))
        area("natural", "grassland", p.grass(dark))
        area("natural", "scrub|heath|fell", p.scrub(dark))
        area("leisure", "park|garden|golf_course|pitch|playground|dog_park", p.park(dark))
        area("tourism", "camp_site", p.park(dark))
        area("landuse", "forest", p.forest(dark))
        area("natural", "wood", p.forest(dark))
        area("natural", "beach|sand", p.sand(dark))
        area("natural", "scree|bare_rock|shingle", p.rock(dark))
        area("natural", "glacier", p.ice(dark))
    }

    /**
     * pyhgtmap's tags, which OpenAndroMaps files carry; mapsforge.org files have no contours.
     * Faint and under the water, so they read as ground rather than as ways.
     */
    private fun StringBuilder.contours(dark: Boolean, natural: Boolean) {
        // Over several greens they need more weight than over one pale one.
        val alpha = when {
            natural -> if (dark) 0xB0 else 0x99
            else -> if (dark) 0x99 else 0x66
        }
        val stroke = contourBrown(dark, alpha)
        zoomedLine(
            selector = """<rule e="way" k="contour_ext" v="elevation_major">""",
            stroke = stroke,
            stops = listOf(12 to 0.4f, 15 to 0.9f, 18 to 1.4f),
        )
        zoomedLine(
            selector = """<rule e="way" k="contour_ext" v="elevation_medium|elevation_minor">""",
            stroke = stroke,
            stops = listOf(14 to 0.3f, 15 to 0.5f, 18 to 0.8f),
        )
    }

    /** Areas and lines separately: a river given to an area renderer fills its course into a blob. */
    private fun StringBuilder.water(dark: Boolean, natural: Boolean) {
        val blue = waterBlue(dark, natural)
        append("""<rule e="way" k="natural" v="water" closed="yes"><area fill="$blue"/></rule>""")
        append("""<rule e="way" k="landuse" v="reservoir|basin" closed="yes"><area fill="$blue"/></rule>""")
        zoomedLine(
            selector = """<rule e="way" k="waterway" v="river|canal" closed="no">""",
            stroke = blue,
            stops = listOf(11 to 0.6f, 14 to 1.6f, 17 to 5f),
        )
        zoomedLine(
            selector = """<rule e="way" k="waterway" v="stream|drain" closed="no">""",
            stroke = blue,
            stops = listOf(14 to 0.5f, 17 to 2f),
        )
    }

    /** Kept visible as landmarks on country roads. From z15, where the files start carrying them. */
    private fun StringBuilder.buildings(land: Color, dark: Boolean) {
        append("""<rule e="way" k="building" v="*" closed="yes" zoom-min="15">""")
        append("""<area fill="${land.shifted(0.16f, dark).css()}"/></rule>""")
    }

    /** Quietest first, so a motorway is never buried under a service road. No aeroway or ferry. */
    private fun StringBuilder.roads(land: Color, dark: Boolean, natural: Boolean) {
        zoomedLine(
            selector = """<rule e="way" k="highway" v="residential|unclassified|living_street|service|pedestrian">""",
            stroke = if (natural) NaturalPalette.minorRoad(dark) else land.shifted(0.30f, dark).css(),
            stops = MINOR_ROAD_STOPS,
        )
        if (natural) {
            // Quiet tan for the middle roads and a thinner, muted orange only for the biggest, so
            // the colour marks the main routes instead of flooding the map.
            zoomedLine(
                selector = """<rule e="way" k="highway" v="$MIDDLE_ROADS">""",
                stroke = NaturalPalette.middleRoad(dark),
                stops = listOf(9 to 0.4f, 13 to 1.3f, 18 to 6f),
            )
            zoomedLine(
                selector = """<rule e="way" k="highway" v="$BIG_ROADS">""",
                stroke = NaturalPalette.majorRoad(dark),
                stops = listOf(9 to 0.4f, 13 to 1.5f, 18 to 7f),
            )
        } else {
            zoomedLine(
                selector = """<rule e="way" k="highway" v="$MAJOR_ROADS">""",
                stroke = land.shifted(0.45f, dark).css(),
                stops = listOf(9 to 0.5f, 13 to 2f, 18 to 10f),
            )
        }

        // Tighter dash than a path's so the two don't read alike. No subway: it's underground.
        zoomedLine(
            selector = """<rule e="way" k="railway" v="rail|light_rail|narrow_gauge">""",
            stroke = land.shifted(0.55f, dark).css(),
            stops = listOf(12 to 0.5f, 15 to 1f, 18 to 3f),
            dashes = "4,4",
        )

        // Dashed and narrower than any road so a footpath never outranks its street. Also quiet
        // because mapsforge drops `footway=sidewalk`, so town sidewalks draw here too.
        zoomedLine(
            selector = """<rule e="way" k="highway" v="path|footway|cycleway|bridleway|track|steps">""",
            stroke = if (natural) NaturalPalette.path(dark) else pathBrown(dark),
            stops = PATH_STOPS,
            dashes = "8,5",
        )
    }

    internal val MINOR_ROAD_STOPS = listOf(13 to 0.5f, 15 to 1.5f, 18 to 6f)

    /** Half a minor road's width close in, where a town's sidewalks otherwise crowd it out. */
    internal val PATH_STOPS = listOf(13 to 0.4f, 15 to 1f, 18 to 3f)

    // --- Names -----------------------------------------------------------------------

    /** Collisions are settled by `priority`, higher winning, not by document order. */
    private fun StringBuilder.labels(
        label: Color,
        background: Color,
        scale: Float,
        contourLabels: Boolean,
        dark: Boolean,
    ) {
        // Lowest priority: a height is the first thing to give way.
        if (contourLabels) {
            append("""<rule e="way" k="contour_ext" v="elevation_major" zoom-min="14">""")
            append(
                """<pathText k="ele" font-size="${fontSize(10, scale)}" priority="0" """ +
                    """fill="${contourBrown(dark, 0xFF)}" stroke="${background.css()}" stroke-width="2.0"/></rule>""",
            )
        }

        caption("natural", "water", label, background, minZoom = 10, size = fontSize(12, scale), priority = 10)
        caption(
            "place",
            "city|town|village|hamlet|locality",
            label,
            background,
            minZoom = 6,
            size = fontSize(14, scale),
            priority = 20,
        )

        // Trail names win every collision: "which trail is this" is the app's core question.
        append("""<rule e="way" k="highway" v="*" zoom-min="14">""")
        append(
            """<pathText k="name" font-size="${fontSize(11, scale)}" priority="30" fill="${label.css()}" """ +
                """stroke="${background.css()}" stroke-width="2.0"/></rule>""",
        )
    }

    private fun StringBuilder.caption(
        key: String,
        values: String,
        label: Color,
        halo: Color,
        minZoom: Int,
        size: String,
        priority: Int,
    ) {
        append("""<rule e="any" k="$key" v="$values" zoom-min="$minZoom">""")
        append(
            """<caption k="name" font-size="$size" priority="$priority" fill="${label.css()}" """ +
                """stroke="${halo.css()}" stroke-width="2.0" display="ifspace"/></rule>""",
        )
    }

    private fun fontSize(base: Int, scale: Float) = String.format(Locale.ROOT, "%.1f", base * scale)

    // --- Rule construction -------------------------------------------------------------

    private fun StringBuilder.area(key: String, values: String, fill: String) {
        append("""<rule e="way" k="$key" v="$values" closed="yes"><area fill="$fill"/></rule>""")
    }

    /**
     * A line whose width follows [stops], filled in to one nested rule per zoom level: stepping
     * only at the stops made roads hold a width then jump. `e="any" k="*" v="*"` is the
     * pass-through child selector.
     */
    private fun StringBuilder.zoomedLine(
        selector: String,
        stroke: String,
        stops: List<Pair<Int, Float>>,
        dashes: String? = null,
    ) {
        val widths = perZoom(stops)
        append(selector)
        widths.forEachIndexed { index, (zoom, width) ->
            val next = widths.getOrNull(index + 1)?.first
            val range = if (next == null) """zoom-min="$zoom"""" else """zoom-min="$zoom" zoom-max="${next - 1}""""
            append("""<rule e="any" k="*" v="*" $range>""")
            append("""<line stroke="$stroke" stroke-width="${unscaled(zoom, width)}" """)
            append("""stroke-linecap="round" stroke-linejoin="round"""")
            if (dashes != null) append(""" stroke-dasharray="$dashes"""")
            append("/></rule>")
        }
        append("</rule>")
    }

    /**
     * [width] with VTM's own growth divided out: its tile loader widens lines 1.4x per zoom
     * above 12, which on per-zoom widths drew high-zoom streets several times too wide.
     */
    internal fun unscaled(zoom: Int, width: Float): Float = Math.round(
        width / Math.pow(VTM_STROKE_INCREASE, (zoom - VTM_STROKE_MIN_ZOOM).coerceAtLeast(0).toDouble()).toFloat() *
            1000,
    ) /
        1000f

    internal fun perZoom(stops: List<Pair<Int, Float>>): List<Pair<Int, Float>> =
        stops.zipWithNext().flatMap { (from, to) ->
            (from.first until to.first).map { zoom ->
                val t = (zoom - from.first).toFloat() / (to.first - from.first)
                zoom to Math.round((from.second + (to.second - from.second) * t) * 100) / 100f
            }
        } + stops.last()

    // --- Fixed colours ------------------------------------------------------------------
    // Water and vegetation ignore Material You: atlas convention outranks colour harmony.

    internal fun waterBlue(dark: Boolean, natural: Boolean = false) =
        if (natural) NaturalPalette.water(dark) else if (dark) "#16323f" else "#a6cbe3"

    internal fun greenVegetation(dark: Boolean) = if (dark) "#1e3220" else "#d5e9cf"

    /**
     * Trail brown. The dark variant is much darker: roads step toward white in dark mode, and
     * a mid-tone brown outshone them all.
     */
    private fun pathBrown(dark: Boolean) = if (dark) "#6b4f3e" else "#a8785f"

    /** Atlas brown, `#aarrggbb`. Lighter in dark mode, where roads step toward white. */
    private fun contourBrown(dark: Boolean, alpha: Int) =
        String.format(Locale.ROOT, "#%02x%s", alpha, if (dark) "b08a68" else "8b5a2b")

    /** Below this background luminance, derived colours move toward white. */
    private const val DARK_THRESHOLD = 0.35f

    /** Whether a map drawn on [background] takes the dark palette. */
    fun isDark(background: Color): Boolean = background.luminance() < DARK_THRESHOLD

    /** The ground under the natural style: the land overlay and what the sea file leaves dry. */
    fun naturalLand(dark: Boolean): Color = Color(if (dark) 0xFF2B2D28 else 0xFFECE8DD)

    /** VectorTileLoader's STROKE_INCREASE and STROKE_MIN_ZOOM; see [unscaled]. */
    private const val VTM_STROKE_INCREASE = 1.4
    private const val VTM_STROKE_MIN_ZOOM = 12
}

/**
 * Fixed atlas colours for the natural style. The dark set is muted so roads, trails and labels,
 * which step toward white there, still read; the light set follows the usual hiking-map greens.
 */
internal object NaturalPalette {
    fun water(dark: Boolean) = if (dark) "#1f4d66" else "#9fd0e6"
    fun forest(dark: Boolean) = if (dark) "#33602f" else "#a8d198"
    fun scrub(dark: Boolean) = if (dark) "#5a6a3c" else "#c6d6a2"
    fun grass(dark: Boolean) = if (dark) "#4f7a3a" else "#cdebb0"
    fun park(dark: Boolean) = if (dark) "#3f7a3a" else "#b9e3b0"
    fun farmland(dark: Boolean) = if (dark) "#5f6044" else "#eeedcf"
    fun reserve(dark: Boolean) = if (dark) "#3a4534" else "#e0ecd3"
    fun rock(dark: Boolean) = if (dark) "#615c54" else "#e2d8cb"
    fun sand(dark: Boolean) = if (dark) "#5c5440" else "#f3e6bd"
    fun ice(dark: Boolean) = if (dark) "#58727e" else "#e3f1f7"
    fun minorRoad(dark: Boolean) = if (dark) "#9a9c95" else "#8f8d86"
    fun middleRoad(dark: Boolean) = if (dark) "#8c8a7c" else "#b9ad92"
    fun majorRoad(dark: Boolean) = if (dark) "#b8895a" else "#d4a373"
    fun path(dark: Boolean) = if (dark) "#d09a74" else "#9a5532"
}

/** `#rrggbb`, with `Locale.ROOT` since it's a document token. */
private fun Color.css(): String = String.format(java.util.Locale.ROOT, "#%06X", 0xFFFFFF and toArgb())

/** A step away from the background: lighter on a dark theme, darker on a light one. */
private fun Color.shifted(amount: Float, dark: Boolean): Color = if (dark) lighten(amount) else darken(amount)

private fun Color.darken(amount: Float): Color = Color(
    red = (red * (1f - amount)).coerceIn(0f, 1f),
    green = (green * (1f - amount)).coerceIn(0f, 1f),
    blue = (blue * (1f - amount)).coerceIn(0f, 1f),
    alpha = alpha,
)

private fun Color.lighten(amount: Float): Color = Color(
    red = (red + (1f - red) * amount).coerceIn(0f, 1f),
    green = (green + (1f - green) * amount).coerceIn(0f, 1f),
    blue = (blue + (1f - blue) * amount).coerceIn(0f, 1f),
    alpha = alpha,
)

/** The biggest roads, which the natural style picks out in colour. */
private const val BIG_ROADS = "motorway|trunk|primary|motorway_link|trunk_link|primary_link"

/** The rest of [MAJOR_ROADS]. */
private const val MIDDLE_ROADS = "secondary|tertiary|secondary_link|tertiary_link"

private const val MAJOR_ROADS =
    "motorway|trunk|primary|secondary|tertiary|motorway_link|trunk_link|primary_link|secondary_link|tertiary_link"
