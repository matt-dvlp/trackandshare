package dev.samuelq.gpx.data.upload

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One HTTPS POST of a finished workout's GPX, gzipped (a long workout is a lot of text and
 * servers commonly cap bodies near 1 MB). The token goes in a header, never the address.
 * [allowCleartext] is for tests against a local server only; the app always passes false.
 *
 * The request: `POST <url>?kind=workout&track=<uuid>&offset=<minutes east of UTC>`, `Authorization: Bearer`,
 * `Content-Type: application/gpx+xml`, `Content-Encoding: gzip`. The server answers 200 only once
 * the file is stored, so any other answer means it isn't there yet.
 */
class HttpWorkoutTransport(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val allowCleartext: Boolean = false,
) : WorkoutTransport {

    override suspend fun upload(
        url: String,
        token: String,
        trackUuid: String,
        offsetMinutes: Int?,
        file: File,
    ): UploadResult = withContext(io) {
        if (!url.startsWith("https://") && !(allowCleartext && url.startsWith("http://"))) {
            return@withContext UploadResult.WRONG_SETTINGS
        }
        var connection: HttpURLConnection? = null
        try {
            if (file.length() > MAX_RAW_BYTES) return@withContext UploadResult.TOO_BIG
            val body = gzip(file.readBytes())
            connection = (URL(target(url, trackUuid, offsetMinutes)).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MILLIS
                readTimeout = READ_TIMEOUT_MILLIS
                // A redirect is a login page or a moved address, not a stored workout.
                instanceFollowRedirects = false
                doOutput = true
                setFixedLengthStreamingMode(body.size)
                setRequestProperty("Content-Type", "application/gpx+xml")
                setRequestProperty("Content-Encoding", "gzip")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
            connection.outputStream.use { it.write(body) }
            val code = connection.responseCode
            drain(if (code >= 400) connection.errorStream else connection.inputStream)
            classify(code)
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            UploadResult.RETRY
        } catch (_: RuntimeException) {
            // An address the platform can't parse, or no permission yet.
            UploadResult.RETRY
        } finally {
            connection?.disconnect()
        }
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bytes.size / 4 + 64)
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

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
        private const val CONNECT_TIMEOUT_MILLIS = 15_000

        /** The server stores the file before it answers. */
        private const val READ_TIMEOUT_MILLIS = 60_000
        private const val MAX_DRAIN = 8 * 1024

        /** What the server takes after unzipping; bigger is refused before sending. */
        const val MAX_RAW_BYTES = 8L * 1024 * 1024

        /** [url] with the workout's own parameters added, keeping any it already has. */
        fun target(url: String, trackUuid: String, offsetMinutes: Int?): String {
            val separator = if ('?' in url) '&' else '?'
            val offset = offsetMinutes?.let { "&offset=$it" }.orEmpty()
            return "$url${separator}kind=workout&track=${URLEncoder.encode(trackUuid, "UTF-8")}$offset"
        }

        fun classify(code: Int): UploadResult = when {
            code in 200..299 -> UploadResult.OK
            // A login page or moved address, or a refused token or path: the settings need looking at.
            code in 300..399 || code == 401 || code == 403 || code == 404 || code == 405 -> UploadResult.WRONG_SETTINGS
            code == 413 -> UploadResult.TOO_BIG
            code == 408 || code == 429 -> UploadResult.RETRY
            code in 400..499 -> UploadResult.REJECTED
            else -> UploadResult.RETRY
        }
    }
}
