package net.techbuz.ridehud.data.map.pmtiles

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

class PmtilesFormatException(message: String) : IOException(message)

data class PmtilesHeader(
    val specVersion: Int,
    val rootDirectoryOffset: Long,
    val rootDirectoryLength: Long,
    val metadataOffset: Long,
    val metadataLength: Long,
    val leafDirectoryOffset: Long,
    val leafDirectoryLength: Long,
    val tileDataOffset: Long,
    val tileDataLength: Long,
    val addressedTilesCount: Long,
    val tileEntriesCount: Long,
    val tileContentsCount: Long,
    val clustered: Boolean,
    val internalCompression: Int,
    val tileCompression: Int,
    val tileType: Int,
    val minZoom: Int,
    val maxZoom: Int,
    val minLongitude: Double,
    val minLatitude: Double,
    val maxLongitude: Double,
    val maxLatitude: Double,
    val centerZoom: Int,
    val centerLongitude: Double,
    val centerLatitude: Double,
) {
    // Some writers leave bounds zeroed; callers should skip bounds checks when this is false.
    val hasBounds: Boolean
        get() = maxLongitude > minLongitude && maxLatitude > minLatitude

    companion object {
        const val COMPRESSION_UNKNOWN = 0
        const val COMPRESSION_NONE = 1
        const val COMPRESSION_GZIP = 2
        const val COMPRESSION_BROTLI = 3
        const val COMPRESSION_ZSTD = 4

        const val TILE_TYPE_UNKNOWN = 0
        const val TILE_TYPE_MVT = 1
    }
}

data class TileCoord(val z: Int, val x: Int, val y: Int)

// Minimal PMTiles v3 reader: no MapLibre, safe to use from a background service with the screen off.
class PmtilesArchive(file: File) : Closeable {

    private val raf = RandomAccessFile(file, "r")
    private val lock = Any()
    private val fileLength: Long
    val header: PmtilesHeader

    private var rootDirectory: Directory? = null
    private var rootDirectoryFailed = false
    private val leafCache = lruMap<Long, Directory>(LEAF_CACHE_SIZE)
    private val tileCache = lruMap<Long, ByteArray>(TILE_CACHE_SIZE)
    private var closed = false

    init {
        val parsed = try {
            val length = raf.length()
            if (length < HEADER_BYTES) throw PmtilesFormatException("File too small for a PMTiles header")
            val bytes = ByteArray(HEADER_BYTES)
            raf.seek(0)
            raf.readFully(bytes)
            length to parseHeader(bytes)
        } catch (t: Throwable) {
            raf.close()
            throw t
        }
        fileLength = parsed.first
        header = parsed.second
    }

