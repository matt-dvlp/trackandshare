package dev.samuelq.gpx.data.record

import kotlin.test.Test
import kotlin.test.assertEquals

class GpsRateTest {
    private val minute = 60_000L

    @Test
    fun `every second unless auto-paused for a while`() {
        assertEquals(1_000L, GpsRate.intervalMillis(null))
        assertEquals(1_000L, GpsRate.intervalMillis(0))
        assertEquals(1_000L, GpsRate.intervalMillis(5 * minute - 1))
    }

    @Test
    fun `15 seconds from 5 minutes, 60 seconds from 20`() {
        assertEquals(15_000L, GpsRate.intervalMillis(5 * minute))
        assertEquals(15_000L, GpsRate.intervalMillis(20 * minute - 1))
        assertEquals(60_000L, GpsRate.intervalMillis(20 * minute))
        assertEquals(60_000L, GpsRate.intervalMillis(3 * 60 * minute))
    }
}
