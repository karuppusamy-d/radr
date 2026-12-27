package net.techbuz.ridehud.data.map.corridor

import net.techbuz.ridehud.data.map.pmtiles.MvtDecoder
import net.techbuz.ridehud.data.map.pmtiles.MvtFeature
import net.techbuz.ridehud.data.map.pmtiles.MvtGeomType
import net.techbuz.ridehud.data.map.pmtiles.MvtLayer
import net.techbuz.ridehud.data.map.pmtiles.PmtilesArchive
import net.techbuz.ridehud.data.map.pmtiles.PmtilesHeader
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.core.protocol.CorridorBuilding
import net.techbuz.ridehud.core.protocol.CorridorDefaults
import net.techbuz.ridehud.core.protocol.CorridorLine
import net.techbuz.ridehud.core.protocol.CorridorPayload
import net.techbuz.ridehud.core.protocol.CorridorRoadClass
import net.techbuz.ridehud.core.protocol.LocalMetricProjection
import net.techbuz.ridehud.core.protocol.SidecarConstants
import net.techbuz.ridehud.core.protocol.SidecarGeometry
import net.techbuz.ridehud.core.protocol.SidecarJson
import java.io.Closeable
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

interface CorridorSource {
    // Blocking; callers run it on Dispatchers.IO. Returns null when no offline geometry covers the center.
    fun corridorAround(
        sessionId: String,
        sequence: Long,
        center: GeoPoint,
        nowEpochMs: Long,
        radiusMeters: Int = SidecarConstants.CORRIDOR_RADIUS_M,
    ): CorridorPayload?
}

