package dev.samuelq.gpx.data.share

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A plain HTTPS POST with the platform's own client, so there is no library to bring in a
 * permission. The token goes in a header, never the address, and nothing here logs either.
 * [allowCleartext] is for tests against a local server only; the app always passes false.
 */
class HttpPositionTransport(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val allowCleartext: Boolean = false,
) : PositionTransport {

    override suspend fun post(url: String, token: String, body: String): SendResult = withContext(io) {
        if (!url.startsWith("https://") && !(allowCleartext && url.startsWith("http://"))) {
            return@withContext SendResult.REJECTED
        }
        var connection: HttpURLConnection? = null
        try {
            val bytes = body.toByteArray(Charsets.UTF_8)
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = TIMEOUT_MILLIS
                readTimeout = TIMEOUT_MILLIS
                // A redirect is a login page or a moved address, not an accepted position.
                instanceFollowRedirects = false
                doOutput = true
                setFixedLengthStreamingMode(bytes.size)
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            drain(if (code >= 400) connection.errorStream else connection.inputStream)
            classify(code)
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            SendResult.RETRY
        } catch (_: RuntimeException) {
            // Includes a missing permission and an address the platform can't parse.
            SendResult.RETRY
        } finally {
            connection?.disconnect()
        }
    }

    /** Reads a little of the answer so the connection ends cleanly; the status is what counts. */
    private fun drain(stream: InputStream?) {
        try {
            stream?.use {
                val buffer = ByteArray(1024)
                var total = 0
                while (total < MAX_DRAIN) {
                    val n = it.read(buffer)
                    if (n < 0) break
                    total += n
                }
            }
        } catch (_: IOException) {
        }
    }

    companion object {
        private const val TIMEOUT_MILLIS = 15_000
        private const val MAX_DRAIN = 8 * 1024

        /** Only the status decides: some endpoints answer `[]` even when they refuse. */
        fun classify(code: Int): SendResult = when {
            code in 200..299 -> SendResult.OK
            code == 408 || code == 429 -> SendResult.RETRY
            code in 400..499 -> SendResult.REJECTED
            else -> SendResult.RETRY
        }
    }
}
