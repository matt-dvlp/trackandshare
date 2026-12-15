package dev.samuelq.gpx.data.share

/** What is persisted of a sharing session, so a restart can tell it was cut short. */
data class SharingSnapshot(
    val active: Boolean = false,
    /** Runs until the user stops it. */
    val indefinite: Boolean = false,
    /** Runs while a recording does, then for [tailMillis]. */
    val followsRecording: Boolean = false,
    /** Epoch millis; sharing carries on at least until then. Null while there is no such time. */
    val untilMillis: Long? = null,
    val tailMillis: Long = 0,
    /** The followed recording has been seen running. */
    val recordingSeen: Boolean = false,
    val startedAtMillis: Long = 0,
)

/** What the session is doing, for words and colours. */
sealed interface SharingPhase {
    data object Off : SharingPhase
    data object Indefinite : SharingPhase

    /** Shares while the workout runs, and [untilMillis] if set, then the tail. */
    data class WithWorkout(val untilMillis: Long?) : SharingPhase

    /** A fixed end, from a timer or a workout's tail. */
    data class Until(val untilMillis: Long) : SharingPhase
}

/**
 * When sharing runs and stops, with no Android in it. Not thread-safe: the owner serialises calls.
 *
 * The later end always wins: a timer that outlasts the workout is not cut short by it, and the
 * tail never shortens a timer.
 */
class SharingSession(private val clock: () -> Long, restored: SharingSnapshot = SharingSnapshot()) {

    var snapshot: SharingSnapshot = restored
        private set

    val active: Boolean get() = snapshot.active

    fun phase(): SharingPhase {
        val s = snapshot
        return when {
            !s.active -> SharingPhase.Off
            s.indefinite -> SharingPhase.Indefinite
            s.followsRecording -> SharingPhase.WithWorkout(s.untilMillis)
            else -> SharingPhase.Until(s.untilMillis ?: clock())
        }
    }

    /** Time left, or null with no fixed end. */
    fun remainingMillis(): Long? {
        val s = snapshot
        if (!s.active || s.indefinite || s.followsRecording) return null
        return s.untilMillis?.let { (it - clock()).coerceAtLeast(0) }
    }

    /** Sharing for [durationMillis] from now, or until a later end it already has. */
    fun startTimed(durationMillis: Long) {
        val now = clock()
        val s = snapshot
        val kept = if (s.active && !s.indefinite) s.untilMillis ?: 0 else 0
        snapshot = s.copy(
            active = true,
            indefinite = false,
            untilMillis = maxOf(kept, now + durationMillis),
            startedAtMillis = if (s.active) s.startedAtMillis else now,
        )
    }

    /** Until the workout ends and [tailMillis] after. [recordingActive]: one is running now. */
    fun startWithWorkout(tailMillis: Long, recordingActive: Boolean) {
        val s = snapshot
        // Indefinite already outlasts it.
        if (s.active && s.indefinite) return
        val now = clock()
        snapshot = s.copy(
            active = true,
            followsRecording = true,
            tailMillis = tailMillis,
            recordingSeen = recordingActive || (s.active && s.followsRecording && s.recordingSeen),
            startedAtMillis = if (s.active && s.followsRecording) s.startedAtMillis else now,
        )
    }

    fun startIndefinite() {
        snapshot = SharingSnapshot(active = true, indefinite = true, startedAtMillis = clock())
    }

    /** Keeps sharing at least [durationMillis] longer than its end or now. No effect when indefinite. */
    fun addTime(durationMillis: Long) {
        val s = snapshot
        if (!s.active || s.indefinite) return
        val now = clock()
        snapshot = s.copy(untilMillis = maxOf(s.untilMillis ?: now, now) + durationMillis)
    }

    /** Immediately, tail and all. */
    fun stop() {
        snapshot = SharingSnapshot()
    }

    fun onRecordingStarted() {
        val s = snapshot
        if (s.active && s.followsRecording && !s.recordingSeen) snapshot = s.copy(recordingSeen = true)
    }

    /** The workout is over: its tail begins. */
    fun onRecordingEnded() {
        val s = snapshot
        if (!s.active || !s.followsRecording) return
        val tailEnd = clock() + s.tailMillis
        snapshot = s.copy(
            followsRecording = false,
            recordingSeen = false,
            untilMillis = if (s.indefinite) s.untilMillis else maxOf(s.untilMillis ?: 0, tailEnd),
        )
        normalise()
    }

    /**
     * Housekeeping, now and then. [recordingActive] catches a missed end, and a recording that
     * never began. Returns whether sharing is still on.
     */
    fun tick(recordingActive: Boolean): Boolean {
        val s = snapshot
        if (s.active && s.followsRecording) {
            when {
                recordingActive -> onRecordingStarted()
                s.recordingSeen -> onRecordingEnded()
                clock() - s.startedAtMillis > START_GRACE_MILLIS -> {
                    // It never started (location off, refused): no workout, so no tail either.
                    snapshot = s.copy(followsRecording = false)
                }
            }
        }
        normalise()
        return snapshot.active
    }

    private fun normalise() {
        val s = snapshot
        if (!s.active || s.indefinite || s.followsRecording) return
        if ((s.untilMillis ?: 0) <= clock()) snapshot = SharingSnapshot()
    }

    companion object {
        /** Long enough for a start to get its first fix and be seen as running. */
        const val START_GRACE_MILLIS = 45_000L

        /**
         * Sharing found in storage at launch was cut short by the process dying: nothing resumes
         * it, but if it still had time to run the user is told. Expired is just over.
         */
        fun wasInterrupted(stored: SharingSnapshot, nowMillis: Long): Boolean = stored.active &&
            (stored.indefinite || stored.followsRecording || (stored.untilMillis ?: 0) > nowMillis)
    }
}