// Reads Protomaps v4 vector tiles straight from the .pmtiles region around the rider so it works with the screen locked.
class PmtilesCorridorExtractor(
    private val archiveFileProvider: (GeoPoint) -> File?,
) : CorridorSource, Closeable {

    private val lock = Any()
    private var archive: PmtilesArchive? = null
    private var archiveKey: ArchiveKey? = null

    override fun corridorAround(
        sessionId: String,
        sequence: Long,
        center: GeoPoint,
        nowEpochMs: Long,
        radiusMeters: Int,
    ): CorridorPayload? = synchronized(lock) {
        try {
            extractLocked(sessionId, sequence, center, nowEpochMs, radiusMeters)
        } catch (e: Exception) {
            null
        }
    }

    override fun close() {
        synchronized(lock) { closeArchiveLocked() }
    }

    private fun extractLocked(
        sessionId: String,
        sequence: Long,
        center: GeoPoint,
        nowEpochMs: Long,
        radiusMeters: Int,
    ): CorridorPayload? {
        if (radiusMeters <= 0) return null
        if (!center.latitude.isFinite() || !center.longitude.isFinite()) return null
        if (abs(center.latitude) > MAX_MERCATOR_LAT || abs(center.longitude) > 180.0) return null
        val archive = archiveLocked(center) ?: return null
        val header = archive.header
        if (header.tileType != PmtilesHeader.TILE_TYPE_MVT) return null

        val r = min(radiusMeters, MAX_RADIUS_M)
        val originLat = SidecarGeometry.quantize(center.latitude, 6)
        val originLon = SidecarGeometry.quantize(center.longitude, 6)
        val projection = LocalMetricProjection(originLat, originLon)
        val west = projection.toLongitude(-r.toDouble())
        val east = projection.toLongitude(r.toDouble())
        val south = projection.toLatitude(-r.toDouble()).coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT)
        val north = projection.toLatitude(r.toDouble()).coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT)
        // The radius is the margin: a square that misses the archive bounds has nothing to draw.
        if (header.hasBounds &&
            (east < header.minLongitude || west > header.maxLongitude || north < header.minLatitude || south > header.maxLatitude)
        ) {
            return null
        }

        var z = min(TARGET_ZOOM, header.maxZoom)
        if (z < header.minZoom) return null
        var range = TileRange.covering(z, west, south, east, north)
        while (range.count > MAX_TILES && z > header.minZoom) {
            z -= 1
            range = TileRange.covering(z, west, south, east, north)
        }

        val acc = Accumulator(r.toDouble())
        var decodedTiles = 0
        for (ty in range.minY..range.maxY) {
            for (tx in range.minX..range.maxX) {
                val bytes = archive.readTile(z, tx, ty) ?: continue
                val tile = MvtDecoder.decode(bytes, LAYERS)
                decodedTiles += 1
                val frame = TileFrame(z, tx, ty, projection)
                val box = frame.box.intersect(Box(-r.toDouble(), -r.toDouble(), r.toDouble(), r.toDouble())) ?: continue
                tile.layer(LAYER_ROADS)?.let { acc.addRoads(it, frame, box) }
                tile.layer(LAYER_WATER)?.let { acc.addWater(it, frame, box) }
                tile.layer(LAYER_BUILDINGS)?.let { acc.addBuildings(it, frame, box) }
                tile.layer(LAYER_POIS)?.let { acc.addHazards(it, frame) }
            }
        }
        if (decodedTiles == 0) return null
        return acc.toPayload(sessionId, sequence, originLat, originLon, r, nowEpochMs)
    }

    private fun archiveLocked(center: GeoPoint): PmtilesArchive? {
        val file = archiveFileProvider(center)
        if (file == null || !file.isFile) {
            closeArchiveLocked()
            return null
        }
        // Imports replace the file in place, so path alone would keep reading the old inode.
        val key = ArchiveKey(file.absolutePath, file.length(), file.lastModified())
        val current = archive
        if (current != null && key == archiveKey) return current
        closeArchiveLocked()
        val opened = PmtilesArchive(file)
        archive = opened
        archiveKey = key
        return opened
    }

    private fun closeArchiveLocked() {
        try {
            archive?.close()
        } catch (e: Exception) {
            // Closing a read-only file has nothing to recover.
        }
        archive = null
        archiveKey = null
    }

    private data class ArchiveKey(val path: String, val length: Long, val lastModified: Long)

    companion object {
        const val TARGET_ZOOM = 15
        const val MAX_BUILDINGS = 260
        const val ROAD_TOLERANCE_M = 1.5
        const val WATER_TOLERANCE_M = 3.0
        const val BUILDING_TOLERANCE_M = 0.8
        const val MIN_BUILDING_HEIGHT_M = 3
        const val MAX_BUILDING_HEIGHT_M = 250
        private const val MAX_TILES = 16
        private const val MAX_RADIUS_M = 5_000
        private const val MAX_MERCATOR_LAT = 85.05112878

        private const val LAYER_ROADS = "roads"
        private const val LAYER_WATER = "water"
        private const val LAYER_BUILDINGS = "buildings"
        private const val LAYER_POIS = "pois"
        private val LAYERS = setOf(LAYER_ROADS, LAYER_WATER, LAYER_BUILDINGS, LAYER_POIS)
        // Same hazard kinds as the phone map's hazard layer, so the watch mirrors exactly what the rider sees.
        internal val HAZARD_KINDS = setOf("speed_camera", "enforcement", "hazard", "traffic_signals", "level_crossing", "railway_crossing")
        private val MEDIUM_ROAD_DETAILS = setOf("secondary", "secondary_link", "tertiary", "tertiary_link")

        // Protomaps v4 has no medium_road; secondary and tertiary arrive as major_road with this kind_detail.
        fun roadClassFor(kind: String?, kindDetail: String? = null): CorridorRoadClass? = when (kind) {
            "major_road" -> if (kindDetail in MEDIUM_ROAD_DETAILS) CorridorRoadClass.MEDIUM else CorridorRoadClass.MAJOR
            "highway" -> CorridorRoadClass.MAJOR
            "medium_road" -> CorridorRoadClass.MEDIUM
            "minor_road", "other" -> CorridorRoadClass.MINOR
            "path" -> CorridorRoadClass.PATH
            else -> null
        }

        fun buildingHeight(value: Any?): Int {
            val raw = when (value) {
                is Number -> value.toDouble()
                is String -> value.toDoubleOrNull()
                else -> null
            }
            if (raw == null || !raw.isFinite()) return CorridorDefaults.BUILDING_HEIGHT_M
            return raw.roundToInt().coerceIn(MIN_BUILDING_HEIGHT_M, MAX_BUILDING_HEIGHT_M)
        }
    }
}

