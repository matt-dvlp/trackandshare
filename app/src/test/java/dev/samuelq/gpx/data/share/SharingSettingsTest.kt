package dev.samuelq.gpx.data.share

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SharingSettingsTest {

    private val upload = SharingSettings(uploadEnabled = true, uploadUrl = "https://x/workout")

    @Test
    fun `partial workouts need the upload`() {
        assertFalse(SharingSettings(partialWorkout = true).partialViaSharing)
        val own = SharingSettings(partialWorkout = true, partialOwnUrl = true, partialUrl = "https://x/p")
        assertFalse(own.partialSeparate)
    }

    @Test
    fun `without a separate address the live pings carry the id`() {
        val settings = upload.copy(partialWorkout = true)
        assertTrue(settings.partialViaSharing)
        assertFalse(settings.partialSeparate)
    }

    @Test
    fun `with a separate address the live pings never carry the id`() {
        val settings = upload.copy(partialWorkout = true, partialOwnUrl = true, partialUrl = "https://x/partial")
        assertFalse(settings.partialViaSharing)
        assertTrue(settings.partialSeparate)
    }

    @Test
    fun `a separate address not filled in sends the id nowhere`() {
        for (url in listOf("", "http://x/partial", "ftp://x")) {
            val settings = upload.copy(partialWorkout = true, partialOwnUrl = true, partialUrl = url)
            assertFalse(settings.partialViaSharing, url)
            assertFalse(settings.partialSeparate, url)
        }
    }

    @Test
    fun `off sends nothing`() {
        val settings = upload.copy(partialOwnUrl = true, partialUrl = "https://x/partial")
        assertFalse(settings.partialViaSharing)
        assertFalse(settings.partialSeparate)
    }

    @Test
    fun `an interval is one of the choices, the nearest for anything else`() {
        for (minutes in SharingSettings.INTERVAL_CHOICES) assertEquals(minutes, SharingSettings.intervalChoice(minutes))
        assertEquals(5, SharingSettings.intervalChoice(4))
        assertEquals(15, SharingSettings.intervalChoice(12))
        // A tie goes to the shorter choice.
        assertEquals(30, SharingSettings.intervalChoice(45))
        assertEquals(60, SharingSettings.intervalChoice(500))
        assertEquals(1, SharingSettings.intervalChoice(0))
    }
}
