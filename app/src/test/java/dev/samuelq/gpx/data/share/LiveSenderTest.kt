package dev.samuelq.gpx.data.share

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class LiveSenderTest {

    private var now = 1_000_000L
    private val minute = 60_000L
    private val sent = mutableListOf<Long>()
    private val results = mutableListOf<Pair<Boolean, Long>>()
    private val answers = ArrayDeque<SendResult>()
    private var seenToken = ""
    private var seenUrl = ""

    private val transport = PositionTransport { url, token, body ->
        seenUrl = url
        seenToken = token
        val answer = answers.removeFirstOrNull() ?: SendResult.OK
        if (answer == SendResult.OK) {
            sent += Regex("\"time\":(\\d+)").find(body)!!.groupValues[1].toLong()
        }
        answer
    }

    private fun sender(capacity: Int = 10) =
        LiveSender(transport, clock = { now }, capacity = capacity) { ok, at -> results += ok to at }

    private fun fix(time: Long) = LiveFix(latitude = 45.0, longitude = 9.0, timeMillis = time)

    @Test
    fun `sends the newest first, then backfills`() = runTest {
        val sender = sender()
        sender.offer(fix(1))
        sender.offer(fix(2))
        sender.offer(fix(3))
        sender.flush("https://x/y", "tok", minute)
        assertEquals(listOf(3L, 2L, 1L), sent)
        assertEquals(0, sender.pending)
        assertEquals(3, results.size)
        assertTrue(results.all { it.first })
    }

    @Test
    fun `passes the address and token through`() = runTest {
        val sender = sender()
        sender.offer(fix(1))
        sender.flush("https://x/y", "tok", minute)
        assertEquals("https://x/y", seenUrl)
        assertEquals("tok", seenToken)
    }

    @Test
    fun `a failure keeps the point and reports it`() = runTest {
        val sender = sender()
        answers += SendResult.RETRY
        sender.offer(fix(1))
        sender.flush("u", "t", minute)
        assertEquals(1, sender.pending)
        assertEquals(listOf(false to now), results)
    }

    @Test
    fun `clear forgets the points and the pause`() = runTest {
        val sender = sender()
        answers += SendResult.RETRY
        sender.offer(fix(1))
        sender.flush("u", "t", minute)
        assertEquals(1, sender.pending)
        sender.clear()
        assertEquals(0, sender.pending)
        // The pause went with it: a new point is tried at once.
        sender.offer(fix(2))
        sender.flush("u", "t", minute)
        assertEquals(listOf(2L), sent)
    }

    @Test
    fun `waits out the pause, then tries again and catches up`() = runTest {
        val sender = sender()
        answers += SendResult.RETRY
        sender.offer(fix(1))
        sender.flush("u", "t", minute)
        // Still inside the first 15 s pause: nothing is tried.
        now += 10_000
        sender.offer(fix(2))
        sender.flush("u", "t", minute)
        assertTrue(sent.isEmpty())
        assertEquals(1, results.size)
        now += 6_000
        sender.flush("u", "t", minute)
        assertEquals(listOf(2L, 1L), sent)
        assertEquals(0, sender.pending)
        assertTrue(results.last().first)
    }

    @Test
    fun `the pause doubles but never passes the interval`() = runTest {
        val sender = sender()
        repeat(8) { answers += SendResult.RETRY }
        sender.offer(fix(1))
        var attempts = 0
        repeat(8) {
            val before = results.size
            sender.flush("u", "t", minute)
            if (results.size > before) attempts++
            // Move to just before the longest possible pause ends: the interval.
            now += minute
        }
        // A pause is never longer than the interval, so every step of a minute allowed one attempt.
        assertEquals(8, attempts)
        assertFalse(results.any { it.first })
    }

    @Test
    fun `a refused point is dropped, not retried forever`() = runTest {
        val sender = sender()
        answers += SendResult.REJECTED
        sender.offer(fix(1))
        sender.flush("u", "t", minute)
        assertEquals(0, sender.pending)
        assertEquals(listOf(false to now), results)
    }

    @Test
    fun `a success clears the pause`() = runTest {
        val sender = sender()
        answers += SendResult.RETRY
        sender.offer(fix(1))
        sender.flush("u", "t", minute)
        now += minute
        sender.offer(fix(2))
        sender.flush("u", "t", minute)
        assertEquals(listOf(2L, 1L), sent)
        // Nothing waits any more, so a new point goes at once.
        sender.offer(fix(3))
        sender.flush("u", "t", minute)
        assertEquals(3L, sent.last())
    }

    @Test
    fun `keeps only the newest points when full`() = runTest {
        val sender = sender(capacity = 3)
        (1L..5L).forEach { sender.offer(fix(it)) }
        assertEquals(3, sender.pending)
        sender.flush("u", "t", minute)
        assertEquals(listOf(5L, 4L, 3L), sent)
    }

    @Test
    fun `an empty queue sends nothing and reports nothing`() = runTest {
        sender().flush("u", "t", minute)
        assertTrue(sent.isEmpty())
        assertTrue(results.isEmpty())
    }
}
