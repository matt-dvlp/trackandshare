package dev.samuelq.gpx.data.track

import dev.samuelq.gpx.core.model.GeoBounds
import dev.samuelq.gpx.data.db.TrackEntity
import dev.samuelq.gpx.data.db.TrackSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class CategoryStylesTest {
    private val palette = RouteColors.LIGHT

    private fun track(category: String?, visible: Boolean) = TrackEntity(
        trackName = null,
        lastOpenedAtEpochMillis = 0,
        visible = visible,
        summary = TrackSummary(null, 0.0, 0.0, GeoBounds(0.0, 0.0, 1.0, 1.0)),
        category = category,
    )

    @Test
    fun `keys ignore case and spaces, and blank is no category`() {
        assertEquals("walking", CategoryStyles.keyOf("  Walking "))
        assertEquals("", CategoryStyles.keyOf(null))
        assertEquals("", CategoryStyles.keyOf("   "))
    }

    @Test
    fun `presets default to their own palette hue and nothing else is a hue`() {
        val styles = CategoryStyles()
        assertEquals(palette[RouteColor.Green.ordinal], styles.colorOf("Walking", palette))
        assertEquals(palette[RouteColor.Blue.ordinal], styles.colorOf("CYCLING", palette))
        assertEquals(CategoryStyles.NEUTRAL, styles.colorOf("Kayaking", palette))
        assertEquals(CategoryStyles.NEUTRAL, styles.colorOf(null, palette))
    }

    @Test
    fun `the presets are told apart and none takes red, which stays free`() {
        val names = listOf("Walking", "Hiking", "Running", "Cycling", "Swimming")
        val colors = names.map { CategoryStyles().colorOf(it, palette) }
        assertEquals(names.size, colors.toSet().size)
        assertFalse(palette[RouteColor.Red.ordinal] in colors)
    }

    @Test
    fun `a chosen colour wins whatever the spelling`() {
        val styles = CategoryStyles(colors = mapOf("walking" to 0xFF112233.toInt()))
        assertEquals(0xFF112233.toInt(), styles.colorOf("WALKING", palette))
        assertTrue(styles.hasCustomColor("Walking"))
        assertFalse(styles.hasCustomColor("Hiking"))
    }

    @Test
    fun `a hidden track shows only in an always-on category`() {
        val styles = CategoryStyles(alwaysOn = setOf("walking"))
        assertTrue(styles.shown(track("Walking", visible = false)))
        assertTrue(styles.shown(track("walking", visible = false)))
        assertFalse(styles.shown(track("Hiking", visible = false)))
        assertFalse(styles.shown(track(null, visible = false)))
    }

    @Test
    fun `a switched-on track shows whatever its category does`() {
        assertTrue(CategoryStyles().shown(track("Hiking", visible = true)))
    }

    @Test
    fun `uncategorised can be always on too`() {
        val styles = CategoryStyles(alwaysOn = setOf(""))
        assertTrue(styles.shown(track(null, visible = false)))
    }

    @Test
    fun `the live colour is orange, apart from every default`() {
        for (live in listOf(LiveRouteColor.LIGHT, LiveRouteColor.DARK)) {
            for (palette in listOf(RouteColors.LIGHT, RouteColors.DARK)) {
                listOf("Walking", "Hiking", "Running", "Cycling", "Swimming", null).forEach {
                    assertNotEquals(live, CategoryStyles().colorOf(it, palette))
                }
            }
        }
    }
}
