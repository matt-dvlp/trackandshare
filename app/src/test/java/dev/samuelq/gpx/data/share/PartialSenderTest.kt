package dev.samuelq.gpx.data.share

import dev.samuelq.gpx.core.model.TrackPoint
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class PartialSenderTest {

    private var now = 1_000_000L
    private val bodies = mutableListOf<String>()
    private val urls = mutableListOf<String>()
    private val tokens = mutableListOf<String>()
    private var answer = SendResult.OK
    private var target: PartialTarget? = PartialTarget("https://x/partial", "tok")

    private val transport = PositionTransport { url, token, body ->
        urls += url
        tokens += token
        if (answer == SendResult.OK) bodies += body
        answer
    }

    private fun TestScope.partial(): PartialSender =
        PartialSender(transport, { target }, backgroundScope, clock = { now })

    private fun point(timeMillis: Long) = TrackPoint(
        latitude = 45.0,
        longitude = 9.0,
        elevation = 120.0,
        time = Instant.ofEpochMilli(timeMillis),
        accuracyMeters = 5.0,
    )

    @Test
    fun `sends the first point at once and then about one a minute`() = runTest(StandardTestDispatcher()) {
        val sender = partial()
        val start = 1_700_000_000_000L
        for (second in 0..130) sender.onPoint(point(start + second * 1000), "Cycling", ID)
        runCurrent()
        // At 0 s, 60 s and 120 s.
        assertEquals(3, bodies.size)
    }

    @Test
    fun `carries the recording id and activity`() = runTest(StandardTestDispatcher()) {
        val sender = partial()
        sender.onPoint(point(1_700_000_000_000L), "Cycling", ID)
        runCurrent()
        assertEquals(1, bodies.size)
        assertTrue(bodies[0].contains("\"track\":\"$ID\""))
        assertTrue(bodies[0].contains("\"activity\":\"Cycling\""))
        assertEquals("https://x/partial", urls[0])
        assertEquals("tok", tokens[0])
    }

    @Test
    fun `sends nothing while partial workouts go nowhere`() = runTest(StandardTestDispatcher()) {
        val sender = partial()
        target = null
        sender.onPoint(point(1_700_000_000_000L), "Cycling", ID)
        runCurrent()
        assertTrue(bodies.isEmpty())
    }

    @Test
    fun `sends nothing without a recording id`() = runTest(StandardTestDispatcher()) {
        val sender = partial()
        sender.onPoint(point(1_700_000_000_000L), "Cycling", null)
        runCurrent()
        assertTrue(bodies.isEmpty())
    }

    @Test
    fun `a point the server could not take is tried again after the pause`() = runTest(StandardTestDispatcher()) {
        val sender = partial()
        answer = SendResult.RETRY
        sender.onPoint(point(1_700_000_000_000L), "Cycling", ID)
        runCurrent()
        assertTrue(bodies.isEmpty())
        answer = SendResult.OK
        // Inside the pause nothing is tried; after it, the retry sends what was kept.
        now += 5_000
        sender.retry()
        runCurrent()
        assertTrue(bodies.isEmpty())
        now += 20_000
        sender.retry()
        runCurrent()
        assertEquals(1, bodies.size)
    }

    @Test
    fun `a new recording starts again at once`() = runTest(StandardTestDispatcher()) {
        val sender = partial()
        sender.onPoint(point(1_700_000_000_000L), "Cycling", ID)
        runCurrent()
        sender.clear()
        // Seconds later by the clock: a throttle left over from before would drop it.
        sender.onPoint(point(1_700_000_005_000L), "Walking", "22222222-2222-4222-8222-222222222222")
        runCurrent()
        assertEquals(2, bodies.size)
    }

    @Test
    fun `a clock set back does not silence the recording`() = runTest(StandardTestDispatcher()) {
        val sender = partial()
        sender.onPoint(point(1_700_000_000_000L), "Cycling", ID)
        sender.onPoint(point(1_699_999_000_000L), "Cycling", ID)
        runCurrent()
        assertEquals(2, bodies.size)
    }

    @Test
    fun `the status follows the sends`() = runTest(StandardTestDispatcher()) {
        val sender = partial()
        assertEquals(PartialStatus(), sender.status.value)
        sender.onPoint(point(1_700_000_000_000L), "Cycling", ID)
        runCurrent()
        assertEquals(PartialStatus(lastSentMillis = now), sender.status.value)

        // A failure keeps when it last worked.
        val sentAt = now
        answer = SendResult.RETRY
        now += 70_000
        sender.onPoint(point(1_700_000_070_000L), "Cycling", ID)
        runCurrent()
        assertEquals(PartialStatus(lastSentMillis = sentAt, failed = true), sender.status.value)

        answer = SendResult.OK
        now += 30_000
        sender.retry()
        runCurrent()
        assertEquals(PartialStatus(lastSentMillis = now), sender.status.value)

        sender.clear()
        assertEquals(PartialStatus(), sender.status.value)
    }

    private companion object {
        const val ID = "11111111-1111-4111-8111-111111111111"
    }
}
