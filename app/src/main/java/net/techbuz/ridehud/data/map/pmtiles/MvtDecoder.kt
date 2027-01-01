package net.techbuz.ridehud.data.map.pmtiles

enum class MvtGeomType {
    UNKNOWN,
    POINT,
    LINESTRING,
    POLYGON,
    ;

    companion object {
        fun fromCode(code: Int): MvtGeomType = when (code) {
            1 -> POINT
            2 -> LINESTRING
            3 -> POLYGON
            else -> UNKNOWN
        }
    }
}

class MvtTile(val layers: List<MvtLayer>) {
    fun layer(name: String): MvtLayer? = layers.firstOrNull { it.name == name }
}

class MvtLayer(
    val name: String,
    val extent: Int,
    val keys: List<String>,
    // String, Float, Double, Long or Boolean per the MVT Value message; null for an empty value.
    val values: List<Any?>,
    val features: List<MvtFeature>,
) {
    fun property(feature: MvtFeature, key: String): Any? {
        val keyIndex = keys.indexOf(key)
        if (keyIndex < 0) return null
        val tags = feature.tags
        var i = 0
        while (i + 1 < tags.size) {
            if (tags[i] == keyIndex) return values.getOrNull(tags[i + 1])
            i += 2
        }
        return null
    }

    fun properties(feature: MvtFeature): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        val tags = feature.tags
        var i = 0
        while (i + 1 < tags.size) {
            val key = keys.getOrNull(tags[i])
            if (key != null) out[key] = values.getOrNull(tags[i + 1])
            i += 2
        }
        return out
    }
}

class MvtFeature(
    val id: Long?,
    val type: MvtGeomType,
    val tags: IntArray,
    val geometry: IntArray,
) {
    // Each part is a flattened [x0, y0, x1, y1, ...] in tile-local units; polygon rings are not re-closed.
    val parts: List<IntArray> by lazy(LazyThreadSafetyMode.NONE) { MvtDecoder.decodeGeometry(geometry) }
}

// Dependency-free Mapbox Vector Tile 2.1 decoder; malformed input yields whatever decoded cleanly.
object MvtDecoder {

    private const val CMD_MOVE_TO = 1
    private const val CMD_LINE_TO = 2
    private const val CMD_CLOSE_PATH = 7
    private const val DEFAULT_EXTENT = 4096

    fun decode(bytes: ByteArray, layerNames: Set<String>? = null): MvtTile {
        val layers = ArrayList<MvtLayer>()
        try {
            val reader = ProtoReader(bytes, 0, bytes.size)
            while (reader.hasMore()) {
                val tag = reader.readTag()
                if (tag.field == 3 && tag.wireType == ProtoReader.WIRE_LEN) {
                    val (start, end) = reader.readLengthDelimitedBounds()
                    if (layerNames != null) {
                        val name = peekLayerName(bytes, start, end)
                        if (name == null || name !in layerNames) continue
                    }
                    decodeLayer(bytes, start, end)?.let(layers::add)
                } else {
                    reader.skip(tag.wireType)
                }
            }
        } catch (e: MalformedMvtException) {
            // Keep the layers decoded before the damage.
        }
        return MvtTile(layers)
    }

    fun decodeGeometry(commands: IntArray): List<IntArray> {
        val parts = ArrayList<IntArray>()
        var current = IntArrayBuilder()
        var x = 0
        var y = 0
        var i = 0
        while (i < commands.size) {
            val commandInteger = commands[i++]
            val id = commandInteger and 0x7
            val count = commandInteger ushr 3
            when (id) {
                CMD_MOVE_TO, CMD_LINE_TO -> {
                    if (count == 0 || i + count.toLong() * 2 > commands.size) break
                    if (id == CMD_MOVE_TO) {
                        if (current.size > 0) parts.add(current.toArray())
                        current = IntArrayBuilder()
                    }
                    repeat(count) {
                        x += zigzag(commands[i++])
                        y += zigzag(commands[i++])
                        current.add(x)
                        current.add(y)
                    }
                }
                CMD_CLOSE_PATH -> {
                    if (current.size > 0) parts.add(current.toArray())
                    current = IntArrayBuilder()
                }
                else -> break
            }
        }
        if (current.size > 0) parts.add(current.toArray())
        return parts
    }

