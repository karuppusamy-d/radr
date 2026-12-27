package net.techbuz.ridehud.data.map

import net.techbuz.ridehud.data.map.pmtiles.ArchiveKey
import net.techbuz.ridehud.data.map.pmtiles.MvtDecoder
import net.techbuz.ridehud.data.map.pmtiles.MvtGeomType
import net.techbuz.ridehud.data.map.pmtiles.OpenArchive
import net.techbuz.ridehud.data.map.pmtiles.PmtilesArchivePool
import net.techbuz.ridehud.data.map.pmtiles.PmtilesHeader
import net.techbuz.ridehud.domain.navigation.GeoPoint
import java.io.Closeable
import java.io.File
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.ceil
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
        return !hasHole(archives, x / n, (x + 1) / n, y / n, (y + 1) / n, z)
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
        val z = floor(zoom).toInt().coerceIn(0, DETAIL_ZOOM)
        // MapLibre draws nothing from an archive below its first zoom.
        val archives = archives().filter { zoom >= it.archive.header.minZoom }
        if (archives.isEmpty()) return MapCoverage.NONE
        val x0 = worldX(bounds.west)
        val x1 = worldX(bounds.east)
        val y0 = worldY(bounds.north)
        val y1 = worldY(bounds.south)
        val used = LinkedHashSet<File>()
        for (fy in SAMPLE_STEPS) {
            for (fx in SAMPLE_STEPS) {
                val hits = archives.filter { covers(it, x0 + (x1 - x0) * fx, y0 + (y1 - y0) * fy, z) }
                hits.forEach { used += it.file }
            }
        }
        val level = when {
            used.isEmpty() -> CoverageLevel.NONE
            hasHole(archives, x0, x1, y0, y1, z) -> CoverageLevel.PARTIAL
            else -> CoverageLevel.FULL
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

    // Scans rows across the area; along a row the covered stretches are exact, so a hole cannot slip between sample points.
    private fun hasHole(archives: List<OpenArchive>, x0: Double, x1: Double, y0: Double, y1: Double, z: Int): Boolean {
        val sliver = SLIVER / (1 shl z)
        for (row in 0 until SCAN_ROWS) {
            val y = y0 + (y1 - y0) * (row + 0.5) / SCAN_ROWS
            val spans = ArrayList<Span>()
            archives.forEach { addSpans(it, y, x0, x1, z, spans) }
            if (!hasGap(spans, x0, x1, 2 * sliver)) continue
            // A coast running along the row leaves a long but hairline gap, which the rows just above and below fill.
            archives.forEach {
                addSpans(it, y - sliver, x0, x1, z, spans)
                addSpans(it, y + sliver, x0, x1, z, spans)
            }
            if (hasGap(spans, x0, x1, 2 * sliver)) return true
        }
        return false
    }

    private fun hasGap(spans: MutableList<Span>, x0: Double, x1: Double, tolerance: Double): Boolean {
        spans.sortBy { it.from }
        var reached = x0
        for (span in spans) {
            if (span.from - reached > tolerance) return true
            reached = maxOf(reached, span.to)
        }
        return x1 - reached > tolerance
    }

    private fun addSpans(open: OpenArchive, worldY: Double, x0: Double, x1: Double, zoom: Int, out: MutableList<Span>) {
        val header = open.archive.header
        if (worldY < 0.0 || worldY >= 1.0 || zoom < header.minZoom) return
        var from = maxOf(x0, 0.0)
        var to = minOf(x1, 1.0)
        if (header.hasBounds) {
            if (worldY < worldY(header.maxLatitude) || worldY > worldY(header.minLatitude)) return
            from = maxOf(from, worldX(header.minLongitude))
            to = minOf(to, worldX(header.maxLongitude))
        }
        if (from >= to) return
        val z = minOf(zoom, header.maxZoom)
        val n = 1 shl z
        val ty = floor(worldY * n).toInt()
        for (tx in floor(from * n).toInt()..(ceil(to * n).toInt() - 1)) {
            shapeOf(open, z, tx, ty).spansAt(worldY * n - ty) { a, b ->
                val left = maxOf(from, (tx + a) / n)
                val right = minOf(to, (tx + b) / n)
                if (left < right) out += Span(left, right)
            }
        }
    }

    private class Span(val from: Double, val to: Double)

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

        // Reports the covered stretches of one row, in tile fractions.
        inline fun spansAt(fy: Double, span: (from: Double, to: Double) -> Unit) {
            if (whole) return span(0.0, 1.0)
            for (polygon in polygons) {
                val crossings = polygon.crossingsAt(fy * polygon.extent)
                for (i in 0 until crossings.size - 1 step 2) {
                    val from = (crossings[i] / polygon.extent).coerceIn(0.0, 1.0)
                    val to = (crossings[i + 1] / polygon.extent).coerceIn(0.0, 1.0)
                    if (from < to) span(from, to)
                }
            }
        }

        private fun Polygon.crossingsAt(py: Double): List<Double> {
            val crossings = ArrayList<Double>()
            for (ring in rings) {
                var j = ring.size / 2 - 1
                for (i in 0 until ring.size / 2) {
                    val yi = ring[i * 2 + 1]
                    val yj = ring[j * 2 + 1]
                    if ((yi > py) != (yj > py)) {
                        val xi = ring[i * 2]
                        crossings += (ring[j * 2] - xi).toDouble() * (py - yi) / (yj - yi) + xi
                    }
                    j = i
                }
            }
            crossings.sort()
            return crossings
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
        // With the sliver allowance, only flat strips under about 1.2% of a tile (30 m at zoom 14) can pass as covered; a wider one could hide a road.
        private const val SCAN_ROWS = 256
        private val SLIVER_OFFSETS = listOf(0.0 to 0.0, SLIVER to 0.0, -SLIVER to 0.0, 0.0 to SLIVER, 0.0 to -SLIVER)

        private fun worldX(lon: Double): Double = (lon + 180.0) / 360.0

        private fun worldY(lat: Double): Double {
            val rad = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
            return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0
        }
    }
}
