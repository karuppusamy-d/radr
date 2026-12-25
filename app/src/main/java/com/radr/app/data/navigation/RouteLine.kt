package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import kotlin.math.cos
import kotlin.math.hypot

// How far a place is from the route, and how far along the route the closest point is.
data class LineOffset(val offMeters: Double, val alongMeters: Double)

// The part of the route still to be ridden.
internal fun aheadOf(route: List<GeoPoint>, here: GeoPoint): List<GeoPoint> {
    val closest = route.indices.minByOrNull { ReplayNavigationEngine.haversineMeters(route[it], here) } ?: return route
    return route.drop(closest)
}

// Measures places against a planned line. Flat geometry per segment is exact enough at the few kilometres that matter here.
internal class RouteLine(points: List<GeoPoint>) {
    private val line = points
    private val along = DoubleArray(points.size).also { sum ->
        for (i in 1 until points.size) sum[i] = sum[i - 1] + ReplayNavigationEngine.haversineMeters(points[i - 1], points[i])
    }
    val lengthMeters: Double get() = along.lastOrNull() ?: 0.0

    fun offsetOf(place: GeoPoint): LineOffset {
        if (line.size == 1) return LineOffset(ReplayNavigationEngine.haversineMeters(line[0], place), 0.0)
        val lonScale = METERS_PER_DEGREE * cos(Math.toRadians(place.latitude))
        fun x(p: GeoPoint) = (p.longitude - place.longitude) * lonScale
        fun y(p: GeoPoint) = (p.latitude - place.latitude) * METERS_PER_DEGREE
        var best = Double.MAX_VALUE
        var bestAlong = 0.0
        for (i in 1 until line.size) {
            val ax = x(line[i - 1])
            val ay = y(line[i - 1])
            val dx = x(line[i]) - ax
            val dy = y(line[i]) - ay
            val lengthSquared = dx * dx + dy * dy
            val t = if (lengthSquared == 0.0) 0.0 else (-(ax * dx + ay * dy) / lengthSquared).coerceIn(0.0, 1.0)
            val off = hypot(ax + t * dx, ay + t * dy)
            if (off < best) {
                best = off
                bestAlong = along[i - 1] + t * (along[i] - along[i - 1])
            }
        }
        return LineOffset(best, bestAlong)
    }

    // Places to look around so that nothing near the line is missed, at most [max] of them.
    fun samples(everyMeters: Double, max: Int): List<GeoPoint> {
        if (line.size < 2) return line
        val count = (lengthMeters / everyMeters).toInt().plus(2).coerceAtMost(max)
        var i = 0
        return List(count) { n ->
            val target = lengthMeters * n / (count - 1)
            while (i < line.lastIndex && along[i] < target) i++
            line[i]
        }.distinct()
    }

    private companion object {
        const val METERS_PER_DEGREE = 111_320.0
    }
}
