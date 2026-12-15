package dev.samuelq.gpx.data.upload

import java.io.ByteArrayInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class HttpWorkoutTransportTest {

    private class Seen(val head: String, val body: ByteArray)

    /** A one-shot local server that answers [status]. */
    private class OneShotServer(private val status: Int) {
        private val socket = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val port: Int get() = socket.localPort

        @Volatile
        var seen: Seen? = null
        private val worker = thread(isDaemon = true) {
            runCatching {
                socket.accept().use { client ->
                    val input = client.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) {
                        val b = input.read()
                        if (b < 0) break
                        head.append(b.toChar())
                    }
                    val length = Regex("(?i)content-length: *(\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                    val body = ByteArray(length)
                    var got = 0
                    while (got < length) {
                        val n = input.read(body, got, length - got)
                        if (n < 0) break
                        got += n
                    }
                    seen = Seen(head.toString(), body)
                    client.getOutputStream().apply {
                        write(
                            ("HTTP/1.1 $status X\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}").toByteArray(),
                        )
                        flush()
                    }
                }
            }
        }

        fun finish(): Seen? {
            worker.join(5_000)
            socket.close()
            return seen
        }
    }

    private val local = HttpWorkoutTransport(allowCleartext = true)

    private fun gpx(text: String = "<gpx><trk/></gpx>") = File.createTempFile("workout", ".gpx").apply {
        writeText(text)
        deleteOnExit()
    }

    @Test
    fun `status decides the outcome`() {
        assertEquals(UploadResult.OK, HttpWorkoutTransport.classify(200))
        assertEquals(UploadResult.WRONG_SETTINGS, HttpWorkoutTransport.classify(302))
        assertEquals(UploadResult.WRONG_SETTINGS, HttpWorkoutTransport.classify(401))
        assertEquals(UploadResult.WRONG_SETTINGS, HttpWorkoutTransport.classify(403))
        assertEquals(UploadResult.WRONG_SETTINGS, HttpWorkoutTransport.classify(404))
        assertEquals(UploadResult.TOO_BIG, HttpWorkoutTransport.classify(413))
        assertEquals(UploadResult.REJECTED, HttpWorkoutTransport.classify(400))
        assertEquals(UploadResult.RETRY, HttpWorkoutTransport.classify(408))
        assertEquals(UploadResult.RETRY, HttpWorkoutTransport.classify(429))
        assertEquals(UploadResult.RETRY, HttpWorkoutTransport.classify(500))
        assertEquals(UploadResult.RETRY, HttpWorkoutTransport.classify(503))
    }

    @Test
    fun `the address gets the workout's own parameters`() {
        assertEquals(
            "https://x/w?kind=workout&track=a-b&offset=480",
            HttpWorkoutTransport.target("https://x/w", "a-b", 480),
        )
        assertEquals(
            "https://x/w?k=1&kind=workout&track=a-b",
            HttpWorkoutTransport.target("https://x/w?k=1", "a-b", null),
        )
    }

    @Test
    fun `plain http is refused unless a test allows it`() = runTest {
        assertEquals(
            UploadResult.WRONG_SETTINGS,
            HttpWorkoutTransport().upload("http://127.0.0.1:1/x", "t", "u", null, gpx()),
        )
    }

    @Test
    fun `posts the file gzipped with the token and the track id`() = runTest {
        val server = OneShotServer(200)
        val text = "<gpx><trk>" + "<trkpt/>".repeat(200) + "</trk></gpx>"
        val result = local.upload("http://127.0.0.1:${server.port}/w", "secret", "uuid-1", 480, gpx(text))
        val seen = server.finish()!!
        assertEquals(UploadResult.OK, result)
        assertTrue(seen.head.startsWith("POST /w?kind=workout&track=uuid-1&offset=480 "), seen.head)
        assertTrue(seen.head.contains("Authorization: Bearer secret"), seen.head)
        assertTrue(seen.head.contains("Content-Encoding: gzip"), seen.head)
        assertTrue(seen.head.contains("application/gpx+xml"), seen.head)
        val unzipped = GZIPInputStream(ByteArrayInputStream(seen.body)).readBytes().toString(Charsets.UTF_8)
        assertEquals(text, unzipped)
    }

    @Test
    fun `a refusal and a server error are told apart`() = runTest {
        val refused = OneShotServer(403)
        assertEquals(
            UploadResult.WRONG_SETTINGS,
            local.upload("http://127.0.0.1:${refused.port}/w", "t", "u", null, gpx()),
        )
        refused.finish()
        val broken = OneShotServer(500)
        assertEquals(
            UploadResult.RETRY,
            local.upload("http://127.0.0.1:${broken.port}/w", "t", "u", null, gpx()),
        )
        broken.finish()
    }

    @Test
    fun `no server means retry`() = runTest {
        val closed = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertEquals(UploadResult.RETRY, local.upload("http://127.0.0.1:$closed/w", "t", "u", null, gpx()))
    }
}
