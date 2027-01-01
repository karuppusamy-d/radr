package net.techbuz.ridehud.core.hud

import net.techbuz.ridehud.core.protocol.CorridorPayload
import net.techbuz.ridehud.core.protocol.CorridorRoadClass
import net.techbuz.ridehud.core.protocol.LocalMetricProjection
import net.techbuz.ridehud.core.protocol.SidecarGeometry
import net.techbuz.ridehud.core.protocol.SidecarPolyline

// Identity-equality holders: large arrays must not be deep-compared on every StateFlow emission.
class RadarRoute(
    val sessionId: String,
    val revision: Int,
    val latitudes: DoubleArray,
    val longitudes: DoubleArray,
) {
    val size: Int get() = latitudes.size

    companion object {
        fun decode(sessionId: String, revision: Int, encoded: String?): RadarRoute? {
            if (encoded.isNullOrEmpty()) return null
            val points = runCatching { SidecarPolyline.decodeCoordinates(encoded) }.getOrNull() ?: return null
            if (points.size < 2) return null
            return RadarRoute(
                sessionId = sessionId,
                revision = revision,
                latitudes = DoubleArray(points.size) { points[it].latitude },
                longitudes = DoubleArray(points.size) { points[it].longitude },
            )
        }
    }
}

class RadarLine(val roadClass: CorridorRoadClass, val xs: FloatArray, val ys: FloatArray)

class RadarPolygon(val xs: FloatArray, val ys: FloatArray)

class RadarBuilding(
    val xs: FloatArray,
    val ys: FloatArray,
    val heightMeters: Float,
    val centroidX: Float,
    val centroidY: Float,
)

class RadarCorridor(
    val sessionId: String,
    val sequence: Long,
    val originLatitude: Double,
    val originLongitude: Double,
    val radiusMeters: Int,
    val roads: List<RadarLine>,
    val water: List<RadarPolygon>,
    val buildings: List<RadarBuilding>,
    val hazardXs: FloatArray,
    val hazardYs: FloatArray,
) {
    companion object {
        fun fromPayload(payload: CorridorPayload): RadarCorridor {
            val roads = payload.roads.mapNotNull { line ->
                val pts = decode(line.points) ?: return@mapNotNull null
                if (pts.first.size < 2) null else RadarLine(line.roadClass, pts.first, pts.second)
            }
            val water = payload.water.mapNotNull { ring ->
                val pts = decode(ring) ?: return@mapNotNull null
                if (pts.first.size < 3) null else RadarPolygon(pts.first, pts.second)
            }
            val buildings = payload.buildings.mapNotNull { b ->
                val pts = decode(b.ring) ?: return@mapNotNull null
                if (pts.first.size < 3) return@mapNotNull null
                RadarBuilding(
                    xs = pts.first,
                    ys = pts.second,
                    heightMeters = b.heightMeters.coerceIn(2, 300).toFloat(),
                    centroidX = pts.first.average().toFloat(),
                    centroidY = pts.second.average().toFloat(),
                )
            }
            val hazards = payload.hazards?.let { decode(it) }
            return RadarCorridor(
                sessionId = payload.sessionId,
                sequence = payload.corridorSequence,
                originLatitude = payload.originLatitude,
                originLongitude = payload.originLongitude,
                radiusMeters = payload.radiusMeters,
                roads = roads,
                water = water,
                buildings = buildings,
                hazardXs = hazards?.first ?: FloatArray(0),
                hazardYs = hazards?.second ?: FloatArray(0),
            )
        }

        private fun decode(encoded: String): Pair<FloatArray, FloatArray>? {
            val flat = SidecarPolyline.decodePairs(encoded)
            if (flat.isEmpty() || flat.size % 2 != 0) return null
            val n = flat.size / 2
            return FloatArray(n) { flat[it * 2].toFloat() } to FloatArray(n) { flat[it * 2 + 1].toFloat() }
        }
    }
}