    private fun zigzag(n: Int): Int = (n ushr 1) xor -(n and 1)

    private fun peekLayerName(bytes: ByteArray, start: Int, end: Int): String? = try {
        val reader = ProtoReader(bytes, start, end)
        var name: String? = null
        while (name == null && reader.hasMore()) {
            val tag = reader.readTag()
            if (tag.field == 1 && tag.wireType == ProtoReader.WIRE_LEN) name = reader.readString() else reader.skip(tag.wireType)
        }
        name
    } catch (e: MalformedMvtException) {
        null
    }

    private fun decodeLayer(bytes: ByteArray, start: Int, end: Int): MvtLayer? {
        var name: String? = null
        var extent = DEFAULT_EXTENT
        val keys = ArrayList<String>()
        val values = ArrayList<Any?>()
        val features = ArrayList<MvtFeature>()
        try {
            val reader = ProtoReader(bytes, start, end)
            while (reader.hasMore()) {
                val tag = reader.readTag()
                when {
                    tag.field == 1 && tag.wireType == ProtoReader.WIRE_LEN -> name = reader.readString()
                    tag.field == 2 && tag.wireType == ProtoReader.WIRE_LEN -> {
                        val (fs, fe) = reader.readLengthDelimitedBounds()
                        features.add(decodeFeature(bytes, fs, fe))
                    }
                    tag.field == 3 && tag.wireType == ProtoReader.WIRE_LEN -> keys.add(reader.readString())
                    tag.field == 4 && tag.wireType == ProtoReader.WIRE_LEN -> {
                        val (vs, ve) = reader.readLengthDelimitedBounds()
                        values.add(decodeValue(bytes, vs, ve))
                    }
                    tag.field == 5 && tag.wireType == ProtoReader.WIRE_VARINT -> extent = reader.readVarint().toInt()
                    else -> reader.skip(tag.wireType)
                }
            }
        } catch (e: MalformedMvtException) {
            // Return the features read so far; keys and values usually trail them, so tags may not resolve.
        }
        val layerName = name ?: return null
        return MvtLayer(layerName, if (extent > 0) extent else DEFAULT_EXTENT, keys, values, features)
    }

    private fun decodeFeature(bytes: ByteArray, start: Int, end: Int): MvtFeature {
        var id: Long? = null
        var type = MvtGeomType.UNKNOWN
        val tags = IntArrayBuilder()
        val geometry = IntArrayBuilder()
        val reader = ProtoReader(bytes, start, end)
        while (reader.hasMore()) {
            val tag = reader.readTag()
            when (tag.field) {
                1 -> if (tag.wireType == ProtoReader.WIRE_VARINT) id = reader.readVarint() else reader.skip(tag.wireType)
                2 -> reader.readPackedOrSingle(tag.wireType, tags)
                3 -> if (tag.wireType == ProtoReader.WIRE_VARINT) {
                    type = MvtGeomType.fromCode(reader.readVarint().toInt())
                } else {
                    reader.skip(tag.wireType)
                }
                4 -> reader.readPackedOrSingle(tag.wireType, geometry)
                else -> reader.skip(tag.wireType)
            }
        }
        return MvtFeature(id, type, tags.toArray(), geometry.toArray())
    }

