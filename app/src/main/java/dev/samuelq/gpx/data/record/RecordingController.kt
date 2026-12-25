package dev.samuelq.gpx.data.record

import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import dev.samuelq.gpx.core.model.TrackPoint
import dev.samuelq.gpx.core.model.TrackPoints
import dev.samuelq.gpx.core.model.Waypoint
import dev.samuelq.gpx.data.track.TrackLabel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow

sealed interface RecordingState {

    data object Idle : RecordingState

    data class Active(
        val paused: Boolean,
        /** Slowed to a stop and waiting to see it move again; the GPS is still on. */
        val autoPaused: Boolean = false,
        val pointCount: Int,
        val distanceMeters: Double,
        /** What the segments add up to: pauses and the gaps between legs are left out. */
        val totalSeconds: Double,
        val lastPoint: TrackPoint?,
        val currentSpeedMps: Double?,
        /** Of the last reading, accepted or not, to tell a cold start from poor fixes. */
        val accuracyMeters: Double?,
        val accuracyLimitMeters: Double,
        /** Oldest first. */
        val waypoints: List<Waypoint>,
        /** Switched off mid-recording; recording resumes when it's back. */
        val locationOff: Boolean,
        /** The route palette slot it's drawn in and will be saved with. */
        val colorSlot: Int,
        /** The category it will be saved under unless changed at Stop; blank is none. */
        val activity: String = "",
        /** What the user's server knows it by, for live pings and the final upload. */
        val trackId: String? = null,
        /** Another leg of a saved track, which Stop writes over. */
        val continuing: Boolean = false,
    ) : RecordingState {
        /** Shared by the sheet and the notification, so they agree. */
        val status: RecordingStatus
            get() = when {
                paused -> RecordingStatus.PAUSED
                autoPaused -> RecordingStatus.AUTO_PAUSED
                locationOff -> RecordingStatus.LOCATION_OFF
                lastPoint != null -> RecordingStatus.RECORDING
                else -> RecordingStatus.WAITING
            }
    }
}

/** A saved track a recording is being checked against; its [points] are loaded once. */
class FollowedTrack(val id: Long, val name: String, val points: TrackPoints)

/** Where a recording stands against the [FollowedTrack]. */
sealed interface FollowStatus {
    /** Nothing checked yet: not recording, or no fix. */
    data object Waiting : FollowStatus

    data object OnTrack : FollowStatus

    /** [meters] away, in tens, which is all the GPS can say. */
    data class Off(val meters: Int) : FollowStatus
}

/** Waiting covers a weak signal, which the sheet details from the accuracy. */
enum class RecordingStatus { WAITING, RECORDING, LOCATION_OFF, PAUSED, AUTO_PAUSED }

/** Delivered once. */
sealed interface RecordingEvent {
    /** [id] is the saved track's row. */
    data class Saved(val id: Long) : RecordingEvent

    /** [recording] is null when there was nothing worth an undo. */
    class Discarded(val recording: DiscardedRecording?) : RecordingEvent

    data class Failed(@StringRes val messageRes: Int) : RecordingEvent

    /** The save failed; the log is claimed for recovery, to be offered again now. */
    data object Unsaved : RecordingEvent
}

/** Where the UI sends commands to [RecordingService] and observes what it publishes. */
class RecordingController(context: Context, private val locationSource: LocationSource) {

    private val appContext = context.applicationContext

    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    val state: StateFlow<RecordingState> = _state.asStateFlow()

    /** The live route; apart from [state] since it updates less often. A pause starts a segment. */
    private val _trace = MutableStateFlow(TrackPoints.EMPTY)
    val trace: StateFlow<TrackPoints> = _trace.asStateFlow()

    private val _events = Channel<RecordingEvent>(Channel.BUFFERED)
    val events: Flow<RecordingEvent> = _events.receiveAsFlow()

    /** Stop was tapped, in the app or the notification; the save dialog is up until answered. */
    private val _stopRequested = MutableStateFlow(false)
    val stopRequested: StateFlow<Boolean> = _stopRequested.asStateFlow()

