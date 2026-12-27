package net.techbuz.ridehud.data.map.routing

import net.techbuz.ridehud.core.protocol.RiderProfile
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

// Web-mercator units of a zoom-15, 4096-extent tile pyramid, so z15 tile vertices land on integers and neighbours share edges exactly.
internal object WorldUnits {
    const val SIZE: Double = 134_217_728.0
    private const val EARTH_CIRCUMFERENCE_M = 40_075_016.686

    fun x(lon: Double): Double = (lon + 180.0) / 360.0 * SIZE

    fun y(lat: Double): Double {
        val rad = lat * PI / 180.0
        return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * SIZE
    }

    fun lon(x: Double): Double = x / SIZE * 360.0 - 180.0

    fun lat(y: Double): Double = atan(sinh(PI * (1.0 - 2.0 * y / SIZE))) * 180.0 / PI

    fun metersPerUnit(y: Double): Double = EARTH_CIRCUMFERENCE_M / SIZE * cos(lat(y) * PI / 180.0)

    fun unitsPerTile(z: Int): Double = SIZE / (1L shl z).toDouble()
}

// Speeds are planning averages for mixed Indian traffic, not limits; zero means the profile may not use the road.
enum class RoadClass(val motorcycleKmh: Double, val bicycleKmh: Double, val isLink: Boolean = false) {
    MOTORWAY(80.0, 0.0),
    MOTORWAY_LINK(45.0, 0.0, isLink = true),
    TRUNK(55.0, 13.0),
    TRUNK_LINK(35.0, 13.0, isLink = true),
    PRIMARY(45.0, 14.0),
    PRIMARY_LINK(30.0, 14.0, isLink = true),
    SECONDARY(38.0, 15.0),
    SECONDARY_LINK(28.0, 15.0, isLink = true),
    TERTIARY(32.0, 16.0),
    TERTIARY_LINK(25.0, 16.0, isLink = true),
    UNCLASSIFIED(25.0, 16.0),
    RESIDENTIAL(22.0, 16.0),
    LIVING_STREET(12.0, 13.0),
    SERVICE(12.0, 12.0),
    TRACK(8.0, 9.0),
    CYCLEWAY(0.0, 18.0),
    PATH(0.0, 9.0),
    PEDESTRIAN(0.0, 5.0),
    ;

    val isThroughRoad: Boolean get() = this <= TERTIARY_LINK

    fun speedKmh(profile: RiderProfile): Double = when (profile) {
        RiderProfile.BICYCLE -> bicycleKmh
        RiderProfile.MOTORCYCLE, RiderProfile.UNKNOWN -> motorcycleKmh
    }

    companion object {
        // Protomaps v4 roads: kind is the family, kind_detail the OSM highway value.
        fun of(kind: String?, detail: String?): RoadClass? = when (kind) {
            "highway" -> if (detail?.endsWith("_link") == true) MOTORWAY_LINK else MOTORWAY
            "major_road" -> when (detail) {
                "trunk" -> TRUNK
                "trunk_link" -> TRUNK_LINK
                "primary" -> PRIMARY
                "primary_link" -> PRIMARY_LINK
                "secondary" -> SECONDARY
                "secondary_link" -> SECONDARY_LINK
                "tertiary_link" -> TERTIARY_LINK
                else -> TERTIARY
            }
            "minor_road" -> when (detail) {
                "service" -> SERVICE
                "residential" -> RESIDENTIAL
                else -> UNCLASSIFIED
            }
            "other" -> if (detail == "living_street") LIVING_STREET else null
            "path" -> when (detail) {
                "track" -> TRACK
                "cycleway" -> CYCLEWAY
                "steps", "corridor", "platform" -> null
                "footway", "pedestrian", "sidewalk", "crossing" -> PEDESTRIAN
                else -> PATH
            }
            else -> null
        }

        fun maxSpeedKmh(profile: RiderProfile): Double = entries.maxOf { it.speedKmh(profile) }
    }
}

// One road polyline in world units; oneway is +1 along the digitised direction, -1 against it, 0 for both.
internal class RoadLine(
    val xs: DoubleArray,
    val ys: DoubleArray,
    val roadClass: RoadClass,
    val name: String?,
    val oneway: Int,
    // Bridges and tunnels never join roads they merely pass over or under.
    val layered: Boolean,
)

// Open-addressing Long -> Int map; the graph builder hashes hundreds of thousands of vertices and boxing would dominate.
internal class LongIntMap(expected: Int) {
    private var capacity = Integer.highestOneBit((expected * 2).coerceAtLeast(16) - 1) shl 1
    private var keys = LongArray(capacity)
    private var values = IntArray(capacity)
    private var used = BooleanArray(capacity)
    var size = 0
        private set

    fun get(key: Long): Int {
        var i = slot(key)
        while (used[i]) {
            if (keys[i] == key) return values[i]
            i = (i + 1) and (capacity - 1)
        }
        return -1
    }

    // Returns the existing value, or stores and returns the supplied one.
    fun getOrPut(key: Long, value: Int): Int {
        if ((size + 1) * 2 > capacity) grow()
        var i = slot(key)
        while (used[i]) {
            if (keys[i] == key) return values[i]
            i = (i + 1) and (capacity - 1)
        }
        used[i] = true
        keys[i] = key
        values[i] = value
        size += 1
        return value
    }

    private fun slot(key: Long): Int {
        var h = key * -0x61c8864680b583ebL
        h = h xor (h ushr 29)
        return (h.toInt()) and (capacity - 1)
    }

    private fun grow() {
        val oldKeys = keys
        val oldValues = values
        val oldUsed = used
        capacity *= 2
        keys = LongArray(capacity)
        values = IntArray(capacity)
        used = BooleanArray(capacity)
        size = 0
        for (i in oldKeys.indices) if (oldUsed[i]) getOrPut(oldKeys[i], oldValues[i])
    }
}