private class Accumulator(private val radius: Double) {
    private val roads = ArrayList<RoadPiece>()
    private val water = ArrayList<WaterPiece>()
    private val buildings = ArrayList<BuildingPiece>()
    private val hazardXs = ArrayList<Int>()
    private val hazardYs = ArrayList<Int>()

    fun addRoads(layer: MvtLayer, frame: TileFrame, box: Box) {
        for (feature in layer.features) {
            if (feature.type != MvtGeomType.LINESTRING) continue
            val roadClass = PmtilesCorridorExtractor.roadClassFor(
                layer.property(feature, "kind") as? String,
                layer.property(feature, "kind_detail") as? String,
            ) ?: continue
            for (part in feature.parts) {
                if (part.size < 4) continue
                val (xs, ys) = frame.project(part, layer.extent)
                CorridorGeometry.clipPolyline(xs, ys, box) { cx, cy ->
                    val keep = CorridorGeometry.simplify(cx, cy, PmtilesCorridorExtractor.ROAD_TOLERANCE_M)
                    val line = CorridorGeometry.roundPoints(cx, cy, keep, closed = false)
                    if (line.size >= 2) roads.add(RoadPiece(roadClass, line, line.minDistanceToOrigin()))
                }
            }
        }
    }

    fun addWater(layer: MvtLayer, frame: TileFrame, box: Box) {
        for (feature in layer.features) {
            if (feature.type != MvtGeomType.POLYGON) continue
            for (ring in CorridorGeometry.exteriorRings(feature.parts)) {
                val (xs, ys) = frame.project(ring, layer.extent)
                val (cx, cy) = CorridorGeometry.clipRing(xs, ys, box)
                if (cx.size < 3) continue
                val keep = CorridorGeometry.simplify(cx, cy, PmtilesCorridorExtractor.WATER_TOLERANCE_M, closed = true)
                val points = CorridorGeometry.roundPoints(cx, cy, keep, closed = true)
                val area = abs(points.signedArea())
                if (points.size >= 3 && area >= MIN_AREA) water.add(WaterPiece(points, area))
            }
        }
    }

    fun addBuildings(layer: MvtLayer, frame: TileFrame, box: Box) {
        for (feature in layer.features) {
            if (feature.type != MvtGeomType.POLYGON) continue
            var height: Int? = null
            for (ring in CorridorGeometry.exteriorRings(feature.parts)) {
                val (xs, ys) = frame.project(ring, layer.extent)
                val (centroidX, centroidY) = CorridorGeometry.centroid(xs, ys)
                val distance = sqrt(centroidX * centroidX + centroidY * centroidY)
                if (distance > radius) continue
                // Tile-box clipping splits buildings on tile edges so buffered copies never overlap.
                val (cx, cy) = CorridorGeometry.clipRing(xs, ys, box)
                if (cx.size < 3) continue
                val keep = CorridorGeometry.simplify(cx, cy, PmtilesCorridorExtractor.BUILDING_TOLERANCE_M, closed = true)
                val points = CorridorGeometry.roundPoints(cx, cy, keep, closed = true)
                if (points.size < 3 || abs(points.signedArea()) < MIN_AREA) continue
                val h = height ?: PmtilesCorridorExtractor.buildingHeight(layer.property(feature, "height")).also { height = it }
                buildings.add(BuildingPiece(points, h, distance))
            }
        }
    }

    fun addHazards(layer: MvtLayer, frame: TileFrame) {
        for (feature in layer.features) {
            if (feature.type != MvtGeomType.POINT) continue
            val kind = layer.property(feature, "kind") as? String ?: continue
            if (kind !in PmtilesCorridorExtractor.HAZARD_KINDS) continue
            addHazardPoints(feature, layer.extent, frame)
        }
    }

