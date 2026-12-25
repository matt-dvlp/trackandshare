package dev.samuelq.gpx.data.record

import dev.samuelq.gpx.data.track.TrackRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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

    private val _startRequested = MutableStateFlow(false)

    /**
     * "Start workout" was picked away from the map, which does the starting: the location
     * permission is asked for there. In memory, so a restart doesn't begin a recording unasked.
     */
    val startRequested: StateFlow<Boolean> = _startRequested

    fun requestStart() {
        _startRequested.value = true
    }

    fun startHandled() {
        _startRequested.value = false
    }

    /** A deleted track can't be followed. */
    fun onDeleted(ids: List<Long>) {
        val id = controller.followed.value?.id ?: return
        if (id in ids) controller.stopFollowing()
    }
}
