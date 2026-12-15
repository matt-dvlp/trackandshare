package dev.samuelq.gpx.data.upload

import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Where one finished workout's upload stands. Stored by name. */
enum class UploadStatus {
    /** Waiting for a turn, or for the network. */
    QUEUED,
    UPLOADING,
    UPLOADED,

    /** The server refused the credentials or the address; retried once the settings change. */
    WRONG_SETTINGS,

    /** The server won't take a file this big; it never will. */
    TOO_BIG,

    /** The server answered that this isn't a track it accepts; it won't change by itself. */
    REJECTED,
}

/**
 * One workout's upload, keyed by its row [trackId]. [uuid] names it on the server for good, so
 * sending it again (a retry, or a later fuller version) replaces rather than duplicates.
 */
data class UploadEntry(val trackId: Long, val uuid: String, val status: UploadStatus)

/** The upload section of the settings, as the uploader needs it. */
data class UploadConfig(val enabled: Boolean, val url: String, val token: String) {
    val available: Boolean get() = enabled && url.startsWith("https://") && url.substringAfter("://").isNotBlank()
}

enum class UploadResult { OK, RETRY, WRONG_SETTINGS, TOO_BIG, REJECTED }

/** A copy of a track's GPX as it should leave the app, and when it started (for the time zone). */
class UploadFile(val file: File, val startedAtEpochMillis: Long?)

fun interface UploadSource {
    /** Null when the track is gone. */
    suspend fun open(trackId: Long): UploadFile?
}

fun interface WorkoutTransport {
    suspend fun upload(url: String, token: String, trackUuid: String, offsetMinutes: Int?, file: File): UploadResult
}

/** Survives the process; the uploader keeps the working copy. */
interface UploadStore {
    fun load(): Map<Long, UploadEntry>
    fun save(entries: Map<Long, UploadEntry>)
}

/**
 * Sends each finished recording's GPX to the user's own server, once, in the background of
 * whatever the app is doing. Nothing here schedules system work (no WorkManager, which would
 * add a network-state permission): a pass runs when something [kick]s it (a save, the app
 * opening, a sharing tick, the Retry button), and a failed pass tries again a few times itself
 * while the process lives.
 *
 * Unlike live positions nothing is ever dropped: a track stays queued until the server has it
 * or says it never will. Only the app's own recordings are queued, and only while the upload is
 * switched on when they are saved, so turning it on never sends old tracks.
 */
