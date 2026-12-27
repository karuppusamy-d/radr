package net.techbuz.ridehud.map

import net.techbuz.ridehud.data.map.pmtiles.PmtilesArchive
import net.techbuz.ridehud.data.map.pmtiles.PmtilesHeader
import net.techbuz.ridehud.domain.navigation.GeoPoint
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

data class PmtilesRegion(
    val minLongitude: Double,
    val minLatitude: Double,
    val maxLongitude: Double,
    val maxLatitude: Double,
) {
    val center: GeoPoint get() = GeoPoint((minLatitude + maxLatitude) / 2.0, (minLongitude + maxLongitude) / 2.0)

    // Closed ring, counter-clockwise from the south-west corner, ready for a GeoJSON LineString.
    val outline: List<GeoPoint>
        get() = listOf(
            GeoPoint(minLatitude, minLongitude),
            GeoPoint(minLatitude, maxLongitude),
            GeoPoint(maxLatitude, maxLongitude),
            GeoPoint(maxLatitude, minLongitude),
            GeoPoint(minLatitude, minLongitude),
        )

    fun contains(point: GeoPoint): Boolean =
        point.latitude in minLatitude..maxLatitude && point.longitude in minLongitude..maxLongitude

    companion object {
        fun fromHeader(header: PmtilesHeader): PmtilesRegion? = if (header.hasBounds) {
            PmtilesRegion(header.minLongitude, header.minLatitude, header.maxLongitude, header.maxLatitude)
        } else {
            null
        }
    }
}

// Header reads touch disk, so callers run this off the main thread; the key includes size and mtime so a re-import refreshes it.
object PmtilesRegionCache {
    private data class Entry(val region: PmtilesRegion?)

    private val cache = ConcurrentHashMap<String, Entry>()

    fun regionFor(file: File): PmtilesRegion? {
        val key = "${file.absolutePath}|${file.length()}|${file.lastModified()}"
        cache[key]?.let { return it.region }
        val region = try {
            PmtilesArchive(file).use { PmtilesRegion.fromHeader(it.header) }
        } catch (e: IOException) {
            null
        }
        cache[key] = Entry(region)
        return region
    }
}
