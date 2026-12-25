package dev.samuelq.gpx.di

import android.content.Context
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewmodel.CreationExtras
import dev.samuelq.gpx.GpxApplication
import dev.samuelq.gpx.data.db.GpxDatabase
import dev.samuelq.gpx.data.map.MapStore
import dev.samuelq.gpx.data.record.LocationSource
import dev.samuelq.gpx.data.record.RecordingController
import dev.samuelq.gpx.data.record.RecordingRecovery
import dev.samuelq.gpx.data.record.TrackFollower
import dev.samuelq.gpx.data.settings.SettingsRepository
import dev.samuelq.gpx.data.share.HttpPositionTransport
import dev.samuelq.gpx.data.share.PartialSender
import dev.samuelq.gpx.data.share.PartialTarget
import dev.samuelq.gpx.data.share.SharingController
import dev.samuelq.gpx.data.share.SharingSettingsRepository
import dev.samuelq.gpx.data.track.TrackRepository
import dev.samuelq.gpx.data.upload.HttpWorkoutTransport
import dev.samuelq.gpx.data.upload.PrefsUploadStore
import dev.samuelq.gpx.data.upload.UploadConfig
import dev.samuelq.gpx.data.upload.UploadFile
import dev.samuelq.gpx.data.upload.WorkoutUploader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Manual dependency wiring: the graph is a handful of objects, too few for Hilt. */
class AppContainer(context: Context) {

    private val appContext = context.applicationContext

    /** Outlives any screen: a recovery, delete or edit must finish even if the UI is gone. */
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val database by lazy { GpxDatabase.create(appContext) }

    val trackRepository: TrackRepository by lazy {
        TrackRepository(appContext, database.trackDao(), settingsRepository, applicationScope).also { repository ->
            repository.onRecordingSaved = { id, serverId -> workoutUploader.enqueue(id, serverId) }
            repository.onDeleted = { ids ->
                workoutUploader.forget(ids)
                trackFollower.onDeleted(ids)
            }
        }
    }

    /** Sends each finished recording to the user's own server, when that is switched on. */
    val workoutUploader: WorkoutUploader by lazy {
        WorkoutUploader(
            store = PrefsUploadStore(appContext),
            transport = HttpWorkoutTransport(),
            source = { id ->
                trackRepository.fileForUpload(id)?.let { (file, startedAt) -> UploadFile(file, startedAt) }
            },
            config = {
                val settings = sharingSettings.settings.value
                UploadConfig(settings.uploadEnabled, settings.uploadUrl, sharingSettings.uploadToken())
            },
            scope = applicationScope,
        )
    }

    val locationSource = LocationSource(appContext)

    /** Held here so state outlives any screen during a recording. */
    val recordingController = RecordingController(appContext, locationSource)

    /** Picks the track a recording is kept to; the recording service does the checking. */
    val trackFollower by lazy { TrackFollower(trackRepository, recordingController) }

    val recordingRecovery by lazy { RecordingRecovery(appContext, trackRepository, applicationScope) }

    val settingsRepository by lazy { SettingsRepository(appContext) }

    val sharingSettings by lazy { SharingSettingsRepository(appContext) }

    /** Held here so sharing outlives any screen; sampling is [dev.samuelq.gpx.data.share.SharingService]'s. */
    val sharingController by lazy {
        SharingController(appContext, sharingSettings, recordingController, applicationScope)
    }

    /** Sends a recording's positions to the partial-workout address, when that is chosen; the recording feeds it. */
    val partialSender by lazy {
        PartialSender(
            transport = HttpPositionTransport(),
            target = {
                val settings = sharingSettings.settings.value
                if (settings.partialSeparate) {
                    PartialTarget(settings.partialUrl, sharingSettings.uploadToken())
                } else {
                    null
                }
            },
            scope = applicationScope,
        )
    }

    val mapStore by lazy { MapStore(appContext, applicationScope) }

    /** Undispatched, so it holds the recovery lock before any recording can start. */
    fun claimAbandonedRecording() {
        applicationScope.launch(start = CoroutineStart.UNDISPATCHED) {
            recordingRecovery.claimAtLaunch()
            recordingRecovery.purgeDiscarded()
        }
    }

    /**
     * Sends what is waiting at launch, and again whenever the upload's address, token or switch changes
     * (which also gives another go to uploads the server refused for their credentials).
     */
    fun hideExistingTracksOnce() {
        applicationScope.launch { runCatching { trackRepository.hideExistingOnce() } }
    }

    fun startUploads() {
        // Tracks saved before the row kept the recording's id take their upload's, so they can be continued.
        applicationScope.launch {
            val uploads = workoutUploader.entries.value
            trackRepository.adoptRecordingIds(uploads.mapValues { it.value.uuid })
        }
        applicationScope.launch {
            sharingSettings.settings
                .map { Triple(it.uploadEnabled, it.uploadUrl, it.uploadVersion) }
                .distinctUntilChanged()
                .collect { workoutUploader.onSettingsOrStart() }
        }
    }

    /** Constructs it, so a recording's end is seen from launch, and says if sharing was cut short. */
    fun reportInterruptedSharing() = sharingController.reportInterrupted()

    /** Off the main thread, ahead of the first frame that reads them. */
    fun warmSettings() {
        applicationScope.launch(Dispatchers.IO) { settingsRepository.applyTheme() }
    }

    /** Eager, since the map screen is shown first. */
    fun loadOfflineMaps() {
        applicationScope.launch { mapStore.refresh() }
    }
}

/** Reaches the container from inside a `viewModelFactory { initializer { ... } }` block. */
val CreationExtras.appContainer: AppContainer
    get() = (this[APPLICATION_KEY] as GpxApplication).container