class WorkoutUploader(
    private val store: UploadStore,
    private val transport: WorkoutTransport,
    private val source: UploadSource,
    private val config: () -> UploadConfig,
    private val scope: CoroutineScope,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val offsetMinutes: (Long) -> Int = { deviceOffsetMinutes(it) },
    /** Waits between a failed pass and the next try, while the process lives. */
    private val backoffMillis: List<Long> = DEFAULT_BACKOFF_MILLIS,
) {

    // A process that died mid-upload leaves UPLOADING behind; it just wasn't finished.
    private val _entries = MutableStateFlow(
        store.load().mapValues { (_, e) ->
            if (e.status == UploadStatus.UPLOADING) e.copy(status = UploadStatus.QUEUED) else e
        },
    )
    val entries: StateFlow<Map<Long, UploadEntry>> = _entries.asStateFlow()

    private val passLock = Mutex()
    private val stateLock = Any()
    private var running = false
    private var again = false

    /** Cuts a wait between tries short: a kick means something changed, or the user asked. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /**
     * A recording was saved; [serverId] is what its live pings used, if they carried one. One saved
     * again (a continued track) goes back in the queue under the id it has, whatever became of its
     * last upload, so the server's copy is replaced by the longer one.
     */
    fun enqueue(trackId: Long, serverId: String? = null) {
        if (!config().available) return
        val moved = change { all ->
            val entry = all[trackId]
            when {
                entry == null -> all + (trackId to UploadEntry(trackId, serverId ?: newId(), UploadStatus.QUEUED))
                entry.status == UploadStatus.QUEUED -> all
                else -> all + (trackId to entry.copy(status = UploadStatus.QUEUED))
            }
        }
        if (moved) kick()
    }

    /** The Retry button: any upload that isn't done or running goes back in the queue. */
    fun retry(trackId: Long) {
        val moved = change { all ->
            val entry = all[trackId]
            if (entry == null || entry.status == UploadStatus.UPLOADED || entry.status == UploadStatus.UPLOADING) all
            else all + (trackId to entry.copy(status = UploadStatus.QUEUED))
        }
        if (moved) kick()
    }

    /** Tracks deleted: their uploads are no longer wanted. */
    fun forget(trackIds: Collection<Long>) {
        change { all -> all - trackIds.toSet() }
    }

    /**
     * The address, token or switch changed, or the app started: what the server refused for its
     * credentials gets another go, then anything waiting is sent.
     */
    fun onSettingsOrStart() {
        change { all ->
            all.mapValues { (_, e) ->
                if (e.status == UploadStatus.WRONG_SETTINGS) e.copy(status = UploadStatus.QUEUED) else e
            }
        }
        kick()
    }

    /** Starts a pass unless one is running, which then runs once more. */
    fun kick() {
        if (_entries.value.none { it.value.status == UploadStatus.QUEUED }) return
        synchronized(stateLock) {
            if (running) {
                again = true
                wake.trySend(Unit)
                return
            }
            running = true
        }
        scope.launch { runPasses() }
    }

    private suspend fun runPasses() {
        var retries = 0
        while (true) {
            val finished = try {
                pass()
            } catch (e: CancellationException) {
                synchronized(stateLock) { running = false }
                throw e
            }
            if (finished) {
                retries = 0
                val more = synchronized(stateLock) {
                    if (again) {
                        again = false
                        true
                    } else {
                        running = false
                        false
                    }
                }
                if (!more) return
            } else {
                if (retries >= backoffMillis.size) {
                    // Next trigger tries again.
                    synchronized(stateLock) {
                        running = false
                        again = false
                    }
                    return
                }
                val woken = withTimeoutOrNull(backoffMillis[retries]) { wake.receive() }
                retries = if (woken != null) 0 else retries + 1
            }
        }
    }

    /**
     * Sends what is queued, oldest first, each once. False if one hit a problem worth trying
     * again later (no network, a busy server); the rest then wait.
     */
    suspend fun pass(): Boolean = passLock.withLock { passLocked() }

    private suspend fun passLocked(): Boolean {
        val tried = mutableSetOf<Long>()
        while (true) {
            val cfg = config()
            if (!cfg.available) return true
            val entry = _entries.value.values
                .filter { it.status == UploadStatus.QUEUED && it.trackId !in tried }
                .minByOrNull { it.trackId } ?: return true
            tried += entry.trackId
            setStatus(entry, UploadStatus.UPLOADING)

            val file = try {
                source.open(entry.trackId)
            } catch (e: CancellationException) {
                setStatus(entry, UploadStatus.QUEUED)
                throw e
            } catch (_: Exception) {
                setStatus(entry, UploadStatus.QUEUED)
                return false
            }
            if (file == null) {
                change { it - entry.trackId }
                continue
            }
            val offset = file.startedAtEpochMillis?.let(offsetMinutes)
            val result = try {
                transport.upload(cfg.url, cfg.token, entry.uuid, offset, file.file)
            } catch (e: CancellationException) {
                setStatus(entry, UploadStatus.QUEUED)
                throw e
            } catch (_: Exception) {
                UploadResult.RETRY
            }
            when (result) {
                UploadResult.OK -> setStatusIfUploading(entry, UploadStatus.UPLOADED)
                UploadResult.RETRY -> {
                    setStatus(entry, UploadStatus.QUEUED)
                    return false
                }
                UploadResult.WRONG_SETTINGS -> {
                    // The same credentials will fail for every other one too.
                    change { all ->
                        all.mapValues { (_, e) ->
                            if (e.status == UploadStatus.QUEUED || e.trackId == entry.trackId) {
                                e.copy(status = UploadStatus.WRONG_SETTINGS)
                            } else {
                                e
                            }
                        }
                    }
                    return true
                }
                UploadResult.TOO_BIG -> setStatusIfUploading(entry, UploadStatus.TOO_BIG)
                UploadResult.REJECTED -> setStatusIfUploading(entry, UploadStatus.REJECTED)
            }
        }
    }

    /** The answer for what was sent, unless the track was queued again meanwhile: that newer copy is still to go. */
    private fun setStatusIfUploading(entry: UploadEntry, status: UploadStatus) {
        change { all ->
            val current = all[entry.trackId] ?: return@change all
            if (current.status != UploadStatus.UPLOADING) return@change all
            all + (entry.trackId to current.copy(status = status))
        }
    }

    private fun setStatus(entry: UploadEntry, status: UploadStatus) {
        change { all ->
            val current = all[entry.trackId] ?: return@change all
            all + (entry.trackId to current.copy(status = status))
        }
    }

    /** Applies [edit] and stores the result; true if it changed anything. */
    private fun change(edit: (Map<Long, UploadEntry>) -> Map<Long, UploadEntry>): Boolean = synchronized(stateLock) {
        val before = _entries.value
        val after = edit(before)
        if (after == before) {
            false
        } else {
            _entries.value = after
            store.save(after)
            true
        }
    }

    companion object {
        val DEFAULT_BACKOFF_MILLIS = listOf(30_000L, 60_000L, 2 * 60_000L, 5 * 60_000L, 10 * 60_000L)

        /** The phone's offset from UTC in minutes at [epochMillis], for the server to show the workout's local time. */
        fun deviceOffsetMinutes(epochMillis: Long): Int =
            ZoneId.systemDefault().rules.getOffset(Instant.ofEpochMilli(epochMillis)).totalSeconds / 60
    }
}
