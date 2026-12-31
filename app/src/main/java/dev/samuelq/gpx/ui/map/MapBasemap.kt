package dev.samuelq.gpx.ui.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.samuelq.gpx.data.map.ClippedMapSource
import dev.samuelq.gpx.data.map.GeneratedRenderTheme
import dev.samuelq.gpx.data.map.OfflineMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.oscim.layers.Layer
import org.oscim.layers.tile.vector.OsmTileLayer
import org.oscim.layers.tile.vector.labeling.LabelLayer
import org.oscim.layers.vector.geometries.LineDrawable
import org.oscim.layers.vector.geometries.RectangleDrawable
import org.oscim.layers.vector.geometries.Style
import org.oscim.map.Map
import org.oscim.map.Viewport
import org.oscim.renderer.MapRenderer
import org.oscim.theme.IRenderTheme
import org.oscim.theme.ThemeLoader

/** The basemap as one thing to put up and take down. Tiles are null with no map shown. */
internal class Basemap(
    val land: OverlayLayer,
    val outline: OverlayLayer,
    val tiles: OsmTileLayer?,
    val labels: LabelLayer?,
    val mask: OverlayLayer?,
    val theme: IRenderTheme?,
) {
    val all: List<Layer> get() = listOfNotNull(land, outline, tiles, labels, mask)
}

/**
 * How a basemap is drawn: colours from the app theme, and [contourLabels] off in imperial,
 * since files store heights in metres and the theme can't convert.
 */
internal data class BasemapStyle(
    val background: Color,
    val land: Color,
    val label: Color,
    val contourLabels: Boolean,
    /** Atlas colours rather than the flat theme; [land] is then the natural ground. */
    val natural: Boolean = false,
)

/**
 * Puts [maps] under the routes. [onAttached] hears each stage, so a build cancelled halfway
 * can still be taken down with [detach].
 */
internal suspend fun Map.attachBasemap(
    maps: List<OfflineMap>,
    style: BasemapStyle,
    density: Density,
    onAttached: (Basemap) -> Unit,
) {
    // VTM fails the whole source if any file won't open, so MapStore lists only those whose header it reads.
    val theme = withContext(Dispatchers.IO) {
        if (maps.isEmpty()) {
            null
        } else {
            ThemeLoader.load(
                GeneratedRenderTheme(
                    MapRenderTheme.xml(
                        land = style.land,
                        label = style.label,
                        background = style.background,
                        textScale = density.fontScale,
                        contourLabels = style.contourLabels,
                        natural = style.natural,
                    ),
                ),
            )
        }
    }

    // Land under the tiles, since the theme background is transparent (see MapRenderTheme).
    val land = OverlayLayer(this)
    val outline = OverlayLayer(this)
    layers().add(land, LayerGroup.Land.ordinal)
    layers().add(outline, LayerGroup.Outline.ordinal)
    onAttached(Basemap(land, outline, null, null, null, null))

    val landStyle = Style.builder().fillColor(style.land.toArgb()).fillAlpha(1f)
        .strokeColor(TRANSPARENT).build()
    // Solid: a dashed edge read as a railway.
    val outlineStyle = with(density) {
        Style.builder()
            .strokeColor(style.label.copy(alpha = COVERAGE_OPACITY).toArgb())
            .strokeWidth(COVERAGE_WIDTH_DP.dp.toPx())
            .fixed(true)
            .build()
    }
    maps.forEach {
        land.add(boxDrawable(it, landStyle))
        outline.add(outlineDrawable(it, outlineStyle))
    }
    land.update()
    outline.update()

    if (theme == null) {
        MapRenderer.setBackgroundColor(style.background.toArgb())
        updateMap(true)
        return
    }

    val source = ClippedMapSource(maps)
    val tiles = OsmTileLayer(this, Viewport.MIN_ZOOM_LEVEL, Viewport.MAX_ZOOM_LEVEL)
    if (!tiles.setTileSource(source)) {
        source.close()
        theme.dispose()
        return
    }
    // Full zoom range: LabelLayer copies the viewport's limits at construction, throws if they're
    // narrower than its own, and places no labels outside them.
    val labels = viewport().withFullZoomRange { QuietLabelLayer(this, tiles) }
    // Covers what overhangs the clipped source, like half a road's width at the edge.
    val mask = OverlayLayer(this)
    layers().add(tiles, LayerGroup.Tiles.ordinal)
    layers().add(labels, LayerGroup.Labels.ordinal)
    layers().add(mask, LayerGroup.Mask.ordinal)
    onAttached(Basemap(land, outline, tiles, labels, mask, theme))
    outsideDrawables(maps, style.background).forEach { mask.add(it) }
    mask.update()
    // Also clears to map-background-outside.
    setTheme(theme)
}

internal fun Map.detach(basemap: Basemap) {
    basemap.all.forEach {
        layers().remove(it)
        it.onDetach()
    }
    basemap.theme?.dispose()
}

private fun boxDrawable(map: OfflineMap, style: Style): RectangleDrawable {
    val h = map.bounds
    return RectangleDrawable(h.minLatitude, h.minLongitude, h.maxLatitude, h.maxLongitude, style)
}

/** Everything outside the maps' boxes, as grid cells: VTM fills in a polygon's holes. */
private fun outsideDrawables(maps: List<OfflineMap>, background: Color): List<RectangleDrawable> {
    val style = Style.builder().fillColor(background.toArgb()).fillAlpha(1f).strokeColor(TRANSPARENT).build()
    // A few spans past the extent, not the whole world: world-sized rectangles sometimes didn't
    // draw, and the camera can't zoom out past the extent anyway.
    val extent = extentOf(emptyList(), null, maps) ?: return emptyList()
    val outer = extent.extendMargin(MASK_MARGIN_FACTOR)
    val latitudes = (
        maps.flatMap { listOf(it.bounds.minLatitude, it.bounds.maxLatitude) } +
            listOf(outer.minLatitude, outer.maxLatitude)
        ).distinct().sorted()
    val longitudes = (
        maps.flatMap { listOf(it.bounds.minLongitude, it.bounds.maxLongitude) } +
            listOf(outer.minLongitude, outer.maxLongitude)
        ).distinct().sorted()

    val out = ArrayList<RectangleDrawable>()
    for (i in 0 until latitudes.size - 1) {
        for (j in 0 until longitudes.size - 1) {
            val midLatitude = (latitudes[i] + latitudes[i + 1]) / 2
            val midLongitude = (longitudes[j] + longitudes[j + 1]) / 2
            val covered = maps.any {
                val h = it.bounds
                midLatitude in h.minLatitude..h.maxLatitude && midLongitude in h.minLongitude..h.maxLongitude
            }
            if (!covered) {
                out.add(
                    RectangleDrawable(latitudes[i], longitudes[j], latitudes[i + 1], longitudes[j + 1], style),
                )
            }
        }
    }
    return out
}

private fun outlineDrawable(map: OfflineMap, style: Style): LineDrawable {
    val h = map.bounds
    return LineDrawable(
        doubleArrayOf(
            h.minLongitude, h.minLatitude,
            h.maxLongitude, h.minLatitude,
            h.maxLongitude, h.maxLatitude,
            h.minLongitude, h.maxLatitude,
            h.minLongitude, h.minLatitude,
        ),
        style,
    )
}

private const val TRANSPARENT = 0

/** Three spans of the maps' extent past each side, as VTM's total-span factor. */
private const val MASK_MARGIN_FACTOR = 7f

private const val COVERAGE_WIDTH_DP = 1.2f

private const val COVERAGE_OPACITY = 0.55f
