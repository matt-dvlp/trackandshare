package dev.samuelq.gpx.data.share

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharingSessionTest {

    private var now = 1_000_000L
    private val session = SharingSession({ now })

    private val minute = 60_000L

    @Test
    fun `starts off`() {
        assertFalse(session.active)
        assertEquals(SharingPhase.Off, session.phase())
    }

    @Test
    fun `timed sharing runs its length then ends`() {
        session.startTimed(10 * minute)
        assertEquals(10 * minute, session.remainingMillis())
        now += 9 * minute
        assertTrue(session.tick(recordingActive = false))
        now += minute
        assertFalse(session.tick(recordingActive = false))
        assertEquals(SharingPhase.Off, session.phase())
    }

    @Test
    fun `add time extends the end`() {
        session.startTimed(10 * minute)
        now += 5 * minute
        session.addTime(30 * minute)
        assertEquals(35 * minute, session.remainingMillis())
    }

    @Test
    fun `add time does nothing when indefinite or off`() {
        session.addTime(minute)
        assertFalse(session.active)
        session.startIndefinite()
        session.addTime(minute)
        assertNull(session.snapshot.untilMillis)
        assertEquals(SharingPhase.Indefinite, session.phase())
    }

    @Test
    fun `indefinite never expires`() {
        session.startIndefinite()
        now += 1000 * 60 * minute
        assertTrue(session.tick(recordingActive = false))
        assertNull(session.remainingMillis())
    }

    @Test
    fun `with workout shares while it runs then for the tail`() {
        session.startWithWorkout(10 * minute, recordingActive = true)
        now += 60 * minute
        assertTrue(session.tick(recordingActive = true))
        assertEquals(SharingPhase.WithWorkout(null), session.phase())

        session.onRecordingEnded()
        assertEquals(10 * minute, session.remainingMillis())
        now += 10 * minute
        assertFalse(session.tick(recordingActive = false))
    }

    @Test
    fun `with workout and no tail ends with the workout`() {
        session.startWithWorkout(0, recordingActive = true)
        session.onRecordingEnded()
        assertFalse(session.active)
    }

    @Test
    fun `stop sharing during the tail ends at once`() {
        session.startWithWorkout(10 * minute, recordingActive = true)
        session.onRecordingEnded()
        now += 2 * minute
        session.stop()
        assertFalse(session.active)
        assertEquals(SharingSnapshot(), session.snapshot)
    }

    @Test
    fun `stop sharing during the workout ends at once`() {
        session.startWithWorkout(10 * minute, recordingActive = true)
        session.stop()
        assertFalse(session.tick(recordingActive = true))
    }

    @Test
    fun `a timer that outlasts the workout is not cut short by the tail`() {
        session.startTimed(120 * minute)
        session.startWithWorkout(10 * minute, recordingActive = true)
        now += 30 * minute
        session.onRecordingEnded()
        assertEquals(90 * minute, session.remainingMillis())
    }

    @Test
    fun `a tail that outlasts a timer wins`() {
        session.startTimed(10 * minute)
        session.startWithWorkout(30 * minute, recordingActive = true)
        now += 20 * minute
        // The timer ran out mid-workout, but the workout holds it open.
        assertTrue(session.tick(recordingActive = true))
        session.onRecordingEnded()
        assertEquals(30 * minute, session.remainingMillis())
    }

    @Test
    fun `adding time during a workout is a floor under the tail`() {
        session.startWithWorkout(10 * minute, recordingActive = true)
        session.addTime(60 * minute)
        now += 5 * minute
        session.onRecordingEnded()
        assertEquals(55 * minute, session.remainingMillis())
    }

    @Test
    fun `a recording starting while timed sharing runs changes nothing`() {
        session.startTimed(30 * minute)
        session.onRecordingStarted()
        session.onRecordingEnded()
        assertEquals(30 * minute, session.remainingMillis())
    }

    @Test
    fun `auto share on top of indefinite keeps it indefinite`() {
        session.startIndefinite()
        session.startWithWorkout(10 * minute, recordingActive = true)
        session.onRecordingEnded()
        assertEquals(SharingPhase.Indefinite, session.phase())
    }

    @Test
    fun `picking a duration while indefinite makes it timed`() {
        session.startIndefinite()
        session.startTimed(10 * minute)
        assertEquals(SharingPhase.Until(now + 10 * minute), session.phase())
    }

    @Test
    fun `a missed end is caught by the tick`() {
        session.startWithWorkout(10 * minute, recordingActive = true)
        assertTrue(session.tick(recordingActive = true))
        // The recording is gone and nobody said so.
        assertTrue(session.tick(recordingActive = false))
        assertEquals(10 * minute, session.remainingMillis())
    }

    @Test
    fun `a recording that never starts is not shared for ever`() {
        session.startWithWorkout(10 * minute, recordingActive = false)
        now += 30_000
        assertTrue(session.tick(recordingActive = false))
        now += 30_000
        // No workout happened, so no tail either.
        assertFalse(session.tick(recordingActive = false))
    }

    @Test
    fun `a recording that starts after the sharing does is followed`() {
        session.startWithWorkout(10 * minute, recordingActive = false)
        now += 10_000
        session.onRecordingStarted()
        now += 120 * minute
        assertTrue(session.tick(recordingActive = true))
        session.onRecordingEnded()
        assertEquals(10 * minute, session.remainingMillis())
    }

    @Test
    fun `a stale session found at launch is interrupted only if it had time left`() {
        val cut = SharingSnapshot(active = true, untilMillis = now + minute)
        assertTrue(SharingSession.wasInterrupted(cut, now))
        assertFalse(SharingSession.wasInterrupted(cut, now + 2 * minute))
        assertTrue(SharingSession.wasInterrupted(SharingSnapshot(active = true, indefinite = true), now))
        // A crash during a workout leaves a recovered recording, not an active one: no waiting for its end.
        assertTrue(SharingSession.wasInterrupted(SharingSnapshot(active = true, followsRecording = true), now))
        assertFalse(SharingSession.wasInterrupted(SharingSnapshot(), now))
    }

    @Test
    fun `restoring a snapshot continues it`() {
        session.startTimed(10 * minute)
        val again = SharingSession({ now }, session.snapshot)
        assertEquals(10 * minute, again.remainingMillis())
    }
}