    private fun addHazardPoints(feature: MvtFeature, extent: Int, frame: TileFrame) {
        for (part in feature.parts) {
            var i = 0
            while (i + 1 < part.size) {
                val px = part[i]
                val py = part[i + 1]
                i += 2
                // Half-open tile ownership drops the copies that sit in a neighbour's buffer.
                if (px < 0 || py < 0 || px >= extent || py >= extent) continue
                val x = frame.east(px, extent)
                val y = frame.north(py, extent)
                if (x * x + y * y > radius * radius) continue
                val ix = x.roundToInt()
                val iy = y.roundToInt()
                val duplicate = hazardXs.indices.any { hazardXs[it] == ix && hazardYs[it] == iy }
                if (!duplicate) {
                    hazardXs.add(ix)
                    hazardYs.add(iy)
                }
            }
        }
    }

    fun toPayload(sessionId: String, sequence: Long, originLat: Double, originLon: Double, radiusMeters: Int, nowEpochMs: Long): CorridorPayload? {
        val byClass = CorridorRoadClass.entries.associateWith { cls ->
            roads.filter { it.roadClass == cls }.sortedBy { it.distance }.map { it.toBudgeted() }.toMutableList()
        }
        val waterItems = water.sortedByDescending { it.area }.map { it.toBudgeted() }.toMutableList()
        val buildingItems = buildings.sortedBy { it.distance }
            .take(PmtilesCorridorExtractor.MAX_BUILDINGS)
            .map { it.toBudgeted() }
            .toMutableList()
        var hazards = if (hazardXs.isEmpty()) null else SidecarGeometry.encodeMeters(hazardXs.toIntArray(), hazardYs.toIntArray())

        fun build() = CorridorPayload(
            sessionId = sessionId,
            corridorSequence = sequence,
            originLatitude = originLat,
            originLongitude = originLon,
            radiusMeters = radiusMeters,
            // Minor classes first so a painter's-order renderer draws major roads on top.
            roads = DRAW_ORDER.flatMap { cls -> byClass.getValue(cls).map { it.value } },
            water = waterItems.map { it.value },
            buildings = buildingItems.map { it.value },
            hazards = hazards,
            timestampMs = nowEpochMs,
        )

        val budget = SidecarConstants.MAX_CORRIDOR_PAYLOAD_BYTES
        var payload = build()
        var size = SidecarJson.encodeToBytes(payload).size
        while (size > budget) {
            var excess = size - budget
            // Spec order is buildings, paths, minor roads, then water; medium and major only as a last resort.
            excess = dropFromEnd(buildingItems, excess)
            excess = dropFromEnd(byClass.getValue(CorridorRoadClass.PATH), excess)
            excess = dropFromEnd(byClass.getValue(CorridorRoadClass.MINOR), excess)
            excess = dropFromEnd(waterItems, excess)
            excess = dropFromEnd(byClass.getValue(CorridorRoadClass.MEDIUM), excess)
            excess = dropFromEnd(byClass.getValue(CorridorRoadClass.MAJOR), excess)
            if (excess > 0 && hazards != null) hazards = null
            val next = build()
            val nextSize = SidecarJson.encodeToBytes(next).size
            if (nextSize >= size) break
            payload = next
            size = nextSize
        }
        return if (size <= budget) payload else null
    }

    private fun <T> dropFromEnd(items: MutableList<Budgeted<T>>, excess: Int): Int {
        var remaining = excess
        // removeAt(lastIndex) instead of removeLast(), which crashes on pre-35 Android runtimes.
        while (remaining > 0 && items.isNotEmpty()) remaining -= items.removeAt(items.lastIndex).cost
        return remaining
    }

    private class Budgeted<T>(val value: T, val cost: Int)

    private class RoadPiece(val roadClass: CorridorRoadClass, val points: IntPoints, val distance: Double) {
        fun toBudgeted(): Budgeted<CorridorLine> {
            val line = CorridorLine(roadClass, SidecarGeometry.encodeMeters(points.xs, points.ys))
            return Budgeted(line, SidecarJson.encodeToBytes(line).size + 1)
        }
    }

    private class WaterPiece(val points: IntPoints, val area: Double) {
        fun toBudgeted(): Budgeted<String> {
            val ring = SidecarGeometry.encodeMeters(points.xs, points.ys)
            return Budgeted(ring, SidecarJson.encodeToBytes(ring).size + 1)
        }
    }