    private fun decodeValue(bytes: ByteArray, start: Int, end: Int): Any? {
        var value: Any? = null
        val reader = ProtoReader(bytes, start, end)
        while (reader.hasMore()) {
            val tag = reader.readTag()
            value = when {
                tag.field == 1 && tag.wireType == ProtoReader.WIRE_LEN -> reader.readString()
                tag.field == 2 && tag.wireType == ProtoReader.WIRE_FIXED32 -> Float.fromBits(reader.readFixed32())
                tag.field == 3 && tag.wireType == ProtoReader.WIRE_FIXED64 -> Double.fromBits(reader.readFixed64())
                tag.field == 4 && tag.wireType == ProtoReader.WIRE_VARINT -> reader.readVarint()
                tag.field == 5 && tag.wireType == ProtoReader.WIRE_VARINT -> reader.readVarint()
                tag.field == 6 && tag.wireType == ProtoReader.WIRE_VARINT -> reader.readVarint().let { (it ushr 1) xor -(it and 1L) }
                tag.field == 7 && tag.wireType == ProtoReader.WIRE_VARINT -> reader.readVarint() != 0L
                else -> {
                    reader.skip(tag.wireType)
                    value
                }
            }
        }
        return value
    }
}

private class MalformedMvtException(message: String) : RuntimeException(message)

private class IntArrayBuilder {
    private var data = IntArray(16)
    var size = 0
        private set

    fun add(v: Int) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }

    fun toArray(): IntArray = data.copyOf(size)
}

private class ProtoTag(val field: Int, val wireType: Int)

private class ProtoReader(private val bytes: ByteArray, start: Int, private val end: Int) {
    private var pos = start

    fun hasMore(): Boolean = pos < end

    fun readTag(): ProtoTag {
        val key = readVarint()
        val field = (key ushr 3).toInt()
        if (field <= 0) throw MalformedMvtException("Invalid field number")
        return ProtoTag(field, (key and 0x7).toInt())
    }

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            if (pos >= end) throw MalformedMvtException("Truncated varint")
            val b = bytes[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
        throw MalformedMvtException("Varint too long")
    }

    fun readFixed32(): Int {
        if (end - pos < 4) throw MalformedMvtException("Truncated fixed32")
        var v = 0
        for (i in 0 until 4) v = v or ((bytes[pos + i].toInt() and 0xFF) shl (8 * i))
        pos += 4
        return v
    }

    fun readFixed64(): Long {
        if (end - pos < 8) throw MalformedMvtException("Truncated fixed64")
        var v = 0L
        for (i in 0 until 8) v = v or ((bytes[pos + i].toLong() and 0xFF) shl (8 * i))
        pos += 8
        return v
    }

    fun readLengthDelimitedBounds(): Pair<Int, Int> {
        val length = readVarint()
        if (length < 0 || length > end - pos) throw MalformedMvtException("Length past end of message")
        val start = pos
        pos += length.toInt()
        return start to pos
    }

    fun readString(): String {
        val (s, e) = readLengthDelimitedBounds()
        return String(bytes, s, e - s, Charsets.UTF_8)
    }

    // Packed repeated uint32 is canonical, but proto2 readers must also accept unpacked values.
    fun readPackedOrSingle(wireType: Int, out: IntArrayBuilder) {
        when (wireType) {
            WIRE_LEN -> {
                val (s, e) = readLengthDelimitedBounds()
                val inner = ProtoReader(bytes, s, e)
                while (inner.hasMore()) out.add(inner.readVarint().toInt())
            }
            WIRE_VARINT -> out.add(readVarint().toInt())
            else -> skip(wireType)
        }
    }

    fun skip(wireType: Int) {
        when (wireType) {
            WIRE_VARINT -> readVarint()
            WIRE_FIXED64 -> advance(8)
            WIRE_LEN -> readLengthDelimitedBounds()
            WIRE_FIXED32 -> advance(4)
            else -> throw MalformedMvtException("Unsupported wire type $wireType")
        }
    }

    private fun advance(n: Int) {
        if (end - pos < n) throw MalformedMvtException("Truncated field")
        pos += n
    }

    companion object {
        const val WIRE_VARINT = 0
        const val WIRE_FIXED64 = 1
        const val WIRE_LEN = 2
        const val WIRE_FIXED32 = 5
    }
}