    // Returns the decompressed tile, or null when it is absent, unsupported, or unreadable.
    fun readTile(z: Int, x: Int, y: Int): ByteArray? {
        if (z < 0 || z > MAX_ZOOM) return null
        val n = 1L shl z
        if (x < 0 || y < 0 || x >= n || y >= n) return null
        if (z < header.minZoom || z > header.maxZoom) return null
        val tileId = zxyToTileId(z, x, y)
        return synchronized(lock) {
            if (closed) return@synchronized null
            try {
                findTileLocked(tileId)
            } catch (e: IOException) {
                null
            } catch (e: RuntimeException) {
                null
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            leafCache.clear()
            tileCache.clear()
            rootDirectory = null
            raf.close()
        }
    }

    private fun findTileLocked(tileId: Long): ByteArray? {
        var directory = rootDirectoryLocked() ?: return null
        repeat(MAX_DIRECTORY_DEPTH) {
            val index = directory.find(tileId)
            if (index < 0) return null
            val offset = directory.offsets[index]
            val length = directory.lengths[index]
            if (directory.runLengths[index] > 0) {
                return readTileDataLocked(header.tileDataOffset + offset, length)
            }
            val leafOffset = header.leafDirectoryOffset + offset
            directory = leafCache[leafOffset] ?: (readDirectoryLocked(leafOffset, length) ?: return null).also {
                leafCache[leafOffset] = it
            }
        }
        return null
    }

    private fun rootDirectoryLocked(): Directory? {
        rootDirectory?.let { return it }
        if (rootDirectoryFailed) return null
        val dir = readDirectoryLocked(header.rootDirectoryOffset, header.rootDirectoryLength)
        if (dir == null) rootDirectoryFailed = true else rootDirectory = dir
        return dir
    }

    private fun readDirectoryLocked(offset: Long, length: Long): Directory? {
        val raw = readBytesLocked(offset, length, MAX_DIRECTORY_BYTES) ?: return null
        val bytes = decompress(raw, header.internalCompression, MAX_DIRECTORY_BYTES) ?: return null
        return Directory.parse(bytes)
    }

    private fun readTileDataLocked(offset: Long, length: Long): ByteArray? {
        tileCache[offset]?.let { return it }
        val raw = readBytesLocked(offset, length, MAX_TILE_BYTES) ?: return null
        val bytes = decompress(raw, header.tileCompression, MAX_TILE_BYTES) ?: return null
        tileCache[offset] = bytes
        return bytes
    }

    private fun readBytesLocked(offset: Long, length: Long, limit: Int): ByteArray? {
        if (offset < 0 || length <= 0 || length > limit || offset > fileLength - length) return null
        val out = ByteArray(length.toInt())
        raf.seek(offset)
        raf.readFully(out)
        return out
    }

    private class Directory(
        val tileIds: LongArray,
        val runLengths: LongArray,
        val lengths: LongArray,
        val offsets: LongArray,
    ) {
        // Binary search per the PMTiles v3 reference: a run covers [tileId, tileId + runLength), 0 means leaf.
        fun find(tileId: Long): Int {
            var lo = 0
            var hi = tileIds.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val cmp = tileId.compareTo(tileIds[mid])
                when {
                    cmp > 0 -> lo = mid + 1
                    cmp < 0 -> hi = mid - 1
                    else -> return mid
                }
            }
            if (hi >= 0) {
                if (runLengths[hi] == 0L) return hi
                if (tileId - tileIds[hi] < runLengths[hi]) return hi
            }
            return -1
        }

        companion object {
            fun parse(bytes: ByteArray): Directory? {
                val reader = VarintReader(bytes)
                val count = reader.next() ?: return null
                // Each entry needs at least four varint bytes, which bounds hostile counts.
                if (count < 0 || count > bytes.size / 4 + 1) return null
                val n = count.toInt()
                val tileIds = LongArray(n)
                val runLengths = LongArray(n)
                val lengths = LongArray(n)
                val offsets = LongArray(n)
                var lastId = 0L
                for (i in 0 until n) {
                    lastId += reader.next() ?: return null
                    tileIds[i] = lastId
                }
                for (i in 0 until n) runLengths[i] = reader.next() ?: return null
                for (i in 0 until n) lengths[i] = reader.next() ?: return null
                for (i in 0 until n) {
                    val raw = reader.next() ?: return null
                    offsets[i] = if (raw == 0L && i > 0) offsets[i - 1] + lengths[i - 1] else raw - 1
                }
                return Directory(tileIds, runLengths, lengths, offsets)
            }
        }
    }

    private class VarintReader(private val bytes: ByteArray) {
        private var pos = 0

