package net.techbuz.ridehud.data.map

import net.techbuz.ridehud.data.map.pmtiles.PmtilesArchive
import net.techbuz.ridehud.data.map.pmtiles.PmtilesHeader
import net.techbuz.ridehud.data.map.pmtiles.TileCoord
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan

internal class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun varint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    fun tag(field: Int, wireType: Int) = varint(((field shl 3) or wireType).toLong())

    fun uint(field: Int, value: Long) {
        tag(field, 0)
        varint(value)
    }

    fun bytes(field: Int, value: ByteArray) {
        tag(field, 2)
        varint(value.size.toLong())
        out.write(value)
    }

    fun string(field: Int, value: String) = bytes(field, value.encodeToByteArray())

    fun packed(field: Int, values: IntArray) {
        val inner = ProtoWriter()
        values.forEach { inner.varint(it.toLong() and 0xFFFFFFFFL) }
        bytes(field, inner.toByteArray())
    }

    fun fixed32(field: Int, bits: Int) {
        tag(field, 5)
        for (i in 0 until 4) out.write((bits ushr (8 * i)) and 0xFF)
    }

    fun fixed64(field: Int, bits: Long) {
        tag(field, 1)
        for (i in 0 until 8) out.write(((bits ushr (8 * i)) and 0xFF).toInt())
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

internal object MvtGeometry {
    private fun command(id: Int, count: Int) = (id and 0x7) or (count shl 3)

    private fun zigzag(n: Int) = (n shl 1) xor (n shr 31)

    fun lineString(vararg points: Pair<Int, Int>): IntArray = encode(listOf(points.toList()), close = false)

    // Rings are given without a repeated closing vertex; ClosePath closes them.
    fun polygon(vararg rings: List<Pair<Int, Int>>): IntArray = encode(rings.toList(), close = true)

    fun point(x: Int, y: Int): IntArray = intArrayOf(command(1, 1), zigzag(x), zigzag(y))

    private fun encode(parts: List<List<Pair<Int, Int>>>, close: Boolean): IntArray {
        val out = ArrayList<Int>()
        var cx = 0
        var cy = 0
        for (part in parts) {
            out.add(command(1, 1))
            out.add(zigzag(part[0].first - cx))
            out.add(zigzag(part[0].second - cy))
            cx = part[0].first
            cy = part[0].second
            out.add(command(2, part.size - 1))
            for (p in part.drop(1)) {
                out.add(zigzag(p.first - cx))
                out.add(zigzag(p.second - cy))
                cx = p.first
                cy = p.second
            }
            if (close) out.add(command(7, 1))
        }
        return out.toIntArray()
    }
}

internal class MvtTestFeature(val type: Int, val geometry: IntArray, val properties: Map<String, Any>)

internal class MvtTestLayer(val name: String, val extent: Int = 4096) {
    val features = ArrayList<MvtTestFeature>()

    fun line(properties: Map<String, Any>, vararg points: Pair<Int, Int>) {
        features.add(MvtTestFeature(2, MvtGeometry.lineString(*points), properties))
    }

    fun polygon(properties: Map<String, Any>, vararg rings: List<Pair<Int, Int>>) {
        features.add(MvtTestFeature(3, MvtGeometry.polygon(*rings), properties))
    }

    fun point(properties: Map<String, Any>, x: Int, y: Int) {
        features.add(MvtTestFeature(1, MvtGeometry.point(x, y), properties))
    }

    fun encode(): ByteArray {
        val keys = LinkedHashMap<String, Int>()
        val values = LinkedHashMap<Any, Int>()
        val w = ProtoWriter()
        w.uint(15, 2)
        w.string(1, name)
        for (f in features) {
            val tags = ArrayList<Int>()
            for ((k, v) in f.properties) {
                tags.add(keys.getOrPut(k) { keys.size })
                tags.add(values.getOrPut(v) { values.size })
            }
            val fw = ProtoWriter()
            if (tags.isNotEmpty()) fw.packed(2, tags.toIntArray())
            fw.uint(3, f.type.toLong())
            fw.packed(4, f.geometry)
            w.bytes(2, fw.toByteArray())
        }
        keys.keys.forEach { w.string(3, it) }
        for (v in values.keys) {
            val vw = ProtoWriter()
            when (v) {
                is String -> vw.string(1, v)
                is Float -> vw.fixed32(2, v.toRawBits())
                is Double -> vw.fixed64(3, v.toRawBits())
                is Int -> vw.uint(4, v.toLong())
                is Long -> vw.uint(4, v)
                is Boolean -> vw.uint(7, if (v) 1 else 0)
                else -> error("Unsupported value $v")
            }
            w.bytes(4, vw.toByteArray())
        }
        w.uint(5, extent.toLong())
        return w.toByteArray()
    }
}

internal fun mvtTile(vararg layers: MvtTestLayer): ByteArray {
    val w = ProtoWriter()
    layers.forEach { w.bytes(3, it.encode()) }
    return w.toByteArray()
}

internal fun gzip(bytes: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(bytes) }
    return out.toByteArray()
}

