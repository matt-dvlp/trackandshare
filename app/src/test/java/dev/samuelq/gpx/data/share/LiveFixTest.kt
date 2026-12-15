package dev.samuelq.gpx.data.share

import kotlin.test.Test
import kotlin.test.assertEquals

class LiveFixTest {

    private val full = LiveFix(
        latitude = 45.464211,
        longitude = 9.191383,
        timeMillis = 1_765_800_180_123L,
        accuracyMeters = 4.5,
        altitudeMeters = 120.5,
        speedMps = 2.5,
        bearingDegrees = 90.0,
        batteryPercent = 77,
        activity = "Hiking",
    )

    @Test
    fun `writes every field in the agreed format`() {
        assertEquals(
            """{"kind":"live","lat":45.464211,"lon":9.191383,"time":1765800180123,""" +
                """"accuracy":4.5,"altitude":120.5,"speed":2.5,"bearing":90,"battery":77,"activity":"Hiking"}""",
            full.toJson(),
        )
    }

    @Test
    fun `adds the track id last, only when there is one`() {
        val id = "3f2b8c1e-5d4a-4e6f-9a7b-0c1d2e3f4a5b"
        assertEquals(true, full.copy(track = id).toJson().endsWith(""","activity":"Hiking","track":"$id"}"""))
        assertEquals(false, full.toJson().contains("track"))
        assertEquals(false, full.copy(track = " ").toJson().contains("track"))
    }

    @Test
    fun `leaves out what is unknown`() {
        val json = LiveFix(latitude = 1.0, longitude = -2.0, timeMillis = 5L).toJson()
        assertEquals("""{"kind":"live","lat":1,"lon":-2,"time":5}""", json)
    }

    @Test
    fun `leaves out numbers that are not finite`() {
        val json = full.copy(speedMps = Double.NaN, altitudeMeters = Double.POSITIVE_INFINITY).toJson()
        assertEquals(false, json.contains("speed"))
        assertEquals(false, json.contains("altitude"))
        assertEquals(true, json.contains("\"accuracy\":4.5"))
    }

    @Test
    fun `never uses an exponent`() {
        val json = full.copy(accuracyMeters = 0.00001, speedMps = 1.0e7).toJson()
        assertEquals(true, json.contains("\"accuracy\":0.00001"))
        assertEquals(true, json.contains("\"speed\":10000000"))
    }

    @Test
    fun `escapes the activity name`() {
        val json = full.copy(activity = "Quote\" back\\slash\nline").toJson()
        assertEquals(true, json.endsWith("\"activity\":\"Quote\\\" back\\\\slash line\"}"))
    }

    @Test
    fun `a blank activity is left out`() {
        assertEquals(false, full.copy(activity = "  ").toJson().contains("activity"))
    }
}
