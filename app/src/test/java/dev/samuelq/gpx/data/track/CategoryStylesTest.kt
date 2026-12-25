package dev.samuelq.gpx.data.track

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class CategoryStylesTest {
    private val palette = RouteColors.LIGHT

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
    fun `a category starts its tracks on the map whatever the spelling, and others do not`() {
        val styles = CategoryStyles(onByDefault = setOf("walking", ""))
        assertTrue(styles.startsOnMap("Walking"))
        assertTrue(styles.startsOnMap(" WALKING "))
        assertTrue(styles.startsOnMap(null))
        assertFalse(styles.startsOnMap("Hiking"))
        assertFalse(CategoryStyles().startsOnMap("Walking"))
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
