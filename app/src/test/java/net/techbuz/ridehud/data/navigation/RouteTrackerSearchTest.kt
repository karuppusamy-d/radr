package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

// RouteTracker skips stretches that cannot win. That must never change where a rider is, so it is compared with a search through the whole line.
class RouteTrackerSearchTest {

    private fun GeoPoint.moved(meters: Double, heading: Double) = GeoPoint(
        latitude + meters * cos(heading) / 111_320.0,
        longitude + meters * sin(heading) / (111_320.0 * cos(Math.toRadians(latitude))),
    )

    // Bends, repeated points and stretches ridden back, so that parts of the line are close to each other or on top of each other.
    private fun randomLine(random: Random): List<GeoPoint> {
        val line = mutableListOf(GeoPoint(13.0, 80.2))
        var heading = random.nextDouble(0.0, 2 * Math.PI)
        while (line.size < 150) {
            when (random.nextInt(20)) {
                0 -> line += line.takeLast(random.nextInt(2, 40)).reversed().drop(1)
                1 -> line += line.last()
                2 -> heading += random.nextDouble(-3.0, 3.0)
                else -> {
                    heading += random.nextDouble(-0.3, 0.3)
                    line += line.last().moved(if (random.nextInt(10) == 0) 300.0 else random.nextDouble(0.5, 40.0), heading)
                }
            }
        }
        return line
    }

    @Test
    fun theShortSearchFindsTheSamePlacesAsAFullOne() {
        val random = Random(7)
        repeat(1_500) { n ->
            val line = randomLine(random)
            val short = RouteTracker(line, 45.0)
            val full = FullSearchTracker(line, 45.0)
            var i = 0
            while (i < line.size) {
                // Mostly close to the road, often exactly on it, sometimes far away.
                val off = when (random.nextInt(10)) {
                    in 0..3 -> 0.0
                    9 -> random.nextDouble(0.0, 400.0)
                    else -> random.nextDouble(0.0, 12.0)
                }
                val fix = line[i].moved(off, random.nextDouble(0.0, 2 * Math.PI))
                val expected = full.locate(fix)
                val match = short.locate(fix)
                assertEquals("line $n, fix $i", expected, FullSearchTracker.Match(match.alongMeters, match.offsetMeters, match.onRoute))
                i += random.nextInt(1, 8)
            }
            val turns = List(30) { line[random.nextInt(line.size)].moved(if (random.nextBoolean()) 0.0 else random.nextDouble(0.0, 60.0), random.nextDouble(0.0, 6.0)) }
                .map { RouteManeuver("t", ManeuverType.TURN_LEFT, ManeuverModifier.LEFT, "", it, random.nextInt(3_000)) }
            assertArrayEquals("line $n", full.maneuverPositions(turns), short.maneuverPositions(turns), 0.0)
        }
    }
}

// How RouteTracker searched before it skipped anything. Change it together with the scoring there.
private class FullSearchTracker(private val geometry: List<GeoPoint>, private val offRouteMeters: Double) {

    data class Match(val alongMeters: Double, val offsetMeters: Double, val onRoute: Boolean)

    private class Projection(val along: Double, val offset: Double)

    private val cumulative = DoubleArray(geometry.size)
    val totalMeters: Double

    private var alongMeters = 0.0

    private var furthestMeters = 0.0

    private var matchedOnce = false
    private var lastOnRoutePoint: GeoPoint? = null

    init {
        for (i in 1 until geometry.size) {
            cumulative[i] = cumulative[i - 1] + ReplayNavigationEngine.haversineMeters(geometry[i - 1], geometry[i])
        }
        totalMeters = cumulative.lastOrNull() ?: 0.0
    }

    fun maneuverPositions(maneuvers: List<RouteManeuver>): DoubleArray {
        var floor = 0.0
        return DoubleArray(maneuvers.size) { i ->
            val p = project(maneuvers[i].location, floor - 1.0, Double.POSITIVE_INFINITY)
            val along = if (p != null && p.offset <= MANEUVER_SNAP_M) p.along else maneuvers[i].distanceFromStartMeters.toDouble()
            floor = max(floor, along.coerceAtMost(totalMeters))
            floor
        }
    }

    fun locate(point: GeoPoint): Match {
        val floor = if (matchedOnce) furthestMeters - BACK_WINDOW_M else Double.NEGATIVE_INFINITY
        val moved = lastOnRoutePoint?.let { ReplayNavigationEngine.haversineMeters(it, point) } ?: 0.0
        val aheadLimit = (if (matchedOnce) furthestMeters else 0.0) + FREE_AHEAD_M + 2.0 * moved
        val window = if (matchedOnce) project(point, floor, furthestMeters + AHEAD_WINDOW_M, aheadLimit) else null
        val chosen = if (window != null && window.offset <= offRouteMeters) {
            window
        } else {
            val global = project(point, floor, Double.POSITIVE_INFINITY, aheadLimit)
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

    private fun project(point: GeoPoint, minAlong: Double, maxAlong: Double, aheadLimit: Double = Double.POSITIVE_INFINITY): Projection? {
        if (geometry.isEmpty()) return null
        if (geometry.size == 1) return Projection(0.0, ReplayNavigationEngine.haversineMeters(point, geometry[0]))
        var best: Projection? = null
        var bestInside = false
        var bestScore = Double.POSITIVE_INFINITY
        for (i in 0 until geometry.lastIndex) {
            if (cumulative[i + 1] < minAlong || cumulative[i] > maxAlong) continue
            val a = geometry[i]
            val b = geometry[i + 1]
            val mPerDegLon = M_PER_DEG * cos(Math.toRadians((a.latitude + b.latitude) * 0.5))
            val bx = (b.longitude - a.longitude) * mPerDegLon
            val by = (b.latitude - a.latitude) * M_PER_DEG
            val px = (point.longitude - a.longitude) * mPerDegLon
            val py = (point.latitude - a.latitude) * M_PER_DEG
            val lenSq = bx * bx + by * by
            val span = cumulative[i + 1] - cumulative[i]
            val tMin = if (span > 0.0) ((minAlong - cumulative[i]) / span).coerceIn(0.0, 1.0) else 0.0
            val tMax = if (span > 0.0) ((maxAlong - cumulative[i]) / span).coerceIn(0.0, 1.0) else 1.0
            val t = if (lenSq <= 1e-6) tMin else ((px * bx + py * by) / lenSq).coerceIn(tMin, tMax)
            val dx = px - t * bx
            val dy = py - t * by
            val offset = sqrt(dx * dx + dy * dy)
            val along = cumulative[i] + t * (cumulative[i + 1] - cumulative[i])
            val inside = offset <= offRouteMeters
            val score = if (inside) offset + max(0.0, along - aheadLimit) else offset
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