        fun next(): Long? {
            var result = 0L
            var shift = 0
            while (pos < bytes.size && shift < 64) {
                val b = bytes[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
            return null
        }
    }

    companion object {
        const val HEADER_BYTES = 127
        const val MAX_ZOOM = 26
        private const val MAX_DIRECTORY_DEPTH = 4
        private const val LEAF_CACHE_SIZE = 8
        private const val TILE_CACHE_SIZE = 24
        private const val MAX_DIRECTORY_BYTES = 16 * 1024 * 1024
        private const val MAX_TILE_BYTES = 16 * 1024 * 1024
        private val MAGIC = "PMTiles".encodeToByteArray()

        fun parseHeader(bytes: ByteArray): PmtilesHeader {
            if (bytes.size < HEADER_BYTES) throw PmtilesFormatException("Header shorter than $HEADER_BYTES bytes")
            for (i in MAGIC.indices) {
                if (bytes[i] != MAGIC[i]) throw PmtilesFormatException("Missing PMTiles magic")
            }
            val version = bytes[7].toInt() and 0xFF
            if (version != 3) throw PmtilesFormatException("Unsupported PMTiles version $version")
            val buf = ByteBuffer.wrap(bytes, 0, HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            fun u8(at: Int) = bytes[at].toInt() and 0xFF
            fun e7(at: Int) = buf.getInt(at) / 10_000_000.0
            return PmtilesHeader(
                specVersion = version,
                rootDirectoryOffset = buf.getLong(8),
                rootDirectoryLength = buf.getLong(16),
                metadataOffset = buf.getLong(24),
                metadataLength = buf.getLong(32),
                leafDirectoryOffset = buf.getLong(40),
                leafDirectoryLength = buf.getLong(48),
                tileDataOffset = buf.getLong(56),
                tileDataLength = buf.getLong(64),
                addressedTilesCount = buf.getLong(72),
                tileEntriesCount = buf.getLong(80),
                tileContentsCount = buf.getLong(88),
                clustered = u8(96) == 1,
                internalCompression = u8(97),
                tileCompression = u8(98),
                tileType = u8(99),
                minZoom = u8(100),
                maxZoom = u8(101),
                minLongitude = e7(102),
                minLatitude = e7(106),
                maxLongitude = e7(110),
                maxLatitude = e7(114),
                centerZoom = u8(118),
                centerLongitude = e7(119),
                centerLatitude = e7(123),
            )
        }

        // Hilbert-curve tile id exactly as in the PMTiles v3 reference implementation.
        fun zxyToTileId(z: Int, x: Int, y: Int): Long {
            require(z in 0..MAX_ZOOM) { "Zoom $z out of range" }
            val n = 1L shl z
            require(x in 0 until n && y in 0 until n) { "Tile $x/$y outside zoom $z" }
            var acc = 0L
            for (i in 0 until z) acc += 1L shl (2 * i)
            var tx = x.toLong()
            var ty = y.toLong()
            var d = 0L
            var s = n / 2
            while (s > 0) {
                val rx = if (tx and s > 0) 1L else 0L
                val ry = if (ty and s > 0) 1L else 0L
                d += s * s * ((3 * rx) xor ry)
                if (ry == 0L) {
                    if (rx == 1L) {
                        tx = s - 1 - tx
                        ty = s - 1 - ty
                    }
                    val t = tx
                    tx = ty
                    ty = t
                }
                s /= 2
            }
            return acc + d
        }

        fun tileIdToZxy(tileId: Long): TileCoord {
            require(tileId >= 0) { "Negative tile id" }
            var acc = 0L
            for (z in 0..MAX_ZOOM) {
                val numTiles = 1L shl (2 * z)
                if (acc + numTiles > tileId) return idOnLevel(z, tileId - acc)
                acc += numTiles
            }
            throw IllegalArgumentException("Tile id $tileId exceeds zoom $MAX_ZOOM")
        }

        private fun idOnLevel(z: Int, pos: Long): TileCoord {
            val n = 1L shl z
            var t = pos
            var x = 0L
            var y = 0L
            var s = 1L
            while (s < n) {
                val rx = 1L and (t / 2)
                val ry = 1L and (t xor rx)
                if (ry == 0L) {
                    if (rx == 1L) {
                        x = s - 1 - x
                        y = s - 1 - y
                    }
                    val tmp = x
                    x = y
                    y = tmp
                }
                x += s * rx
                y += s * ry
                t /= 4
                s *= 2
            }
            return TileCoord(z, x.toInt(), y.toInt())
        }

        // Null for brotli/zstd so callers fail open instead of crashing on an exotic archive.
        fun decompress(data: ByteArray, compression: Int, limit: Int): ByteArray? = when (compression) {
            PmtilesHeader.COMPRESSION_NONE -> data
            PmtilesHeader.COMPRESSION_GZIP -> gunzip(data, limit)
            PmtilesHeader.COMPRESSION_UNKNOWN -> if (isGzip(data)) gunzip(data, limit) else data
            else -> null
        }

        private fun isGzip(data: ByteArray): Boolean =
            data.size >= 2 && data[0] == 0x1F.toByte() && data[1] == 0x8B.toByte()

        private fun gunzip(data: ByteArray, limit: Int): ByteArray? = try {
            GZIPInputStream(ByteArrayInputStream(data)).use { input ->
                val out = ByteArrayOutputStream(data.size * 4)
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > limit) return null
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            }
        } catch (e: IOException) {
            null
        }

        private fun <K, V> lruMap(capacity: Int): LinkedHashMap<K, V> =
            object : LinkedHashMap<K, V>(capacity + 1, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > capacity
            }
    }
}
