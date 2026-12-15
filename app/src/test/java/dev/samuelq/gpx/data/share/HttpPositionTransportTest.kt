package dev.samuelq.gpx.data.share

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class HttpPositionTransportTest {

    /** One request's head and body, as the server saw them. */
    private class Seen(val head: String, val body: String)

    /** A one-shot local server that answers [status] with a `[]` body, like the real endpoint. */
    private class OneShotServer(private val status: Int, private val extraHeader: String = "") {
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
                    seen = Seen(head.toString(), String(body, Charsets.UTF_8))
                    val answer = "[]"
                    client.getOutputStream().apply {
                        write(
                            ("HTTP/1.1 $status X\r\n$extraHeader" + "Content-Length: ${answer.length}\r\n" +
                                "Connection: close\r\n\r\n$answer").toByteArray(),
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

    private val local = HttpPositionTransport(allowCleartext = true)

    @Test
    fun `status decides the outcome`() {
        assertEquals(SendResult.OK, HttpPositionTransport.classify(200))
        assertEquals(SendResult.OK, HttpPositionTransport.classify(204))
        assertEquals(SendResult.REJECTED, HttpPositionTransport.classify(400))
        assertEquals(SendResult.REJECTED, HttpPositionTransport.classify(403))
        assertEquals(SendResult.RETRY, HttpPositionTransport.classify(408))
        assertEquals(SendResult.RETRY, HttpPositionTransport.classify(429))
        assertEquals(SendResult.RETRY, HttpPositionTransport.classify(302))
        assertEquals(SendResult.RETRY, HttpPositionTransport.classify(500))
        assertEquals(SendResult.RETRY, HttpPositionTransport.classify(503))
    }

    @Test
    fun `plain http is refused unless a test allows it`() = runTest {
        assertEquals(SendResult.REJECTED, HttpPositionTransport().post("http://127.0.0.1:1/x", "t", "{}"))
    }

    @Test
    fun `posts the body with the token in a header`() = runTest {
        val server = OneShotServer(200)
        val result = local.post("http://127.0.0.1:${server.port}/live", "secret", """{"kind":"live"}""")
        val seen = server.finish()
        assertEquals(SendResult.OK, result)
        val head = seen!!.head
        assertTrue(head.startsWith("POST /live HTTP/1.1"), head)
        assertTrue(head.contains("Authorization: Bearer secret"), head)
        assertTrue(head.lowercase().contains("content-type: application/json; charset=utf-8"), head)
        assertEquals("""{"kind":"live"}""", seen.body)
    }

    @Test
    fun `no header is sent without a token`() = runTest {
        val server = OneShotServer(200)
        local.post("http://127.0.0.1:${server.port}/live", "", "{}")
        assertTrue(!server.finish()!!.head.lowercase().contains("authorization"))
    }

    @Test
    fun `a refusal is read from the status, not the body`() = runTest {
        val server = OneShotServer(403)
        assertEquals(SendResult.REJECTED, local.post("http://127.0.0.1:${server.port}/live", "x", "{}"))
        server.finish()
    }

    @Test
    fun `a redirect is not an accepted position`() = runTest {
        val server = OneShotServer(302, extraHeader = "Location: /login\r\n")
        assertEquals(SendResult.RETRY, local.post("http://127.0.0.1:${server.port}/live", "x", "{}"))
        server.finish()
    }

    @Test
    fun `nothing listening is a retry`() = runTest {
        val port = ServerSocket(0).use { it.localPort }
        assertEquals(SendResult.RETRY, local.post("http://127.0.0.1:$port/live", "x", "{}"))
    }
}
