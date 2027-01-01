package net.techbuz.ridehud.offline.valhalla.archive

import com.github.luben.zstd.ZstdOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ZstdDecompressorTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val payload: ByteArray = ByteArray(300_000).also { bytes ->
        val random = Random(42)
        // Half random, half repeating, so the frame spans several read buffers and still compresses.
        for (i in bytes.indices) bytes[i] = if (i % 2 == 0) random.nextInt(256).toByte() else (i % 251).toByte()
    }

    private fun zstd(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
        // The frame checksum makes corruption fail even inside raw blocks.
        ZstdOutputStream(out, 3).apply { setChecksum(true) }.use { it.write(bytes) }
    }.toByteArray()

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun compressedFile(bytes: ByteArray = payload, name: String = "payload.zst"): File =
        File(temp.root, name).apply { writeBytes(zstd(bytes)) }

    private fun File.partFiles(): List<String> = (listFiles() ?: emptyArray()).map { it.name }.filter { it.endsWith(".part") }

    private fun sqliteHeader(size: Int = 4096): ByteArray = ByteArray(size).also {
        "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII).copyInto(it)
    }

    // A minimal ustar header for one regular file, with the checksum computed the POSIX way.
    private fun tarArchive(name: String = "2/000/755/155.gph", body: ByteArray = ByteArray(700) { 7 }): ByteArray {
        val header = ByteArray(512)
        fun put(offset: Int, text: String) = text.toByteArray(Charsets.UTF_8).copyInto(header, offset)
        put(0, name)
        put(100, "0000644\u0000")
        put(108, "0000000\u0000")
        put(116, "0000000\u0000")
        put(124, "%011o\u0000".format(body.size))
        put(136, "%011o\u0000".format(1_700_000_000L))
        put(148, "        ")
        header[156] = '0'.code.toByte()
        put(257, "ustar\u0000")
        put(263, "00")
        val sum = header.sumOf { it.toInt() and 0xff }
        put(148, "%06o\u0000 ".format(sum))
        val padded = ((body.size + 511) / 512) * 512
        return header + body + ByteArray(padded - body.size) + ByteArray(1024)
    }

    private fun Result<*>.assertSuccess() {
        exceptionOrNull()?.let { throw AssertionError("expected success", it) }
    }

    @Test
    fun missingFrameKeepsPreviousFile() = runBlocking {
        val destination = temp.newFile("tiles.tar").apply { writeText("previous") }
        val result = ZstdDecompressor.decompressStream(ByteArrayInputStream(byteArrayOf()), destination)
        assertTrue(result.isFailure)
        assertEquals("previous", destination.readText())
        assertEquals(emptyList<String>(), temp.root.partFiles())
    }

    @Test
    fun decompressFileRoundTrips() = runBlocking {
        val destination = File(temp.root, "out/region/places.sqlite")
        val result = ZstdDecompressor.decompressFile(compressedFile(), destination)
        assertEquals(destination.absoluteFile, result.getOrThrow())
        assertArrayEquals(payload, destination.readBytes())
        assertEquals(emptyList<String>(), destination.parentFile!!.partFiles())
    }

    @Test
    fun decompressStreamRoundTripsAndLeavesStreamOpen() = runBlocking {
        var closed = false
        val input = object : InputStream() {
            private val delegate = ByteArrayInputStream(zstd(payload))

            override fun read(): Int = delegate.read()

            override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)

            override fun close() {
                closed = true
            }
        }
        val destination = File(temp.root, "stream.bin")
        ZstdDecompressor.decompressStream(input, destination).assertSuccess()
        assertArrayEquals(payload, destination.readBytes())
        assertFalse(closed)
        assertEquals(emptyList<String>(), temp.root.partFiles())
    }

    @Test
    fun emptyPayloadRoundTrips() = runBlocking {
        val destination = File(temp.root, "empty.bin")
        ZstdDecompressor.decompressFile(compressedFile(ByteArray(0)), destination).assertSuccess()
        assertEquals(0L, destination.length())
    }

    @Test
    fun replacesExistingDestinationAtomically() = runBlocking {
        val destination = File(temp.root, "tiles.tar").apply { writeText("old tiles") }
        ZstdDecompressor.decompressFile(compressedFile(), destination).assertSuccess()
        assertArrayEquals(payload, destination.readBytes())
        assertEquals(listOf("payload.zst", "tiles.tar"), temp.root.list()!!.sorted())
    }

    @Test
    fun matchingSha256Succeeds() = runBlocking {
        val destination = File(temp.root, "checked.bin")
        val expected = "  " + sha256(payload).uppercase() + "\n"
        ZstdDecompressor.decompressFile(compressedFile(), destination, expectedOutputSha256Hex = expected).assertSuccess()
        assertArrayEquals(payload, destination.readBytes())
    }

    @Test
    fun sha256MismatchKeepsPreviousFile() = runBlocking {
        val destination = File(temp.root, "checked.bin").apply { writeText("previous") }
        val result = ZstdDecompressor.decompressFile(compressedFile(), destination, expectedOutputSha256Hex = "0".repeat(64))
        val error = result.exceptionOrNull()
        assertTrue("got $error", error is ZstdDecompressionException)
        assertTrue(error!!.message!!.contains("SHA-256"))
        assertEquals("previous", destination.readText())
        assertEquals(emptyList<String>(), temp.root.partFiles())
    }

    @Test
    fun validatorSeesPartFileAndCanReject() = runBlocking {
        val destination = File(temp.root, "validated.bin").apply { writeText("previous") }
        var seen: File? = null
        val result = ZstdDecompressor.decompressFile(compressedFile(), destination, validate = { file ->
            seen = file
            assertArrayEquals(payload, file.readBytes())
            throw ZstdDecompressionException("rejected")
        })
        assertEquals("rejected", result.exceptionOrNull()?.message)
        assertTrue(seen!!.name.startsWith("validated.bin."))
        assertTrue(seen.name.endsWith(".part"))
        assertEquals(temp.root.absoluteFile, seen.absoluteFile.parentFile)
        assertFalse(seen.exists())
        assertEquals("previous", destination.readText())
    }

    @Test
    fun sqliteHeaderValidation() = runBlocking {
        val good = File(temp.root, "good.sqlite").apply { writeBytes(sqliteHeader()) }
        ZstdDecompressor.requireValidSqliteHeader(good)

        val short = File(temp.root, "short.sqlite").apply { writeBytes(sqliteHeader(99)) }
        val wrongMagic = File(temp.root, "wrong.sqlite").apply { writeBytes(ByteArray(4096) { 'x'.code.toByte() }) }
        for (bad in listOf(short, wrongMagic, File(temp.root, "missing.sqlite"), temp.newFolder("dir.sqlite"))) {
            assertThrows(bad.name, ZstdDecompressionException::class.java) { ZstdDecompressor.requireValidSqliteHeader(bad) }
        }

        val destination = File(temp.root, "places.sqlite").apply { writeText("previous") }
        ZstdDecompressor.decompressFile(compressedFile(sqliteHeader(8192)), destination, validate = ZstdDecompressor::requireValidSqliteHeader).assertSuccess()
        assertEquals(8192L, destination.length())

        val rejected = ZstdDecompressor.decompressFile(compressedFile(payload, "notsqlite.zst"), destination, validate = ZstdDecompressor::requireValidSqliteHeader)
        assertTrue(rejected.exceptionOrNull() is ZstdDecompressionException)
        assertEquals(8192L, destination.length())
        assertEquals(emptyList<String>(), temp.root.partFiles())
    }

    @Test
    fun tarHeaderValidation() = runBlocking {
        val archive = tarArchive()
        val good = File(temp.root, "good.tar").apply { writeBytes(archive) }
        ZstdDecompressor.requireValidTarHeader(good)

        val badChecksum = File(temp.root, "badsum.tar").apply { writeBytes(archive.copyOf().also { it[0] = 'X'.code.toByte() }) }
        val zeroed = File(temp.root, "zero.tar").apply { writeBytes(ByteArray(2048)) }
        val truncated = File(temp.root, "short.tar").apply { writeBytes(archive.copyOf(511)) }
        val noChecksum = File(temp.root, "nosum.tar").apply { writeBytes(archive.copyOf().also { it.fill(' '.code.toByte(), 148, 156) }) }
        for (bad in listOf(badChecksum, zeroed, truncated, noChecksum, File(temp.root, "missing.tar"))) {
            assertThrows(bad.name, ZstdDecompressionException::class.java) { ZstdDecompressor.requireValidTarHeader(bad) }
        }

        val destination = File(temp.root, "valhalla_tiles.tar").apply { writeText("previous") }
        ZstdDecompressor.decompressFile(compressedFile(archive, "tiles.tar.zst"), destination, validate = ZstdDecompressor::requireValidTarHeader).assertSuccess()
        assertArrayEquals(archive, destination.readBytes())

        val rejected = ZstdDecompressor.decompressFile(compressedFile(ByteArray(4096), "zero.tar.zst"), destination, validate = ZstdDecompressor::requireValidTarHeader)
        assertTrue(rejected.exceptionOrNull() is ZstdDecompressionException)
        assertArrayEquals(archive, destination.readBytes())
        assertEquals(emptyList<String>(), temp.root.partFiles())
    }

    @Test
    fun tarChecksumAcceptsSignedSum() {
        val archive = tarArchive(name = "caf\u00e9/tile.gph")
        val header = archive.copyOf(512)
        header.fill(' '.code.toByte(), 148, 156)
        val signed = header.sumOf { it.toInt() }
        "%06o\u0000 ".format(signed).toByteArray(Charsets.US_ASCII).copyInto(archive, 148)
        ZstdDecompressor.requireValidTarHeader(File(temp.root, "signed.tar").apply { writeBytes(archive) })
    }

    @Test
    fun corruptStreamFailsCleanly() = runBlocking {
        val compressed = zstd(payload)
        val corrupt = compressed.copyOf().also { bytes -> for (i in 20 until 200) bytes[i] = (bytes[i].toInt() xor 0x5a).toByte() }
        val destination = File(temp.root, "out.bin").apply { writeText("previous") }

        val garbled = ZstdDecompressor.decompressStream(ByteArrayInputStream(corrupt), destination).exceptionOrNull()
        assertTrue("got $garbled", garbled is java.io.IOException)

        val truncated = ZstdDecompressor.decompressStream(ByteArrayInputStream(compressed.copyOf(compressed.size / 2)), destination).exceptionOrNull()
        assertTrue("got $truncated", truncated is java.io.IOException)

        val notZstd = ZstdDecompressor.decompressStream(ByteArrayInputStream("plain text".toByteArray()), destination).exceptionOrNull()
        assertTrue("got $notZstd", notZstd is java.io.IOException)

        assertEquals("previous", destination.readText())
        assertEquals(emptyList<String>(), temp.root.partFiles())
    }

    @Test
    fun missingSourceFails() = runBlocking {
        val result = ZstdDecompressor.decompressFile(File(temp.root, "absent.zst"), File(temp.root, "out.bin"))
        assertTrue(result.exceptionOrNull() is ZstdDecompressionException)
        assertFalse(File(temp.root, "out.bin").exists())
    }

    @Test
    fun maxOutputBytesIsEnforced() = runBlocking {
        val destination = File(temp.root, "limited.bin")
        val tooBig = ZstdDecompressor.decompressFile(compressedFile(), destination, maxOutputBytes = payload.size - 1L)
        assertTrue(tooBig.exceptionOrNull() is ZstdDecompressionException)
        assertFalse(destination.exists())
        assertEquals(emptyList<String>(), temp.root.partFiles())

        ZstdDecompressor.decompressFile(compressedFile(), destination, maxOutputBytes = payload.size.toLong()).assertSuccess()
        assertEquals(payload.size.toLong(), destination.length())

        val invalid = ZstdDecompressor.decompressFile(compressedFile(), File(temp.root, "x.bin"), maxOutputBytes = 0)
        assertTrue(invalid.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun progressIsMonotonicAndEndsAtFileSize() = runBlocking {
        val reports = mutableListOf<Long>()
        val destination = File(temp.root, "progress.bin")
        ZstdDecompressor.decompressFile(compressedFile(), destination, onProgress = { reports += it }).assertSuccess()
        assertTrue(reports.size > 1)
        assertTrue(reports.zipWithNext().all { (a, b) -> b > a })
        assertEquals(destination.length(), reports.last())
    }

    @Test
    fun cancellationPropagatesAndCleansUp() = runBlocking {
        val firstChunk = CountDownLatch(1)
        val release = CountDownLatch(1)
        val destination = File(temp.root, "cancelled.bin").apply { writeText("previous") }
        val call = async(Dispatchers.Default) {
            ZstdDecompressor.decompressFile(compressedFile(), destination, onProgress = {
                firstChunk.countDown()
                release.await(10, TimeUnit.SECONDS)
            })
        }
        assertTrue(firstChunk.await(10, TimeUnit.SECONDS))
        call.cancel()
        release.countDown()
        try {
            call.await()
            fail("cancelled decompression returned a result")
        } catch (e: CancellationException) {
            assertTrue(call.isCancelled)
        }
        assertEquals("previous", destination.readText())
        assertEquals(emptyList<String>(), temp.root.partFiles())
    }
}
