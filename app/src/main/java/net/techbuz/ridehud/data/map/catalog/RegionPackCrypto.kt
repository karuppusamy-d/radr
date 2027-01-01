package net.techbuz.ridehud.data.map.catalog

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

class ChecksumMismatchException(
    val filename: String,
    val expectedSha256: String,
    val actualSha256: String,
) : java.io.IOException("SHA-256 mismatch for $filename: expected $expectedSha256, got $actualSha256")

object RegionPackCrypto {
    private const val HASH_BUFFER_BYTES = 64 * 1024

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(HASH_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHexLower()
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHexLower()

    fun verifySha256(file: File, expectedHex: String): Boolean {
        if (!file.isFile) return false
        val actual = sha256Hex(file)
        return constantTimeEquals(actual, expectedHex.lowercase(Locale.US))
    }

    fun requireSha256(file: File, expectedHex: String, displayName: String = file.name) {
        val actual = sha256Hex(file)
        val normalizedExpected = expectedHex.lowercase(Locale.US)
        if (!constantTimeEquals(actual, normalizedExpected)) {
            throw ChecksumMismatchException(displayName, normalizedExpected, actual)
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }

    private fun ByteArray.toHexLower(): String {
        val chars = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
}