internal object WebMercator {
    fun tileX(lon: Double, z: Int): Double = (lon + 180.0) / 360.0 * (1 shl z)

    fun tileY(lat: Double, z: Int): Double {
        val rad = lat * PI / 180.0
        return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * (1 shl z)
    }

    fun lon(tileX: Double, z: Int): Double = tileX / (1 shl z) * 360.0 - 180.0

    fun lat(tileY: Double, z: Int): Double = atan(sinh(PI * (1.0 - 2.0 * tileY / (1 shl z)))) * 180.0 / PI
}

// Writes a spec-shaped PMTiles v3 archive: header, gzip root (and optional leaf) directory, gzip metadata, tiles.
internal object PmtilesTestWriter {

    class Run(val coord: TileCoord, val bytes: ByteArray, val runLength: Int = 1)

    private class Entry(val tileId: Long, val offset: Long, val length: Long, val runLength: Long)

    fun write(
        file: File,
        runs: List<Run>,
        minZoom: Int,
        maxZoom: Int,
        bounds: DoubleArray,
        useLeafDirectory: Boolean = false,
        tileCompression: Int = PmtilesHeader.COMPRESSION_GZIP,
    ) {
        val sorted = runs.sortedBy { PmtilesArchive.zxyToTileId(it.coord.z, it.coord.x, it.coord.y) }
        val tileData = ByteArrayOutputStream()
        val entries = ArrayList<Entry>()
        for (run in sorted) {
            val stored = if (tileCompression == PmtilesHeader.COMPRESSION_GZIP) gzip(run.bytes) else run.bytes
            val id = PmtilesArchive.zxyToTileId(run.coord.z, run.coord.x, run.coord.y)
            entries.add(Entry(id, tileData.size().toLong(), stored.size.toLong(), run.runLength.toLong()))
            tileData.write(stored)
        }
        val leafBytes: ByteArray
        val rootBytes: ByteArray
        if (useLeafDirectory) {
            leafBytes = gzip(serializeDirectory(entries))
            rootBytes = gzip(serializeDirectory(listOf(Entry(entries.first().tileId, 0, leafBytes.size.toLong(), 0))))
        } else {
            leafBytes = ByteArray(0)
            rootBytes = gzip(serializeDirectory(entries))
        }
        val metadata = gzip("{}".encodeToByteArray())
        val rootOffset = PmtilesArchive.HEADER_BYTES.toLong()
        val metadataOffset = rootOffset + rootBytes.size
        val leafOffset = metadataOffset + metadata.size
        val tileOffset = leafOffset + leafBytes.size
        val tiles = tileData.toByteArray()

        val header = ByteBuffer.allocate(PmtilesArchive.HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        header.put("PMTiles".encodeToByteArray())
        header.put(3.toByte())
        header.putLong(rootOffset).putLong(rootBytes.size.toLong())
        header.putLong(metadataOffset).putLong(metadata.size.toLong())
        header.putLong(leafOffset).putLong(leafBytes.size.toLong())
        header.putLong(tileOffset).putLong(tiles.size.toLong())
        header.putLong(entries.sumOf { it.runLength }).putLong(entries.size.toLong()).putLong(entries.size.toLong())
        header.put(1.toByte())
        header.put(PmtilesHeader.COMPRESSION_GZIP.toByte())
        header.put(tileCompression.toByte())
        header.put(PmtilesHeader.TILE_TYPE_MVT.toByte())
        header.put(minZoom.toByte())
        header.put(maxZoom.toByte())
        header.putInt(e7(bounds[0])).putInt(e7(bounds[1])).putInt(e7(bounds[2])).putInt(e7(bounds[3]))
        header.put(maxZoom.toByte())
        header.putInt(e7((bounds[0] + bounds[2]) / 2)).putInt(e7((bounds[1] + bounds[3]) / 2))

        file.outputStream().use { out ->
            out.write(header.array())
            out.write(rootBytes)
            out.write(metadata)
            out.write(leafBytes)
            out.write(tiles)
        }
    }

    // Tile bounds as [minLon, minLat, maxLon, maxLat].
    fun tileBounds(coord: TileCoord): DoubleArray = doubleArrayOf(
        WebMercator.lon(coord.x.toDouble(), coord.z),
        WebMercator.lat(coord.y + 1.0, coord.z),
        WebMercator.lon(coord.x + 1.0, coord.z),
        WebMercator.lat(coord.y.toDouble(), coord.z),
    )

    private fun e7(v: Double): Int = (v * 10_000_000.0).roundToInt()

    private fun serializeDirectory(entries: List<Entry>): ByteArray {
        val w = ProtoWriter()
        w.varint(entries.size.toLong())
        var last = 0L
        for (e in entries) {
            w.varint(e.tileId - last)
            last = e.tileId
        }
        entries.forEach { w.varint(it.runLength) }
        entries.forEach { w.varint(it.length) }
        for (i in entries.indices) {
            val e = entries[i]
            val contiguous = i > 0 && e.offset == entries[i - 1].offset + entries[i - 1].length
            w.varint(if (contiguous) 0 else e.offset + 1)
        }
        return w.toByteArray()
    }
}