// Route and corridor resolved into one metric frame (x east, y north) so the canvas never touches lat/lon per frame.
class RadarScene internal constructor(
    val projection: LocalMetricProjection,
    val routeXs: FloatArray,
    val routeYs: FloatArray,
    // Corridor geometry is already in this frame because the scene origin is the corridor origin.
    val corridor: RadarCorridor?,
) {
    val hasRoute: Boolean get() = routeXs.size >= 2

    val branches: List<BranchPiece> by lazy(LazyThreadSafetyMode.NONE) {
        if (hasRoute && corridor != null) RouteBranches.find(routeXs, routeYs, corridor) else emptyList()
    }

    fun riderX(longitude: Double): Float = projection.eastMeters(longitude).toFloat()

    fun riderY(latitude: Double): Float = projection.northMeters(latitude).toFloat()

    // Remaining route from the rider's snapped position to the destination, or empty when no route is known.
    fun remainingRoute(px: Float, py: Float): RouteSlice {
        if (!hasRoute) return RouteSlice.EMPTY
        var bestIndex = 0
        var bestT = 0f
        var bestD = Float.MAX_VALUE
        for (i in 0 until routeXs.size - 1) {
            val ax = routeXs[i]
            val ay = routeYs[i]
            val dx = routeXs[i + 1] - ax
            val dy = routeYs[i + 1] - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 <= 1e-6f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
            val cx = ax + dx * t
            val cy = ay + dy * t
            val d = (px - cx) * (px - cx) + (py - cy) * (py - cy)
            if (d < bestD) {
                bestD = d
                bestIndex = i
                bestT = t
            }
        }
        val count = routeXs.size - bestIndex
        val xs = FloatArray(count)
        val ys = FloatArray(count)
        xs[0] = routeXs[bestIndex] + (routeXs[bestIndex + 1] - routeXs[bestIndex]) * bestT
        ys[0] = routeYs[bestIndex] + (routeYs[bestIndex + 1] - routeYs[bestIndex]) * bestT
        for (k in 1 until count) {
            xs[k] = routeXs[bestIndex + k]
            ys[k] = routeYs[bestIndex + k]
        }
        return RouteSlice(xs, ys, kotlin.math.sqrt(bestD), startAt = bestIndex + bestT)
    }

    companion object {
        fun build(route: RadarRoute?, corridor: RadarCorridor?): RadarScene? {
            val originLat: Double
            val originLon: Double
            when {
                corridor != null -> {
                    originLat = corridor.originLatitude
                    originLon = corridor.originLongitude
                }
                route != null -> {
                    originLat = route.latitudes[0]
                    originLon = route.longitudes[0]
                }
                else -> return null
            }
            val projection = LocalMetricProjection(originLat, originLon)
            val xs = route?.let { r -> FloatArray(r.size) { projection.eastMeters(r.longitudes[it]).toFloat() } } ?: FloatArray(0)
            val ys = route?.let { r -> FloatArray(r.size) { projection.northMeters(r.latitudes[it]).toFloat() } } ?: FloatArray(0)
            return RadarScene(projection, xs, ys, corridor)
        }

        // Keeps the heading stable while stopped, when GPS bearing is noise.
        fun smoothHeading(previousDeg: Float, nextDeg: Float, fraction: Float): Float {
            val delta = SidecarGeometry.headingDelta(previousDeg.toDouble(), nextDeg.toDouble()).toFloat()
            return SidecarGeometry.normalizeHeading((previousDeg + delta * fraction).toDouble()).toFloat()
        }
    }
}

class RouteSlice(val xs: FloatArray, val ys: FloatArray, val offRouteMeters: Float, val startAt: Float = 0f) {
    val isEmpty: Boolean get() = xs.size < 2

    companion object {
        val EMPTY = RouteSlice(FloatArray(0), FloatArray(0), 0f)
    }
}
