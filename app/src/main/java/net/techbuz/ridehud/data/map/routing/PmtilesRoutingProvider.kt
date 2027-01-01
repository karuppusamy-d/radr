package net.techbuz.ridehud.data.map.routing

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.map.OfflineMapCoverage
import net.techbuz.ridehud.data.map.pmtiles.ArchiveKey
import net.techbuz.ridehud.data.map.pmtiles.MvtDecoder
import net.techbuz.ridehud.data.map.pmtiles.MvtGeomType
import net.techbuz.ridehud.data.map.pmtiles.MvtLayer
import net.techbuz.ridehud.data.map.pmtiles.OpenArchive
import net.techbuz.ridehud.data.map.pmtiles.PmtilesArchivePool
import net.techbuz.ridehud.data.map.pmtiles.PmtilesHeader
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.domain.navigation.joinLegs
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// Routes on the road network inside the installed .pmtiles regions, so riders get real streets with no network or API key.
class PmtilesRoutingProvider(
    sharedCoverage: OfflineMapCoverage? = null,
    private val regionFiles: () -> List<File>,
    private val context: Context? = null,
) : RoutingProvider, Closeable {

    private fun msg(resId: Int, fallback: String): String =
        context?.let(AppLocales::localizedContext)?.getString(resId) ?: fallback

    private val coverage = sharedCoverage ?: OfflineMapCoverage(regionFiles)
    private val mutex = Mutex()
    private val pool = PmtilesArchivePool()
    private var cached: CachedGraph? = null

    override suspend fun computeRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationLabel: String,
        profile: RiderProfile,
        originHeadingDegrees: Double?,
        rideStyle: RideStyle,
        stops: List<RouteStop>,
        avoid: RouteAvoid,
    ): Result<NavigationRoute> = withContext(Dispatchers.Default) {
        try {
            Result.success(
                mutex.withLock {
                    val ends = stops + RouteStop(destination, destinationLabel)
                    // Riders cannot see or change the highway switch for a bicycle, so a choice made for a motorcycle must not count.
                    val legs = ends.mapIndexed { i, end ->
                        val from = if (i == 0) origin else ends[i - 1].point
                        // The rider pulls over at a stop, so they can leave it either way.
                        routeLocked(from, end.point, end.label, profile, originHeadingDegrees.takeIf { i == 0 }, avoid.highways && profile != RiderProfile.BICYCLE)
                    }
                    joinLegs(legs, stops).copy(avoid = avoid, tollsUnchecked = avoid.tolls && profile != RiderProfile.BICYCLE)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } catch (e: OutOfMemoryError) {
            // Dense roads can outgrow memory below the tile limit; the half-built graph is already unreachable here.
            Result.failure(IllegalStateException(msg(R.string.routing_destination_too_far, "Destination is too far for offline routing"), e))
        }
    }

    // Waits for a running route, which would otherwise lose its tiles halfway.
    suspend fun reset() = mutex.withLock { close() }

    override fun close() {
        pool.close()
        cached = null
    }

    private suspend fun routeLocked(origin: GeoPoint, destination: GeoPoint, label: String, profile: RiderProfile, heading: Double?, avoidHighways: Boolean): NavigationRoute {
        val archives = archivesFor(origin, destination)
        if (archives.isEmpty()) {
            throw IllegalStateException(msg(R.string.routing_outside_installed_maps, "Start or destination is outside the installed offline maps"))
        }
        val key = archives.map { it.key }
        val ox = WorldUnits.x(origin.longitude)
        val oy = WorldUnits.y(origin.latitude)
        val dx = WorldUnits.x(destination.longitude)
        val dy = WorldUnits.y(destination.latitude)
        val straightM = haversineMeters(origin, destination)
        val marginM = (straightM * MARGIN_FRACTION + MIN_MARGIN_M).coerceAtMost(MAX_MARGIN_M)
        val mpu = WorldUnits.metersPerUnit((oy + dy) / 2)

        var z = min(PREFERRED_ZOOM, archives.minOf { it.archive.header.maxZoom })
        var tiles = RoutingCorridor.tiles(z, ox, oy, dx, dy, marginM / mpu)
        while (tiles.size > MAX_TILES && z > MIN_ZOOM) {
            z -= 1
            tiles = RoutingCorridor.tiles(z, ox, oy, dx, dy, marginM / mpu)
        }
        if (z < max(MIN_ZOOM, archives.maxOf { it.archive.header.minZoom }) || tiles.size > MAX_TILES) {
            throw IllegalStateException(msg(R.string.routing_destination_too_far, "Destination is too far for offline routing"))
        }

        // Every street along a long trip outgrows a small phone's memory, and only the ends need them.
        val nearEnds = RoutingCorridor.near(tiles, z, ox, oy, dx, dy, DETAIL_RADIUS_M / mpu)
        val isLong = straightM >= THROUGH_ROADS_FROM_M
        suspend fun routeWith(detail: Set<Long>): NavigationRoute? {
            val graph = cached?.takeIf { it.key == key && it.zoom == z && it.tiles.containsAll(tiles) && it.detailed.containsAll(detail) }
                ?: buildGraph(key, archives, z, tiles, detail).also { cached = it }
            return graph.router.route(ox, oy, dx, dy, profile, heading, avoidHighways)?.let { graph.router.toNavigationRoute(it, label, profile) }
        }
        val route = if (isLong) {
            routeWith(nearEnds) ?: routeWith(tiles)
        } else {
            try {
                routeWith(tiles)
            } catch (e: OutOfMemoryError) {
                // A dense city can outgrow a small phone well below the long-trip distance. The full graph would also pass for the smaller one.
                cached = null
                routeWith(nearEnds)
            }
        }
        return route ?: throw IllegalStateException(msg(R.string.routing_no_road_route_offline, "No road route found in the offline map"))
    }

    // Tiles outside the detailed ones only contribute through roads.
    private suspend fun buildGraph(key: List<ArchiveKey>, archives: List<OpenArchive>, z: Int, tiles: Set<Long>, detailed: Set<Long>): CachedGraph {
        // Drop the previous graph first; two corridors of a large city do not fit comfortably in memory together.
        cached = null
        val lines = ArrayList<RoadLine>()
        val restrictions = ArrayList<TurnRestriction>()
        var extent = DEFAULT_EXTENT
        for (tile in tiles) {
            coroutineContext.ensureActive()
            val x = (tile ushr 32).toInt()
            val y = (tile and 0xFFFFFFFFL).toInt()
            for (open in archivesForTile(archives, z, x, y)) {
                val bytes = open.archive.readTile(z, x, y) ?: continue
                val decoded = MvtDecoder.decode(bytes, ROAD_LAYERS)
                decoded.layer(TurnRestrictionReader.LAYER)?.let { TurnRestrictionReader.read(it, z, x, y, restrictions) }
                val layer = decoded.layer(ROAD_LAYER) ?: continue
                extent = layer.extent
                PmtilesRoadReader.read(layer, z, x, y, lines, throughRoadsOnly = tile !in detailed)
            }
        }
        coroutineContext.ensureActive()
        val scale = WorldUnits.unitsPerTile(z) / extent
        val graph = RoadGraphBuilder(
            lines = lines,
            vertexTolerance = RoadGraphBuilder.DEFAULT_VERTEX_TOLERANCE * max(1.0, scale),
            endpointTolerance = max(RoadGraphBuilder.DEFAULT_ENDPOINT_TOLERANCE, 4.0 * scale),
            mergeTolerance = RoadGraphBuilder.DEFAULT_MERGE_TOLERANCE * max(1.0, scale),
        ).build()
        return CachedGraph(key, z, tiles, detailed, OfflineRouter(graph, restrictions))
    }

    // One region that holds both ends is enough; a trip between regions reads every one of them.
    private fun archivesFor(origin: GeoPoint, destination: GeoPoint): List<OpenArchive> {
        val atOrigin = coverage.filesCovering(origin)
        val atDestination = coverage.filesCovering(destination)
        if (atOrigin.isEmpty() || atDestination.isEmpty()) return emptyList()
        atOrigin.filter { it in atDestination }.firstNotNullOfOrNull(::openRoads)?.let { return listOf(it) }
        val all = regionFiles().mapNotNull(::openRoads)
        val usable = all.map { it.file }
        return if (atOrigin.any { it in usable } && atDestination.any { it in usable }) all else emptyList()
    }

    private fun openRoads(file: File): OpenArchive? =
        pool.open(file)?.takeIf { it.archive.header.tileType == PmtilesHeader.TILE_TYPE_MVT && it.archive.header.maxZoom >= MIN_ZOOM }

    // Regions overlap by a few kilometres; reading a shared tile twice would lay every road down twice.
    private fun archivesForTile(archives: List<OpenArchive>, z: Int, x: Int, y: Int): List<OpenArchive> {
        if (archives.size == 1) return archives
        val files = coverage.filesForTile(z, x, y)
        return archives.filter { it.file in files }
    }

    private class CachedGraph(val key: List<ArchiveKey>, val zoom: Int, val tiles: Set<Long>, val detailed: Set<Long>, val router: OfflineRouter)

    companion object {
        private const val ROAD_LAYER = "roads"
        private val ROAD_LAYERS = setOf(ROAD_LAYER, TurnRestrictionReader.LAYER)
        private const val DEFAULT_EXTENT = 4096
        // z14 is the lowest Protomaps zoom that still carries oneway and residential streets.
        const val MIN_ZOOM = 14
        const val PREFERRED_ZOOM = 15
        const val MAX_TILES = 1_600
        private const val THROUGH_ROADS_FROM_M = 30_000.0
        private const val DETAIL_RADIUS_M = 5_000.0
        private const val MARGIN_FRACTION = 0.3
        private const val MIN_MARGIN_M = 2_000.0
        private const val MAX_MARGIN_M = 10_000.0

        internal fun haversineMeters(a: GeoPoint, b: GeoPoint): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(b.latitude - a.latitude)
            val dLon = Math.toRadians(b.longitude - a.longitude)
            val h = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) * sin(dLon / 2) * sin(dLon / 2)
            return 2.0 * r * atan2(sqrt(h), sqrt(1.0 - h))
        }
    }
}

