package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

// Projects fixes onto the route line and keeps the rider's distance along it, searching near the furthest point reached so loops and parallel carriageways do not make it jump.
// Where several stretches are inside the corridor (a cloverleaf loop crossing its own route, a U-turn), the one just ahead of progress wins over a nearer one further on.
internal class RouteTracker(
    private val geometry: List<GeoPoint>,
    private val offRouteMeters: Double,
    // About where a ride goes on after a restart. Without it the first match on a road ridden twice is the way out.
    private val resumesAtMeters: Double? = null,
) {

    class Match(val alongMeters: Double, val offsetMeters: Double, val onRoute: Boolean)

    private class Projection(val along: Double, val offset: Double)

    private val cumulative = DoubleArray(geometry.size)

    // Of each segment. Equirectangular projection is accurate to well under a metre at road-segment scale.
    private val metersPerDegreeLon = DoubleArray(geometry.size)
    val totalMeters: Double

    var alongMeters = 0.0
        private set

    // Furthest progress so far; matches more than BACK_WINDOW_M behind it are off route, so riding the wrong way cannot drag progress back.
    var furthestMeters = 0.0
        private set

    // Nothing beyond this counts. Without a limit the road home can match before the rider has been to the end of the way out.
    var limitMeters = Double.POSITIVE_INFINITY

    private var matchedOnce = false
    private var lastOnRoutePoint: GeoPoint? = null

    init {
        for (i in 1 until geometry.size) {
            cumulative[i] = cumulative[i - 1] + ReplayNavigationEngine.haversineMeters(geometry[i - 1], geometry[i])
            metersPerDegreeLon[i - 1] = M_PER_DEG * cos(Math.toRadians((geometry[i - 1].latitude + geometry[i].latitude) * 0.5))
        }
        totalMeters = cumulative.lastOrNull() ?: 0.0
    }

    // Distance along the line of each maneuver, in route order and never decreasing.
    fun maneuverPositions(maneuvers: List<RouteManeuver>): DoubleArray {
        var floor = 0.0
        return DoubleArray(maneuvers.size) { i ->
            val p = project(maneuvers[i].location, floor - 1.0, Double.POSITIVE_INFINITY)
            val along = if (p != null && p.offset <= MANEUVER_SNAP_M) p.along else maneuvers[i].distanceFromStartMeters.toDouble()
            floor = max(floor, along.coerceAtMost(totalMeters))
            floor
        }
    }

    // For a ride that goes on after a restart: the rider has been at [alongMeters], so nothing before it counts.
    fun startAt(alongMeters: Double) {
        this.alongMeters = alongMeters
        furthestMeters = alongMeters
    }

    fun locate(point: GeoPoint): Match {
        val floor = if (matchedOnce) furthestMeters - BACK_WINDOW_M else furthestMeters
        // Road distance since the last match is rarely over twice the straight-line distance, so matches further ahead pay for the excess.
        val moved = lastOnRoutePoint?.let { ReplayNavigationEngine.haversineMeters(it, point) } ?: 0.0
        val aheadLimit = furthestMeters + FREE_AHEAD_M + 2.0 * moved
        val window = if (matchedOnce) project(point, floor, minOf(furthestMeters + AHEAD_WINDOW_M, limitMeters), aheadLimit) else null
        val chosen = if (window != null && window.offset <= offRouteMeters) {
            window
        } else {
            val resumed = resumesAtMeters?.takeIf { !matchedOnce }?.let { project(point, floor, limitMeters, aheadLimit, around = it) }
            // The stored distance only tells which time the line comes here. Of that piece the nearest point counts.
            val nearest = resumed?.let { project(point, max(floor, it.along - offRouteMeters), minOf(limitMeters, it.along + offRouteMeters)) }?.takeIf { it.offset < resumed.offset - OVERLAP_MARGIN_M }
            val global = nearest ?: resumed ?: project(point, floor, limitMeters, aheadLimit)
            if (window == null || (global != null && global.offset < window.offset)) global else window
        } ?: return Match(alongMeters, Double.POSITIVE_INFINITY, false)
        val onRoute = chosen.offset <= offRouteMeters
        if (onRoute) {
            alongMeters = chosen.along
            furthestMeters = max(furthestMeters, chosen.along)
            matchedOnce = true
            lastOnRoutePoint = point
        }
        return Match(chosen.along, chosen.offset, onRoute)
    }

    // Best projection in [minAlong, maxAlong]: a match inside the corridor beats one outside it, and inside it the metres beyond aheadLimit, or away from [around], count as offset.
    private fun project(point: GeoPoint, minAlong: Double, maxAlong: Double, aheadLimit: Double = Double.POSITIVE_INFINITY, around: Double? = null): Projection? {
        if (geometry.isEmpty()) return null
        if (geometry.size == 1) return Projection(0.0, ReplayNavigationEngine.haversineMeters(point, geometry[0]))
        var best: Projection? = null
        var bestInside = false
        var bestScore = Double.POSITIVE_INFINITY
        for (i in (cumulative.firstAtLeast(minAlong) - 1).coerceAtLeast(0) until geometry.lastIndex) {
            if (cumulative[i] > maxAlong) break
            // From here on every match would have to be better by a margin that is no longer left.
            if (best != null && bestInside && bestScore <= OVERLAP_MARGIN_M && cumulative[i] - best.along > SAME_PLACE_M) break
            val a = geometry[i]
            val b = geometry[i + 1]
            val mPerDegLon = metersPerDegreeLon[i]
            val bx = (b.longitude - a.longitude) * mPerDegLon
            val by = (b.latitude - a.latitude) * M_PER_DEG
            val px = (point.longitude - a.longitude) * mPerDegLon
            val py = (point.latitude - a.latitude) * M_PER_DEG
            val lenSq = bx * bx + by * by
            // Long segments only partly inside the window may only match on that part.
            val span = cumulative[i + 1] - cumulative[i]
            val tMin = if (span > 0.0) ((minAlong - cumulative[i]) / span).coerceIn(0.0, 1.0) else 0.0
            val tMax = if (span > 0.0) ((maxAlong - cumulative[i]) / span).coerceIn(0.0, 1.0) else 1.0
            val t = if (lenSq <= 1e-6) tMin else ((px * bx + py * by) / lenSq).coerceIn(tMin, tMax)
            val dx = px - t * bx
            val dy = py - t * by
            val offset = sqrt(dx * dx + dy * dy)
            val along = cumulative[i] + t * (cumulative[i + 1] - cumulative[i])
            val inside = offset <= offRouteMeters
            val score = if (inside) offset + (around?.let { abs(along - it) } ?: max(0.0, along - aheadLimit)) else offset
            // A road ridden out and back lies on top of itself, and rounding must not decide that the rider is already returning.
            val margin = if (best != null && along - best.along > SAME_PLACE_M) OVERLAP_MARGIN_M else 0.0
            if (best == null || (inside && !bestInside) || (inside == bestInside && score < bestScore - margin)) {
                best = Projection(along, offset)
                bestInside = inside
                bestScore = score
            }
        }
        return best
    }

    private companion object {
        const val M_PER_DEG = 111_320.0
        const val BACK_WINDOW_M = 60.0
        const val AHEAD_WINDOW_M = 2_000.0
        const val MANEUVER_SNAP_M = 40.0
        const val FREE_AHEAD_M = 50.0
        const val SAME_PLACE_M = 20.0
        const val OVERLAP_MARGIN_M = 1.0
    }
}
