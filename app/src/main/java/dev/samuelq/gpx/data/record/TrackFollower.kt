package dev.samuelq.gpx.data.record

import dev.samuelq.gpx.data.track.TrackRepository

/**
 * Picks the saved track a recording is kept to. Its points are read once, here, so each fix of a
 * recording only measures against memory.
 */
class TrackFollower(
    private val repository: TrackRepository,
    private val controller: RecordingController,
) {
    /** The followed track's row, or null. */
    val followed = controller.followed

    /** False if the track couldn't be read. [name] is how the alerts and the sheet call it. */
    suspend fun follow(id: Long, name: String): Boolean {
        // Without touching the recent order, as drawing doesn't.
        val loaded = repository.geometry(id).getOrNull() ?: return false
        if (loaded.track.points.size == 0) return false
        controller.follow(FollowedTrack(id, name, loaded.track.points))
        return true
    }

    /** Whether a recording is under way, which is when the checks run. */
    val isRecording: Boolean get() = controller.state.value is RecordingState.Active

    fun stop() = controller.stopFollowing()

    /** A deleted track can't be followed. */
    fun onDeleted(ids: List<Long>) {
        val id = controller.followed.value?.id ?: return
        if (id in ids) controller.stopFollowing()
    }
}