// Tiles whose centre lies within the margin of the straight origin-destination line: a capsule, not the full bounding box.
internal object RoutingCorridor {
    fun tiles(z: Int, ox: Double, oy: Double, dx: Double, dy: Double, marginUnits: Double): Set<Long> {
        val size = WorldUnits.unitsPerTile(z)
        val n = 1 shl z
        val reach = marginUnits + size * 0.7072
        val x0 = floor((min(ox, dx) - marginUnits) / size).toInt().coerceIn(0, n - 1)
        val x1 = floor((max(ox, dx) + marginUnits) / size).toInt().coerceIn(0, n - 1)
        val y0 = floor((min(oy, dy) - marginUnits) / size).toInt().coerceIn(0, n - 1)
        val y1 = floor((max(oy, dy) + marginUnits) / size).toInt().coerceIn(0, n - 1)
        val out = LinkedHashSet<Long>()
        for (x in x0..x1) {
            for (y in y0..y1) {
                val cx = (x + 0.5) * size
                val cy = (y + 0.5) * size
                if (distanceToSegment(cx, cy, ox, oy, dx, dy) <= reach) out.add((x.toLong() shl 32) or y.toLong())
            }
        }
        return out
    }

    // Tiles whose centre lies within the radius of either end.
    fun near(tiles: Set<Long>, z: Int, ox: Double, oy: Double, dx: Double, dy: Double, radiusUnits: Double): Set<Long> {
        val size = WorldUnits.unitsPerTile(z)
        return tiles.filterTo(HashSet()) { tile ->
            val cx = ((tile ushr 32).toInt() + 0.5) * size
            val cy = ((tile and 0xFFFFFFFFL).toInt() + 0.5) * size
            min(hypot(cx - ox, cy - oy), hypot(cx - dx, cy - dy)) <= radiusUnits
        }
    }

