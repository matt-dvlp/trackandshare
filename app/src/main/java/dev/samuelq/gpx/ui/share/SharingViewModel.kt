package dev.samuelq.gpx.ui.share

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.samuelq.gpx.data.record.RecordingController
import dev.samuelq.gpx.data.record.RecordingState
import dev.samuelq.gpx.data.share.ShareOption
import dev.samuelq.gpx.data.share.SharingController
import dev.samuelq.gpx.data.share.SharingSettings
import dev.samuelq.gpx.data.share.SharingSettingsRepository
import dev.samuelq.gpx.data.share.SharingState
import dev.samuelq.gpx.data.share.StartResult
import dev.samuelq.gpx.di.appContainer
import kotlinx.coroutines.flow.StateFlow

/** The share button and its dialog, and the auto-share that goes with starting a recording. */
class SharingViewModel(
    private val controller: SharingController,
    settings: SharingSettingsRepository,
    private val recorder: RecordingController,
) : ViewModel() {

    val state: StateFlow<SharingState> = controller.state
    val settings: StateFlow<SharingSettings> = settings.settings

    /** Not cached: location can be toggled at any time. */
    val isGpsEnabled: Boolean get() = recorder.isGpsEnabled

    /** "During this workout" only means something with one running. */
    val recordingActive: Boolean get() = recorder.state.value is RecordingState.Active

    fun start(option: ShareOption): StartResult = controller.start(option)

    /** Just before a recording starts, in the same tap; null if auto-share is off. */
    fun startWithRecordingIfAuto(): StartResult? = controller.startWithWorkoutIfAuto()

    fun addTime(minutes: Int) = controller.addTime(minutes)

    fun stop() = controller.stop()

    companion object {
        val Factory = viewModelFactory {
            initializer {
                SharingViewModel(
                    appContainer.sharingController,
                    appContainer.sharingSettings,
                    appContainer.recordingController,
                )
            }
        }
    }
}
