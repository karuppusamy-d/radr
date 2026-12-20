package com.radr.app.data.map.download

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

// Downloads files into .part staging targets using HTTP Range resume while preserving partial bytes on cancellation.
class ResumableFileDownloader(
    private val httpClient: OkHttpClient = OkHttpClient(),
    private val bufferBytes: Int = DEFAULT_BUFFER_BYTES,
) {
    suspend fun downloadFile(
        url: String,
        partFile: File,
        expectedBytes: Long,
        extraHeaders: Map<String, String> = emptyMap(),
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Long = withContext(Dispatchers.IO) {
        partFile.parentFile?.mkdirs()
        var existingBytes = if (partFile.isFile) partFile.length() else 0L
        if (expectedBytes > 0L && existingBytes > expectedBytes) {
            partFile.delete()
            existingBytes = 0L
        }
        if (expectedBytes > 0L && existingBytes == expectedBytes) {
            onProgress(existingBytes, expectedBytes)
            return@withContext existingBytes
        }

        val firstAttempt = executeRangeRequest(
            url = url,
            partFile = partFile,
            resumeFrom = existingBytes,
            expectedBytes = expectedBytes,
            extraHeaders = extraHeaders,
            onProgress = onProgress,
        )
        if (firstAttempt != null) {
            return@withContext firstAttempt
        }

        // Server rejected our Range offset (HTTP 416) for a non-complete file; restart cleanly from byte 0 once.
        partFile.delete()
        executeRangeRequest(
            url = url,
            partFile = partFile,
            resumeFrom = 0L,
            expectedBytes = expectedBytes,
            extraHeaders = extraHeaders,
            onProgress = onProgress,
        ) ?: throw IOException("Server returned HTTP 416 even for byte 0 request")
    }

    private suspend fun executeRangeRequest(
        url: String,
        partFile: File,
        resumeFrom: Long,
        expectedBytes: Long,
        extraHeaders: Map<String, String>,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Long? {
        val target = url.toHttpUrl()
        require(target.isHttps || target.host in LOOPBACK_HOSTS) { "Pack downloads require HTTPS" }
        val requestBuilder = Request.Builder().url(target).get()
        extraHeaders.forEach { (key, value) ->
            require(!key.equals("Host", true) && !key.equals("Range", true)) { "Invalid grant header: $key" }
            if (key.isNotBlank() && value.isNotBlank()) {
                requestBuilder.header(key, value)
            }
        }
        if (resumeFrom > 0L) {
            requestBuilder.header("Range", "bytes=$resumeFrom-")
        }

        val call = httpClient.newCall(requestBuilder.build())
        call.execute().use { response ->
            currentCoroutineContext().ensureActive()
            val code = response.code
            if (code == 416 && resumeFrom > 0L) {
                val completeTotal = parseUnsatisfiedTotal(response.header("Content-Range"))
                if (completeTotal != null && completeTotal == resumeFrom) {
                    onProgress(resumeFrom, completeTotal)
                    return resumeFrom
                }
                return null
            }

            if (code != 200 && code != 206) {
                throw HttpDownloadException(
                    statusCode = code,
                    retryable = code in RETRYABLE_HTTP_CODES,
                    message = "Download failed with HTTP $code",
                )
            }

            if (code == 206 && !matchesContentRangeStart(response.header("Content-Range"), resumeFrom)) {
                throw IOException("Invalid Content-Range for offset $resumeFrom")
            }
            val append = code == 206 && resumeFrom > 0L
            val startOffset = if (append) resumeFrom else 0L
            val contentLength = response.body.contentLength()
            val resolvedTotal = when {
                expectedBytes > 0L -> expectedBytes
                contentLength > 0L -> startOffset + contentLength
                else -> -1L
            }

            var written = startOffset
            if (written > 0L) {
                onProgress(written, resolvedTotal)
            }

            val input = response.body.byteStream()
            FileOutputStream(partFile, append).use { out ->
                val buffer = ByteArray(bufferBytes)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    currentCoroutineContext().ensureActive()
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    written += read
                    onProgress(written, resolvedTotal)
                }
                out.flush()
                out.fd.sync()
            }
            return written
        }
    }

    internal fun matchesContentRangeStart(contentRange: String?, expectedStart: Long): Boolean {
        if (contentRange.isNullOrBlank()) return false
        val match = CONTENT_RANGE_REGEX.matchEntire(contentRange.trim()) ?: return false
        return match.groupValues[1].toLongOrNull() == expectedStart
    }

    internal fun parseUnsatisfiedTotal(contentRange: String?): Long? {
        if (contentRange.isNullOrBlank()) return null
        val match = CONTENT_RANGE_UNSATISFIED_REGEX.matchEntire(contentRange.trim()) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    companion object {
        private const val DEFAULT_BUFFER_BYTES = 64 * 1024
        private val LOOPBACK_HOSTS = setOf("127.0.0.1", "::1", "localhost")
        private val RETRYABLE_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504)
        private val CONTENT_RANGE_REGEX = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)
        private val CONTENT_RANGE_UNSATISFIED_REGEX = Regex("^bytes\\s+\\*/(\\d+)$", RegexOption.IGNORE_CASE)
    }
}
