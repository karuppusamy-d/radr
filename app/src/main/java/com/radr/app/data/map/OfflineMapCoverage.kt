package com.radr.app.data.map

import com.radr.app.data.map.pmtiles.ArchiveKey
import com.radr.app.data.map.pmtiles.MvtDecoder
import com.radr.app.data.map.pmtiles.MvtGeomType
import com.radr.app.data.map.pmtiles.OpenArchive
import com.radr.app.data.map.pmtiles.PmtilesArchivePool
import com.radr.app.data.map.pmtiles.PmtilesHeader
import com.radr.app.domain.navigation.GeoPoint
import java.io.Closeable
import java.io.File
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

enum class CoverageLevel { FULL, PARTIAL, NONE }

data class MapBounds(val south: Double, val west: Double, val north: Double, val east: Double)

// files holds only the regions that cover part of the area, in installed order.
data class MapCoverage(val level: CoverageLevel, val files: List<File>) {
    companion object {
        val NONE = MapCoverage(CoverageLevel.NONE, emptyList())
    }
}

// Region packs are clipped to a state's outline, so header boxes of neighbours overlap; the land and water polygons in the tiles are the true extent.
class OfflineMapCoverage(
    private val regionFiles: () -> List<File>,
) : Closeable {
    private val pool = PmtilesArchivePool()
    private val cacheLock = Any()
    private val shapes = object : LinkedHashMap<ShapeKey, TileShape>(SHAPE_CACHE_SIZE + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ShapeKey, TileShape>?): Boolean = size > SHAPE_CACHE_SIZE
    }

    fun covers(point: GeoPoint): Boolean = filesCovering(point).isNotEmpty()

    fun filesCovering(point: GeoPoint): List<File> {
        val x = worldX(point.longitude)
        val y = worldY(point.latitude)
        return archives().filter { covers(it, x, y, DETAIL_ZOOM) }.map { it.file }
    }

    // Blocking; true only when the downloaded regions together leave no visible hole in the tile.
    fun coversTile(z: Int, x: Int, y: Int): Boolean {
        if (z < TRUNK_ROADS_MIN_ZOOM) return false
        val archives = archives()
        if (archives.isEmpty()) return false
        val n = (1L shl z).toDouble()
        return SAMPLE_STEPS.all { fy ->
            SAMPLE_STEPS.all { fx ->
                val wx = (x + fx) / n
                val wy = (y + fy) / n
                archives.any { covers(it, wx, wy, z) }
            }
        }
    }

    // One region when it fills the tile on its own, otherwise every region that touches it.
    fun filesForTile(z: Int, x: Int, y: Int): List<File> {
        val n = (1L shl z).toDouble()
        val touching = ArrayList<File>()
        for (open in archives()) {
            val hits = SAMPLE_STEPS.sumOf { fy ->
                SAMPLE_STEPS.count { fx -> covers(open, (x + fx) / n, (y + fy) / n, minOf(z, DETAIL_ZOOM)) }
            }
            if (hits == SAMPLE_STEPS.size * SAMPLE_STEPS.size) return listOf(open.file)
            if (hits > 0) touching += open.file
        }
        return touching
    }

    fun coverageOf(bounds: MapBounds, zoom: Double): MapCoverage {
        val archives = archives()
        if (archives.isEmpty()) return MapCoverage.NONE
        val x0 = worldX(bounds.west)
        val x1 = worldX(bounds.east)
        val y0 = worldY(bounds.north)
        val y1 = worldY(bounds.south)
        val z = floor(zoom).toInt().coerceIn(0, DETAIL_ZOOM)
        val used = LinkedHashSet<File>()
        var covered = 0
        var total = 0
        for (fy in SAMPLE_STEPS) {
            for (fx in SAMPLE_STEPS) {
                total++
                val hits = archives.filter { covers(it, x0 + (x1 - x0) * fx, y0 + (y1 - y0) * fy, z) }
                if (hits.isNotEmpty()) covered++
                hits.forEach { used += it.file }
            }
        }
        val level = when (covered) {
            0 -> CoverageLevel.NONE
            total -> CoverageLevel.FULL
            else -> CoverageLevel.PARTIAL
        }
        return MapCoverage(level, archives.map { it.file }.filter { it in used })
    }

    // The region holding most of the square around the rider, so the watch corridor stays full near a border.
    fun bestFileFor(center: GeoPoint, radiusMeters: Double = CORRIDOR_SAMPLE_RADIUS_M): File? {
        val archives = archives()
        val half = radiusMeters / (EARTH_CIRCUMFERENCE_M * cos(Math.toRadians(center.latitude)))
        val cx = worldX(center.longitude)
        val cy = worldY(center.latitude)
        return archives
            .map { archive ->
                archive.file to SAMPLE_STEPS.sumOf { fy ->
                    SAMPLE_STEPS.count { fx -> covers(archive, cx + (fx - 0.5) * 2 * half, cy + (fy - 0.5) * 2 * half, DETAIL_ZOOM) }
                }
            }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
            ?.first
    }

    fun releaseRemoved() = pool.retainOnly(regionFiles())

    override fun close() {
        pool.close()
        synchronized(cacheLock) { shapes.clear() }
    }

    private fun archives(): List<OpenArchive> =
        regionFiles().mapNotNull(pool::open).filter { it.archive.header.tileType == PmtilesHeader.TILE_TYPE_MVT }

    private fun covers(open: OpenArchive, worldX: Double, worldY: Double, zoom: Int): Boolean {
        if (worldX !in 0.0..1.0 || worldY !in 0.0..1.0) return false
        val header = open.archive.header
        if (header.hasBounds) {
            val lon = worldX * 360.0 - 180.0
            val lat = atan(sinh(PI * (1.0 - 2.0 * worldY))) * 180.0 / PI
            if (lon !in header.minLongitude..header.maxLongitude || lat !in header.minLatitude..header.maxLatitude) return false
        }
        val z = zoom.coerceIn(header.minZoom, header.maxZoom.coerceAtLeast(header.minZoom))
        val n = 1 shl z
        val tx = floor(worldX * n).toInt().coerceIn(0, n - 1)
        val ty = floor(worldY * n).toInt().coerceIn(0, n - 1)
        val shape = shapeOf(open, z, tx, ty)
        return shape.contains(worldX * n - tx, worldY * n - ty)
    }

    private fun shapeOf(open: OpenArchive, z: Int, x: Int, y: Int): TileShape {
        val key = ShapeKey(open.key, z, x, y)
        synchronized(cacheLock) { shapes[key]?.let { return it } }
        val shape = open.archive.readTile(z, x, y)?.let(TileShape::decode) ?: TileShape.Empty
        synchronized(cacheLock) { shapes[key] = shape }
        return shape
    }

    private data class ShapeKey(val archive: ArchiveKey, val z: Int, val x: Int, val y: Int)

    private class TileShape(private val polygons: List<Polygon>, private val whole: Boolean) {
        class Polygon(val rings: List<IntArray>, val extent: Double)

        fun contains(fx: Double, fy: Double): Boolean {
            if (whole) return true
            if (polygons.isEmpty()) return false
            // Land and sea are simplified apart, which leaves hairline gaps along coasts that are not holes in the map.
            return SLIVER_OFFSETS.any { (dx, dy) -> polygons.any { it.contains(fx + dx, fy + dy) } }
        }

        private fun Polygon.contains(fx: Double, fy: Double): Boolean {
            val px = fx * extent
            val py = fy * extent
            var inside = false
            for (ring in rings) {
                val n = ring.size / 2
                var j = n - 1
                for (i in 0 until n) {
                    val yi = ring[i * 2 + 1]
                    val yj = ring[j * 2 + 1]
                    if ((yi > py) != (yj > py)) {
                        val xi = ring[i * 2]
                        val xj = ring[j * 2]
                        if (px < (xj - xi).toDouble() * (py - yi) / (yj - yi) + xi) inside = !inside
                    }
                    j = i
                }
            }
            return inside
        }

        companion object {
            val Empty = TileShape(emptyList(), whole = false)

            fun decode(bytes: ByteArray): TileShape {
                val layers = MvtDecoder.decode(bytes, SHAPE_LAYERS).layers
                // Imported archives without a land layer cannot say where they end, so a tile they carry counts as theirs.
                if (layers.isEmpty()) return TileShape(emptyList(), whole = true)
                val polygons = layers.flatMap { layer ->
                    layer.features.filter { it.type == MvtGeomType.POLYGON }.map { Polygon(it.parts, layer.extent.toDouble()) }
                }
                return TileShape(polygons, whole = false)
            }
        }
    }

    companion object {
        // The highest zoom every catalog pack carries.
        const val DETAIL_ZOOM = 14

        // Protomaps leaves trunk roads, which most Indian national highways are, out of its tiles below this zoom. OpenFreeMap has them from zoom 5.
        const val TRUNK_ROADS_MIN_ZOOM = 6
        private const val SHAPE_CACHE_SIZE = 192
        private const val CORRIDOR_SAMPLE_RADIUS_M = 1_200.0
        private const val EARTH_CIRCUMFERENCE_M = 40_075_016.7
        private val SHAPE_LAYERS = setOf("earth", "water")

        // Ends sit just inside the edges so a thin uncovered strip along a border still counts as a hole.
        private val SAMPLE_STEPS = listOf(0.01, 0.13, 0.25, 0.38, 0.5, 0.62, 0.75, 0.87, 0.99)
        private const val SLIVER = 0.004
        private val SLIVER_OFFSETS = listOf(0.0 to 0.0, SLIVER to 0.0, -SLIVER to 0.0, 0.0 to SLIVER, 0.0 to -SLIVER)

        private fun worldX(lon: Double): Double = (lon + 180.0) / 360.0

        private fun worldY(lat: Double): Double {
            val rad = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
            return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0
        }
    }
}
