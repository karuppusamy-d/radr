package net.techbuz.ridehud.offline.valhalla.archive

import com.github.luben.zstd.ZstdInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale

class ZstdDecompressionException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Unpacks region downloads (`.tar.zst`, `.sqlite.zst`) into place. Output goes to a sibling `.part` file that is synced, checked and only then renamed over [destination], so a crash or a bad download never replaces a working file.
 */
object ZstdDecompressor {
    const val DEFAULT_BUFFER_BYTES: Int = 64 * 1024
    const val DEFAULT_MAX_OUTPUT_BYTES: Long = 4L * 1024L * 1024L * 1024L

    private const val SQLITE_HEADER_BYTES = 100
    private const val TAR_BLOCK_BYTES = 512
    private const val TAR_CHECKSUM_OFFSET = 148
    private const val TAR_CHECKSUM_LENGTH = 8
    private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    suspend fun decompressFile(
        source: File,
        destination: File,
        expectedOutputSha256Hex: String? = null,
        maxOutputBytes: Long = DEFAULT_MAX_OUTPUT_BYTES,
        validate: (File) -> Unit = {},
        onProgress: ((bytesWritten: Long) -> Unit)? = null,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): Result<File> = withContext(dispatcher) {
        catching {
            if (!source.isFile) throw ZstdDecompressionException("Compressed file not found at ${source.absolutePath}")
            FileInputStream(source).use { input ->
                decompressInto(input, destination, expectedOutputSha256Hex, maxOutputBytes, validate, onProgress)
            }
        }
    }

    /** Decompresses [input] without closing it. */
    suspend fun decompressStream(
        input: InputStream,
        destination: File,
        expectedOutputSha256Hex: String? = null,
        maxOutputBytes: Long = DEFAULT_MAX_OUTPUT_BYTES,
        validate: (File) -> Unit = {},
        onProgress: ((bytesWritten: Long) -> Unit)? = null,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): Result<File> = withContext(dispatcher) {
        catching { decompressInto(input, destination, expectedOutputSha256Hex, maxOutputBytes, validate, onProgress) }
    }

    fun requireValidSqliteHeader(file: File) {
        if (!file.isFile) throw ZstdDecompressionException("SQLite file not found at ${file.absolutePath}")
        if (file.length() < SQLITE_HEADER_BYTES) throw ZstdDecompressionException("${file.name} is too short to be a SQLite database")
        val magic = readHead(file, SQLITE_MAGIC.size)
        if (!magic.contentEquals(SQLITE_MAGIC)) throw ZstdDecompressionException("${file.name} is not a SQLite database")
    }

    fun requireValidTarHeader(file: File) {
        if (!file.isFile) throw ZstdDecompressionException("Tar file not found at ${file.absolutePath}")
        if (file.length() < TAR_BLOCK_BYTES) throw ZstdDecompressionException("${file.name} is too short to be a tar archive")
        val header = readHead(file, TAR_BLOCK_BYTES)
        if (header.all { it == 0.toByte() }) throw ZstdDecompressionException("${file.name} starts with an empty tar block")
        val stored = parseOctal(header, TAR_CHECKSUM_OFFSET, TAR_CHECKSUM_LENGTH)
            ?: throw ZstdDecompressionException("${file.name} has no valid tar header checksum")
        var unsigned = 0L
        var signed = 0L
        for (i in 0 until TAR_BLOCK_BYTES) {
            val inChecksum = i >= TAR_CHECKSUM_OFFSET && i < TAR_CHECKSUM_OFFSET + TAR_CHECKSUM_LENGTH
            val byte = if (inChecksum) ' '.code.toByte() else header[i]
            unsigned += byte.toInt() and 0xff
            signed += byte.toInt()
        }
        // Some historic tar writers summed signed bytes; POSIX and GNU tar accept either.
        if (stored != unsigned && stored != signed) throw ZstdDecompressionException("${file.name} has a corrupt tar header checksum")
    }

