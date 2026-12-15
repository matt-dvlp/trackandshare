package dev.samuelq.gpx.ui.record

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.samuelq.gpx.data.record.RecordingController
import dev.samuelq.gpx.data.record.RecordingEvent
import dev.samuelq.gpx.data.record.RecordingState
import dev.samuelq.gpx.data.share.PartialSender
import dev.samuelq.gpx.data.share.PartialStatus
import dev.samuelq.gpx.data.share.SharingSettingsRepository
import dev.samuelq.gpx.data.track.TrackLabel
import dev.samuelq.gpx.data.track.TrackRepository
import dev.samuelq.gpx.di.appContainer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The recording as the UI sees it: its state, its outcomes and what the user can do to it. */
class RecordingViewModel(
    private val controller: RecordingController,
    tracks: TrackRepository,
    sharing: SharingSettingsRepository,
    partial: PartialSender,
) : ViewModel() {

    val state: StateFlow<RecordingState> = controller.state

    /** Stop was asked for, from the sheet or the notification, and awaits an answer. */
    val stopRequested: StateFlow<Boolean> = controller.stopRequested

    /** Delivered once, so only [RecordingOutcomes] collects them. */
    val events: Flow<RecordingEvent> = controller.events

    /** How the partial workout's sending goes; null unless it has its own address (sharing shows its own). */
    val partialStatus: StateFlow<PartialStatus?> =
        combine(sharing.settings, partial.status, controller.state) { settings, status, recording ->
            // Not while continuing a saved track: it sends nothing then, so it would only say "waiting".
            val continuing = (recording as? RecordingState.Active)?.continuing == true
            status.takeIf { settings.partialSeparate && !continuing }
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(SHARE_GRACE_MILLIS), null)

    /** The running recording's activity, on its own so a tick doesn't rebuild [categories]. */
    private val activity: Flow<String> =
        controller.state.map { (it as? RecordingState.Active)?.activity.orEmpty() }.distinctUntilChanged()

    /** For naming a recording as it's saved; the default is what the activity chip says, else the last one's. */
    internal val categories: StateFlow<CategoryChoice> =
        combine(tracks.categories, tracks.lastRecordingCategory, activity) { all, last, current ->
            CategoryChoice(all, current.ifBlank { last.orEmpty() })
        }
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(SHARE_GRACE_MILLIS),
                CategoryChoice(emptyList(), ""),
            )

    /** Not cached: location can be toggled at any time. */
    val isGpsEnabled: Boolean get() = controller.isGpsEnabled

    fun start() = controller.start()

    /** Adds another leg to the saved track [row]; Stop writes over it. */
    fun continueTrack(row: Long) = controller.continueTrack(row)

    fun pause() = controller.pause()
    fun resume() = controller.resume()
    fun requestStop() = controller.requestStop()
    fun cancelStop() = controller.cancelStop()
    fun stop(label: TrackLabel) = controller.stop(label)
    fun discard(label: TrackLabel) = controller.discard(label)
    fun markWaypoint() = controller.markWaypoint()
    fun addWaypoint(name: String) = controller.addWaypoint(name)
    fun setColor(slot: Int) = controller.setColor(slot)
    fun setActivity(name: String) = controller.setActivity(name)

    companion object {
        private const val SHARE_GRACE_MILLIS = 5_000L

        val Factory = viewModelFactory {
            initializer {
                RecordingViewModel(
                    appContainer.recordingController,
                    appContainer.trackRepository,
                    appContainer.sharingSettings,
                    appContainer.partialSender,
                )
            }
        }
    }
}