    private fun distanceToSegment(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val ex = bx - ax
        val ey = by - ay
        val lenSq = ex * ex + ey * ey
        val t = if (lenSq <= 0.0) 0.0 else (((px - ax) * ex + (py - ay) * ey) / lenSq).coerceIn(0.0, 1.0)
        return hypot(px - (ax + t * ex), py - (ay + t * ey))
    }
}

// Protomaps v4 roads layer to world-unit RoadLines, clipped to the tile's own square so tile buffers do not duplicate roads.
internal object PmtilesRoadReader {
    fun read(layer: MvtLayer, z: Int, tileX: Int, tileY: Int, out: MutableList<RoadLine>, throughRoadsOnly: Boolean = false) {
        val keys = layer.keys
        val kindKey = keys.indexOf("kind")
        if (kindKey < 0) return
        val detailKey = keys.indexOf("kind_detail")
        val nameKey = keys.indexOf("name")
        val refKey = keys.indexOf("ref")
        val onewayKey = keys.indexOf("oneway")
        val accessKey = keys.indexOf("access")
        val bridgeKey = keys.indexOf("is_bridge")
        val tunnelKey = keys.indexOf("is_tunnel")
        val unit = WorldUnits.unitsPerTile(z) / layer.extent
        val originX = tileX * WorldUnits.unitsPerTile(z)
        val originY = tileY * WorldUnits.unitsPerTile(z)
        val extent = layer.extent.toDouble()
        for (feature in layer.features) {
            if (feature.type != MvtGeomType.LINESTRING) continue
            var kind: Any? = null
            var detail: Any? = null
            var name: Any? = null
            var ref: Any? = null
            var oneway: Any? = null
            var access: Any? = null
            var layered = false
            val tags = feature.tags
            var i = 0
            while (i + 1 < tags.size) {
                val value = layer.values.getOrNull(tags[i + 1])
                when (tags[i]) {
                    kindKey -> kind = value
                    detailKey -> detail = value
                    nameKey -> name = value
                    refKey -> ref = value
                    onewayKey -> oneway = value
                    accessKey -> access = value
                    bridgeKey, tunnelKey -> if (value == true || value == "yes") layered = true
                }
                i += 2
            }
            val roadClass = RoadClass.of(kind as? String, detail as? String) ?: continue
            if (throughRoadsOnly && !roadClass.isThroughRoad) continue
            if (access == "no" || access == "private") continue
            val direction = when (oneway) {
                "yes", "true", "1", true -> 1
                "-1", "reverse" -> -1
                else -> 0
            }
            val label = (name as? String)?.takeIf { it.isNotBlank() } ?: (ref as? String)?.takeIf { it.isNotBlank() }
            for (part in feature.parts) {
                clip(part, extent) { xs, ys ->
                    for (k in xs.indices) {
                        xs[k] = originX + xs[k] * unit
                        ys[k] = originY + ys[k] * unit
                    }
                    out.add(RoadLine(xs, ys, roadClass, label, direction, layered))
                }
            }
        }
    }

