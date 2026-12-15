package dev.samuelq.gpx.data.upload

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class WorkoutUploaderTest {

    private class MemoryStore(var saved: Map<Long, UploadEntry> = emptyMap()) : UploadStore {
        override fun load() = saved
        override fun save(entries: Map<Long, UploadEntry>) {
            saved = entries
        }
    }

    private class Sent(val url: String, val token: String, val uuid: String, val offset: Int?)

    private val sent = mutableListOf<Sent>()
    private val answers = ArrayDeque<UploadResult>()
    private var config = UploadConfig(enabled = true, url = "https://x/w", token = "tok")
    private val gone = mutableSetOf<Long>()
    private var nextId = 0
    private val store = MemoryStore()

    private val transport = WorkoutTransport { url, token, uuid, offset, _ ->
        sent += Sent(url, token, uuid, offset)
        answers.removeFirstOrNull() ?: UploadResult.OK
    }

    private val source = UploadSource { id ->
        if (id in gone) null else UploadFile(File("track-$id.gpx"), 1_700_000_000_000L)
    }

    /** A scope that never runs anything, so a test can drive [WorkoutUploader.pass] itself. */
    private val inert = CoroutineScope(Job().apply { cancel() })

    private fun uploader(scope: CoroutineScope, store: UploadStore = this.store) = WorkoutUploader(
        store = store,
        transport = transport,
        source = source,
        config = { config },
        scope = scope,
        newId = { "id-${nextId++}" },
        offsetMinutes = { 480 },
        backoffMillis = listOf(1_000L, 2_000L),
    )

    @Test
    fun `a saved recording is queued and sent once`() = runTest {
        val uploader = uploader(this)
        uploader.enqueue(7)
        advanceUntilIdle()
        assertEquals(1, sent.size)
        assertEquals("id-0", sent[0].uuid)
        assertEquals("https://x/w", sent[0].url)
        assertEquals("tok", sent[0].token)
        assertEquals(480, sent[0].offset)
        assertEquals(UploadStatus.UPLOADED, uploader.entries.value.getValue(7).status)
        assertEquals(UploadStatus.UPLOADED, store.saved.getValue(7).status)
    }

    @Test
    fun `a recording whose pings carried an id is uploaded under it`() = runTest {
        val uploader = uploader(this)
        uploader.enqueue(7, "3f2b8c1e-5d4a-4e6f-9a7b-0c1d2e3f4a5b")
        advanceUntilIdle()
        assertEquals("3f2b8c1e-5d4a-4e6f-9a7b-0c1d2e3f4a5b", sent.single().uuid)
        assertEquals("3f2b8c1e-5d4a-4e6f-9a7b-0c1d2e3f4a5b", uploader.entries.value.getValue(7).uuid)
    }

    @Test
    fun `nothing is queued while the upload is off or has no address`() = runTest {
        val uploader = uploader(this)
        config = config.copy(enabled = false)
        uploader.enqueue(1)
        config = UploadConfig(enabled = true, url = "", token = "t")
        uploader.enqueue(2)
        config = UploadConfig(enabled = true, url = "http://plain/w", token = "t")
        uploader.enqueue(3)
        advanceUntilIdle()
        assertTrue(uploader.entries.value.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `the same track is not queued twice`() = runTest {
        val uploader = uploader(this)
        uploader.enqueue(7)
        uploader.enqueue(7)
        advanceUntilIdle()
        assertEquals(1, sent.size)
    }

    @Test
    fun `a track saved again goes back in the queue under the id it has`() = runTest {
        val uploader = uploader(this)
        uploader.enqueue(7, "recording-a")
        advanceUntilIdle()
        assertEquals(UploadStatus.UPLOADED, uploader.entries.value.getValue(7).status)

        uploader.enqueue(7, "recording-a")
        advanceUntilIdle()
        assertEquals(2, sent.size)
        assertEquals(listOf("recording-a", "recording-a"), sent.map { it.uuid })
        assertEquals(UploadStatus.UPLOADED, uploader.entries.value.getValue(7).status)
    }

    @Test
    fun `saved again while the last copy is being sent, the newer copy still goes`() = runTest {
        val release = CompletableDeferred<Unit>()
        val slow = WorkoutTransport { url, token, uuid, offset, _ ->
            sent += Sent(url, token, uuid, offset)
            if (sent.size == 1) release.await()
            UploadResult.OK
        }
        val uploader = WorkoutUploader(
            store = store,
            transport = slow,
            source = source,
            config = { config },
            scope = this,
            newId = { "id-${nextId++}" },
            offsetMinutes = { 480 },
            backoffMillis = listOf(1_000L, 2_000L),
        )
        uploader.enqueue(7, "recording-a")
        runCurrent()
        assertEquals(UploadStatus.UPLOADING, uploader.entries.value.getValue(7).status)

        uploader.enqueue(7, "recording-a")
        release.complete(Unit)
        advanceUntilIdle()

        assertEquals(2, sent.size)
        assertEquals(UploadStatus.UPLOADED, uploader.entries.value.getValue(7).status)
    }

    @Test
    fun `a network failure keeps it queued with the same id and tries again`() = runTest {
        val uploader = uploader(this)
        answers += UploadResult.RETRY
        uploader.enqueue(7)
        advanceUntilIdle()
        assertEquals(2, sent.size)
        assertEquals(sent[0].uuid, sent[1].uuid)
        assertEquals(UploadStatus.UPLOADED, uploader.entries.value.getValue(7).status)
    }

    @Test
    fun `it gives up after its retries and waits for the next trigger`() = runTest {
        val uploader = uploader(this)
        repeat(10) { answers += UploadResult.RETRY }
        uploader.enqueue(7)
        advanceUntilIdle()
        // First try plus one per wait.
        assertEquals(3, sent.size)
        assertEquals(UploadStatus.QUEUED, uploader.entries.value.getValue(7).status)

        answers.clear()
        uploader.kick()
        advanceUntilIdle()
        assertEquals(UploadStatus.UPLOADED, uploader.entries.value.getValue(7).status)
    }

    @Test
    fun `a pass sends the oldest first and never drops what failed`() = runTest {
        val uploader = uploader(inert)
        answers += UploadResult.RETRY
        uploader.enqueue(9)
        uploader.enqueue(3)
        // Track 3 is the older one (the lower row id) although it was saved second: id-1.
        assertEquals(false, uploader.pass())
        assertEquals(listOf("id-1"), sent.map { it.uuid })
        assertEquals(UploadStatus.QUEUED, uploader.entries.value.getValue(3).status)
        assertEquals(UploadStatus.QUEUED, uploader.entries.value.getValue(9).status)
        assertEquals(true, uploader.pass())
        assertEquals(listOf("id-1", "id-1", "id-0"), sent.map { it.uuid })
        assertEquals(UploadStatus.UPLOADED, uploader.entries.value.getValue(3).status)
        assertEquals(UploadStatus.UPLOADED, uploader.entries.value.getValue(9).status)
    }

    @Test
    fun `refused credentials stop the pass and wait for new settings`() = runTest {
        val uploader = uploader(this)
        answers += UploadResult.WRONG_SETTINGS
        uploader.enqueue(1)
        uploader.enqueue(2)
        advanceUntilIdle()
        assertEquals(1, sent.size)
        assertEquals(UploadStatus.WRONG_SETTINGS, uploader.entries.value.getValue(1).status)
        assertEquals(UploadStatus.WRONG_SETTINGS, uploader.entries.value.getValue(2).status)

        config = config.copy(token = "new")
        uploader.onSettingsOrStart()
        advanceUntilIdle()
        assertEquals(3, sent.size)
        assertEquals("new", sent.last().token)
        assertEquals(UploadStatus.UPLOADED, uploader.entries.value.getValue(1).status)
        assertEquals(UploadStatus.UPLOADED, uploader.entries.value.getValue(2).status)
    }

    @Test
    fun `too big and rejected stay put until Retry`() = runTest {
        val uploader = uploader(this)
        answers += UploadResult.TOO_BIG
        answers += UploadResult.REJECTED
        uploader.enqueue(1)
        uploader.enqueue(2)
        advanceUntilIdle()
        assertEquals(UploadStatus.TOO_BIG, uploader.entries.value.getValue(1).status)
        assertEquals(UploadStatus.REJECTED, uploader.entries.value.getValue(2).status)

        uploader.onSettingsOrStart()
        advanceUntilIdle()
        assertEquals(2, sent.size)

        uploader.retry(2)
        advanceUntilIdle()
        assertEquals(3, sent.size)
        assertEquals(UploadStatus.UPLOADED, uploader.entries.value.getValue(2).status)
    }

    @Test
    fun `retry does nothing for an upload that is done`() = runTest {
        val uploader = uploader(this)
        uploader.enqueue(1)
        advanceUntilIdle()
        uploader.retry(1)
        uploader.retry(99)
        advanceUntilIdle()
        assertEquals(1, sent.size)
    }

    @Test
    fun `a deleted track is dropped, and one that vanished before its turn is forgotten`() = runTest {
        val uploader = uploader(inert)
        answers += UploadResult.RETRY
        uploader.enqueue(1)
        uploader.enqueue(2)
        assertEquals(false, uploader.pass())
        uploader.forget(listOf(1))
        gone += 2
        assertEquals(true, uploader.pass())
        assertTrue(uploader.entries.value.isEmpty())
        assertEquals(1, sent.size)
    }

    @Test
    fun `switching the upload off leaves the queue alone`() = runTest {
        val uploader = uploader(inert)
        answers += UploadResult.RETRY
        uploader.enqueue(1)
        assertEquals(false, uploader.pass())
        config = config.copy(enabled = false)
        assertEquals(true, uploader.pass())
        assertEquals(UploadStatus.QUEUED, uploader.entries.value.getValue(1).status)
        assertEquals(1, sent.size)
    }

    @Test
    fun `an upload the process died in the middle of is queued again`() = runTest {
        val old = MemoryStore(mapOf(5L to UploadEntry(5, "old-id", UploadStatus.UPLOADING)))
        val uploader = uploader(this, old)
        assertEquals(UploadStatus.QUEUED, uploader.entries.value.getValue(5).status)
        uploader.kick()
        advanceUntilIdle()
        assertEquals("old-id", sent.single().uuid)
    }

    @Test
    fun `entries survive in the stored form`() {
        val entries = mapOf(
            4L to UploadEntry(4, "a-b", UploadStatus.WRONG_SETTINGS),
            2L to UploadEntry(2, "c-d", UploadStatus.UPLOADED),
        )
        val text = PrefsUploadStore.encode(entries)
        assertEquals(entries, PrefsUploadStore.decode(text))
        assertEquals(entries, PrefsUploadStore.decode(text + "\nnonsense\n1,,QUEUED\n3,x,WHAT"))
    }
}