    /** The track the recording is kept to, or null; chosen at any time, checked while recording. */
    private val _followed = MutableStateFlow<FollowedTrack?>(null)
    val followed: StateFlow<FollowedTrack?> = _followed.asStateFlow()

    private val _followStatus = MutableStateFlow<FollowStatus>(FollowStatus.Waiting)
    val followStatus: StateFlow<FollowStatus> = _followStatus.asStateFlow()

    fun follow(track: FollowedTrack) {
        _followStatus.value = FollowStatus.Waiting
        _followed.value = track
    }

    fun stopFollowing() {
        _followed.value = null
        _followStatus.value = FollowStatus.Waiting
    }

    internal fun updateFollowStatus(status: FollowStatus) {
        _followStatus.value = status
    }

    internal fun update(state: RecordingState) {
        _state.value = state
        if (state == RecordingState.Idle) _stopRequested.value = false
    }

    internal fun updateTrace(trace: TrackPoints) {
        _trace.value = trace
    }

    /** Non-suspending, so events from a scope being cancelled aren't lost. */
    internal fun emit(event: RecordingEvent) {
        _events.trySend(event)
    }

    /** Not cached: location can be toggled at any time. */
    val isGpsEnabled: Boolean get() = locationSource.isGpsEnabled

    fun start() = send(RecordingService.ACTION_START)
    fun pause() = send(RecordingService.ACTION_PAUSE)
    fun resume() = send(RecordingService.ACTION_RESUME)

    /** Carries on [recording] where it stopped, if it's still [AbandonedRecording.resumable]. */
    fun resume(recording: AbandonedRecording) = send(RecordingService.ACTION_START) {
        putExtra(RecordingService.EXTRA_RESUME, recording.file.name)
    }

    /** Adds another leg to the saved track [row], which Stop then writes over. */
    fun continueTrack(row: Long) = send(RecordingService.ACTION_START) {
        putExtra(RecordingService.EXTRA_CONTINUE, row)
    }

    /** Asks first, holding the recording where it is; nothing stops until [stop] or [discard]. */
    fun requestStop() {
        if (_state.value !is RecordingState.Active || _stopRequested.value) return
        _stopRequested.value = true
        send(RecordingService.ACTION_HOLD)
    }

    /** Keeps recording. */
    fun cancelStop() {
        _stopRequested.value = false
        send(RecordingService.ACTION_RELEASE)
    }

    /** A blank name uses the default. */
    fun stop(label: TrackLabel) = answerStop(RecordingService.ACTION_STOP, label)

    /** [label] is what an undo saves it as. */
    fun discard(label: TrackLabel) = answerStop(RecordingService.ACTION_DISCARD, label)

    private fun answerStop(action: String, label: TrackLabel) {
        _stopRequested.value = false
        send(action) {
            putExtra(RecordingService.EXTRA_NAME, label.name)
            putExtra(RecordingService.EXTRA_CATEGORY, label.category)
        }
    }

    /** As its dialog opens, so the waypoint is where it was asked for, not where it's named. */
    fun markWaypoint() = send(RecordingService.ACTION_MARK_WAYPOINT)

    /** At the last [markWaypoint], if any. [name] may be blank. */
    fun addWaypoint(name: String) = send(RecordingService.ACTION_WAYPOINT) {
        putExtra(RecordingService.EXTRA_WAYPOINT_NAME, name)
    }

    fun setColor(slot: Int) = send(RecordingService.ACTION_COLOR) {
        putExtra(RecordingService.EXTRA_COLOR, slot)
    }

    /** The category the recording is saved under; may change at any time. */
    fun setActivity(name: String) = send(RecordingService.ACTION_ACTIVITY) {
        putExtra(RecordingService.EXTRA_ACTIVITY, name)
    }

    private fun send(action: String, extras: Intent.() -> Unit = {}) {
        val intent = Intent(appContext, RecordingService::class.java).setAction(action).apply(extras)
        if (action == RecordingService.ACTION_START) {
            appContext.startForegroundService(intent)
        } else {
            appContext.startService(intent)
        }
    }
}