    // Liang-Barsky against [0, extent]; points on the edge count as inside so neighbours meet at the same line.
    internal fun clip(flat: IntArray, extent: Double, emit: (DoubleArray, DoubleArray) -> Unit) {
        val n = flat.size / 2
        if (n < 2) return
        val xs = DoubleBuilder()
        val ys = DoubleBuilder()
        fun flush() {
            if (xs.size >= 2) emit(xs.toArray(), ys.toArray())
            xs.clear()
            ys.clear()
        }
        val p = DoubleArray(4)
        val q = DoubleArray(4)
        for (k in 0 until n - 1) {
            val x0 = flat[k * 2].toDouble()
            val y0 = flat[k * 2 + 1].toDouble()
            val x1 = flat[k * 2 + 2].toDouble()
            val y1 = flat[k * 2 + 3].toDouble()
            val ddx = x1 - x0
            val ddy = y1 - y0
            if (ddx == 0.0 && ddy == 0.0) continue
            p[0] = -ddx
            p[1] = ddx
            p[2] = -ddy
            p[3] = ddy
            q[0] = x0
            q[1] = extent - x0
            q[2] = y0
            q[3] = extent - y0
            var t0 = 0.0
            var t1 = 1.0
            var inside = true
            for (e in 0 until 4) {
                if (p[e] == 0.0) {
                    if (q[e] < 0.0) inside = false
                } else {
                    val r = q[e] / p[e]
                    if (p[e] < 0.0) {
                        if (r > t1) inside = false else if (r > t0) t0 = r
                    } else {
                        if (r < t0) inside = false else if (r < t1) t1 = r
                    }
                }
                if (!inside) break
            }
            if (!inside || t1 <= t0) {
                flush()
                continue
            }
            if (xs.size > 0 && t0 > 0.0) flush()
            if (xs.size == 0) {
                xs.add(x0 + t0 * ddx)
                ys.add(y0 + t0 * ddy)
            }
            xs.add(x0 + t1 * ddx)
            ys.add(y0 + t1 * ddy)
            if (t1 < 1.0) flush()
        }
        flush()
    }
}