    private class BuildingPiece(val points: IntPoints, val height: Int, val distance: Double) {
        fun toBudgeted(): Budgeted<CorridorBuilding> {
            val building = CorridorBuilding(SidecarGeometry.encodeMeters(points.xs, points.ys), height)
            return Budgeted(building, SidecarJson.encodeToBytes(building).size + 1)
        }
    }

    companion object {
        private const val MIN_AREA = 1.0
        private val DRAW_ORDER = listOf(
            CorridorRoadClass.PATH,
            CorridorRoadClass.MINOR,
            CorridorRoadClass.MEDIUM,
            CorridorRoadClass.MAJOR,
        )
    }
}

internal class IntPoints(val xs: IntArray, val ys: IntArray) {
    val size: Int get() = xs.size

    fun minDistanceToOrigin(): Double {
        if (size == 1) return sqrt(xs[0].toDouble() * xs[0] + ys[0].toDouble() * ys[0])
        var best = Double.MAX_VALUE
        for (i in 0 until size - 1) {
            val d = SidecarGeometry.segmentDistance(
                0.0, 0.0, xs[i].toDouble(), ys[i].toDouble(), xs[i + 1].toDouble(), ys[i + 1].toDouble(),
            )
            if (d < best) best = d
        }
        return best
    }

    fun signedArea(): Double = CorridorGeometry.signedArea(
        DoubleArray(size) { xs[it].toDouble() },
        DoubleArray(size) { ys[it].toDouble() },
    )
}

internal data class Box(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
    fun intersect(other: Box): Box? {
        val b = Box(max(minX, other.minX), max(minY, other.minY), min(maxX, other.maxX), min(maxY, other.maxY))
        return if (b.minX < b.maxX && b.minY < b.maxY) b else null
    }
}

internal class TileRange(val minX: Int, val minY: Int, val maxX: Int, val maxY: Int) {
    val count: Int get() = (maxX - minX + 1) * (maxY - minY + 1)