    private suspend fun decompressInto(
        input: InputStream,
        destination: File,
        expectedOutputSha256Hex: String?,
        maxOutputBytes: Long,
        validate: (File) -> Unit,
        onProgress: ((Long) -> Unit)?,
    ): File {
        require(maxOutputBytes > 0) { "maxOutputBytes must be positive, was $maxOutputBytes" }
        val target = destination.absoluteFile
        val parentDir = target.parentFile ?: throw ZstdDecompressionException("No parent directory for ${target.path}")
        if (!parentDir.isDirectory && !parentDir.mkdirs() && !parentDir.isDirectory) {
            throw ZstdDecompressionException("Could not create ${parentDir.absolutePath}")
        }
        val expectedSha256 = expectedOutputSha256Hex?.trim()?.lowercase(Locale.ROOT)
        val digest = expectedSha256?.let { MessageDigest.getInstance("SHA-256") }
        // Same directory as the destination, so the final rename stays on one filesystem and is atomic.
        val partFile = File.createTempFile("${target.name}.", ".part", parentDir)
        try {
            var written = 0L
            FileOutputStream(partFile).use { out ->
                // The decoder accepts immediate EOF. A valid empty payload still has a frame header.
                val source = PushbackInputStream(NonClosingInputStream(input))
                val first = source.read()
                if (first < 0) throw ZstdDecompressionException("Missing Zstandard frame")
                source.unread(first)
                // continuous = false (the default) makes a truncated frame fail instead of looking like a short file.
                ZstdInputStream(source).use { zstd ->
                    val buffer = ByteArray(DEFAULT_BUFFER_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = zstd.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        if (written + read > maxOutputBytes) {
                            throw ZstdDecompressionException("Decompressed output exceeds the $maxOutputBytes byte limit")
                        }
                        out.write(buffer, 0, read)
                        digest?.update(buffer, 0, read)
                        written += read
                        onProgress?.invoke(written)
                    }
                }
                out.flush()
                out.fd.sync()
            }
            if (digest != null) {
                val actual = digest.digest().toHex()
                if (actual != expectedSha256) throw ZstdDecompressionException("SHA-256 mismatch for ${target.name}: expected $expectedSha256, got $actual")
            }
            validate(partFile)
            currentCoroutineContext().ensureActive()
            // POSIX rename replaces an existing destination atomically; on failure the old file is left untouched.
            if (!partFile.renameTo(target)) throw ZstdDecompressionException("Could not move ${partFile.name} to ${target.absolutePath}")
            return target
        } finally {
            if (partFile.exists()) partFile.delete()
        }
    }

    private inline fun catching(block: () -> File): Result<File> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Result.failure(e)
    } catch (e: RuntimeException) {
        Result.failure(e)
    }

    private fun readHead(file: File, size: Int): ByteArray {
        val bytes = ByteArray(size)
        RandomAccessFile(file, "r").use { it.readFully(bytes) }
        return bytes
    }

    // Octal digits padded with spaces or NULs, as tar writes numeric fields.
    private fun parseOctal(bytes: ByteArray, offset: Int, length: Int): Long? {
        var value = 0L
        var digits = 0
        var index = offset
        val end = offset + length
        while (index < end && bytes[index] == ' '.code.toByte()) index++
        while (index < end) {
            val c = bytes[index].toInt()
            if (c < '0'.code || c > '7'.code) break
            value = value * 8 + (c - '0'.code)
            digits++
            index++
        }
        if (digits == 0) return null
        while (index < end) {
            val c = bytes[index].toInt()
            if (c != 0 && c != ' '.code) return null
            index++
        }
        return value
    }

    private fun ByteArray.toHex(): String {
        val chars = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xff
            chars[i * 2] = HEX[v ushr 4]
            chars[i * 2 + 1] = HEX[v and 0x0f]
        }
        return String(chars)
    }

    private val HEX = "0123456789abcdef".toCharArray()

    // ZstdInputStream closes its source; decompressStream leaves the caller's stream open.
    private class NonClosingInputStream(input: InputStream) : java.io.FilterInputStream(input) {
        override fun close() = Unit
    }
}