    companion object {
        fun covering(z: Int, west: Double, south: Double, east: Double, north: Double): TileRange {
            val n = 1 shl z
            fun tileX(lon: Double) = floor((lon + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
            fun tileY(lat: Double): Int {
                val rad = lat * PI / 180.0
                return floor((1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * n).toInt().coerceIn(0, n - 1)
            }
            return TileRange(tileX(west), tileY(north), tileX(east), tileY(south))
        }
    }
}

// Web-mercator tile-local units to local east/north meters; north is up, so tile y is flipped here.
internal class TileFrame(private val z: Int, private val x: Int, private val y: Int, private val projection: LocalMetricProjection) {
    private val n = (1L shl z).toDouble()

    val box: Box = Box(
        minX = east(0, 1),
        minY = north(1, 1),
        maxX = east(1, 1),
        maxY = north(0, 1),
    )

    fun east(px: Int, extent: Int): Double {
        val lon = (x + px.toDouble() / extent) / n * 360.0 - 180.0
        return projection.eastMeters(lon)
    }

    fun north(py: Int, extent: Int): Double {
        val fy = (y + py.toDouble() / extent) / n
        val lat = atan(sinh(PI * (1.0 - 2.0 * fy))) * 180.0 / PI
        return projection.northMeters(lat)
    }

    fun project(flat: IntArray, extent: Int): Pair<DoubleArray, DoubleArray> {
        val count = flat.size / 2
        val xs = DoubleArray(count) { east(flat[it * 2], extent) }
        val ys = DoubleArray(count) { north(flat[it * 2 + 1], extent) }
        return xs to ys
    }
}

internal object CorridorGeometry {

    // MVT 2.1 marks exteriors by positive tile-space area; following the first ring's sign also tolerates flipped writers.
    fun exteriorRings(parts: List<IntArray>): List<IntArray> {
        var exteriorSign = 0
        val out = ArrayList<IntArray>()
        for (ring in parts) {
            if (ring.size < 6) continue
            val area = tileSignedArea(ring)
            if (area == 0L) continue
            val sign = if (area > 0) 1 else -1
            if (exteriorSign == 0) exteriorSign = sign
            if (sign == exteriorSign) out.add(ring)
        }
        return out
    }

    // Twice the surveyor's-formula area, in tile units with y pointing down.
    fun tileSignedArea(flat: IntArray): Long {
        val count = flat.size / 2
        var sum = 0L
        for (i in 0 until count) {
            val j = (i + 1) % count
            sum += flat[i * 2].toLong() * flat[j * 2 + 1] - flat[j * 2].toLong() * flat[i * 2 + 1]
        }
        return sum
    }

    fun signedArea(xs: DoubleArray, ys: DoubleArray): Double {
        var sum = 0.0
        for (i in xs.indices) {
            val j = (i + 1) % xs.size
            sum += xs[i] * ys[j] - xs[j] * ys[i]
        }
        return sum / 2.0
    }

    fun centroid(xs: DoubleArray, ys: DoubleArray): Pair<Double, Double> {
        var a = 0.0
        var cx = 0.0
        var cy = 0.0
        for (i in xs.indices) {
            val j = (i + 1) % xs.size
            val cross = xs[i] * ys[j] - xs[j] * ys[i]
            a += cross
            cx += (xs[i] + xs[j]) * cross
            cy += (ys[i] + ys[j]) * cross
        }
        if (abs(a) < 1e-9) return xs.average() to ys.average()
        return cx / (3.0 * a) to cy / (3.0 * a)
    }

    // Liang-Barsky per segment; a line that leaves and re-enters the box becomes separate runs.
    fun clipPolyline(xs: DoubleArray, ys: DoubleArray, box: Box, emit: (DoubleArray, DoubleArray) -> Unit) {
        val runX = ArrayList<Double>()
        val runY = ArrayList<Double>()
        fun flush() {
            if (runX.size >= 2) emit(runX.toDoubleArray(), runY.toDoubleArray())
            runX.clear()
            runY.clear()
        }
        for (i in 0 until xs.size - 1) {
            val x0 = xs[i]
            val y0 = ys[i]
            val dx = xs[i + 1] - x0
            val dy = ys[i + 1] - y0
            var t0 = 0.0
            var t1 = 1.0
            var visible = true
            val p = doubleArrayOf(-dx, dx, -dy, dy)
            val q = doubleArrayOf(x0 - box.minX, box.maxX - x0, y0 - box.minY, box.maxY - y0)
            for (k in 0 until 4) {
                if (p[k] == 0.0) {
                    if (q[k] < 0) {
                        visible = false
                        break
                    }
                    continue
                }
                val r = q[k] / p[k]
                if (p[k] < 0) {
                    if (r > t1) {
                        visible = false
                        break
                    }
                    if (r > t0) t0 = r
                } else {
                    if (r < t0) {
                        visible = false
                        break
                    }
                    if (r < t1) t1 = r
                }
            }
            if (!visible) {
                flush()
                continue
            }
            if (runX.isNotEmpty() && t0 > 0.0) flush()
            if (runX.isEmpty()) {
                runX.add(clampX(x0 + t0 * dx, box))
                runY.add(clampY(y0 + t0 * dy, box))
            }
            runX.add(clampX(x0 + t1 * dx, box))
            runY.add(clampY(y0 + t1 * dy, box))
            if (t1 < 1.0) flush()
        }
        flush()
    }

    // Sutherland-Hodgman against the four box edges; the result is an open ring.
    fun clipRing(xs: DoubleArray, ys: DoubleArray, box: Box): Pair<DoubleArray, DoubleArray> {
        if (xs.isEmpty()) return xs to ys
        val bminX = xs.min()
        val bmaxX = xs.max()
        val bminY = ys.min()
        val bmaxY = ys.max()
        if (bminX >= box.minX && bmaxX <= box.maxX && bminY >= box.minY && bmaxY <= box.maxY) return xs to ys
        if (bmaxX < box.minX || bminX > box.maxX || bmaxY < box.minY || bminY > box.maxY) return DoubleArray(0) to DoubleArray(0)
        var curX = xs.toList()
        var curY = ys.toList()
        for (edge in 0 until 4) {
            if (curX.isEmpty()) break
            val outX = ArrayList<Double>(curX.size + 4)
            val outY = ArrayList<Double>(curY.size + 4)
            var prevX = curX.last()
            var prevY = curY.last()
            var prevIn = inside(edge, prevX, prevY, box)
            for (i in curX.indices) {
                val cx = curX[i]
                val cy = curY[i]
                val curIn = inside(edge, cx, cy, box)
                if (curIn != prevIn) {
                    val (ix, iy) = intersect(edge, prevX, prevY, cx, cy, box)
                    outX.add(ix)
                    outY.add(iy)
                }
                if (curIn) {
                    outX.add(cx)
                    outY.add(cy)
                }
                prevX = cx
                prevY = cy
                prevIn = curIn
            }
            curX = outX
            curY = outY
        }
        return curX.toDoubleArray() to curY.toDoubleArray()
    }

    private fun inside(edge: Int, x: Double, y: Double, box: Box): Boolean = when (edge) {
        0 -> x >= box.minX
        1 -> x <= box.maxX
        2 -> y >= box.minY
        else -> y <= box.maxY
    }

    private fun intersect(edge: Int, ax: Double, ay: Double, bx: Double, by: Double, box: Box): Pair<Double, Double> {
        return when (edge) {
            0, 1 -> {
                val bound = if (edge == 0) box.minX else box.maxX
                val t = (bound - ax) / (bx - ax)
                bound to clampY(ay + t * (by - ay), box)
            }
            else -> {
                val bound = if (edge == 2) box.minY else box.maxY
                val t = (bound - ay) / (by - ay)
                clampX(ax + t * (bx - ax), box) to bound
            }
        }
    }

    private fun clampX(x: Double, box: Box) = x.coerceIn(box.minX, box.maxX)

    private fun clampY(y: Double, box: Box) = y.coerceIn(box.minY, box.maxY)

    // Douglas-Peucker keep-flags; a closed ring is simplified as a loop back to its first vertex.
    fun simplify(xs: DoubleArray, ys: DoubleArray, tolerance: Double, closed: Boolean = false): BooleanArray {
        val count = xs.size
        if (count <= 2) return BooleanArray(count) { true }
        val total = if (closed) count + 1 else count
        val px = if (closed) DoubleArray(total) { xs[it % count] } else xs
        val py = if (closed) DoubleArray(total) { ys[it % count] } else ys
        val keep = BooleanArray(total)
        keep[0] = true
        keep[total - 1] = true
        val stack = ArrayList<Long>()
        stack.add(pack(0, total - 1))
        while (stack.isNotEmpty()) {
            val packed = stack.removeAt(stack.lastIndex)
            val start = (packed ushr 32).toInt()
            val end = packed.toInt()
            var maxDist = -1.0
            var maxIndex = -1
            for (i in start + 1 until end) {
                val d = SidecarGeometry.segmentDistance(px[i], py[i], px[start], py[start], px[end], py[end])
                if (d > maxDist) {
                    maxDist = d
                    maxIndex = i
                }
            }
            if (maxIndex >= 0 && maxDist > tolerance) {
                keep[maxIndex] = true
                stack.add(pack(start, maxIndex))
                stack.add(pack(maxIndex, end))
            }
        }
        return if (closed) keep.copyOf(count) else keep
    }

    private fun pack(a: Int, b: Int): Long = (a.toLong() shl 32) or (b.toLong() and 0xFFFFFFFFL)

    // Rounds kept vertices to whole meters and drops the duplicates rounding creates.
    fun roundPoints(xs: DoubleArray, ys: DoubleArray, keep: BooleanArray, closed: Boolean): IntPoints {
        val outX = ArrayList<Int>(xs.size)
        val outY = ArrayList<Int>(ys.size)
        for (i in xs.indices) {
            if (!keep[i]) continue
            val ix = xs[i].roundToInt()
            val iy = ys[i].roundToInt()
            if (outX.isNotEmpty() && outX[outX.lastIndex] == ix && outY[outY.lastIndex] == iy) continue
            outX.add(ix)
            outY.add(iy)
        }
        if (closed) {
            while (outX.size > 1 && outX[outX.lastIndex] == outX[0] && outY[outY.lastIndex] == outY[0]) {
                outX.removeAt(outX.lastIndex)
                outY.removeAt(outY.lastIndex)
            }
        }
        return IntPoints(outX.toIntArray(), outY.toIntArray())
    }
}
