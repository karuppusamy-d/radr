package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.domain.navigation.GeoPoint
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

// Where the first value of at least [value] is in a sorted array, or the size when there is none.
internal fun DoubleArray.firstAtLeast(value: Double): Int {
    var from = 0
    var to = size
    while (from < to) {
        val middle = (from + to) ushr 1
        if (this[middle] >= value) to = middle else from = middle + 1
    }
    return from
}

// How far a place is from the route, and how far along the route the closest point is.
data class LineOffset(val offMeters: Double, val alongMeters: Double)

// Neighbouring pieces of the line are one place, which the line can pass more than once. The closest point of each pass, in the order of the line.
internal fun List<LineOffset>.onePerPass(): List<LineOffset> {
    val passes = mutableListOf<MutableList<LineOffset>>()
    for (place in this) {
        if (passes.isEmpty() || place.alongMeters - passes.last().last().alongMeters > ONE_PLACE_METERS) passes += mutableListOf(place) else passes.last() += place
    }
    return passes.map { pass -> pass.minBy { it.offMeters } }
}

private const val ONE_PLACE_METERS = 100.0

// The part of the route still to be ridden. Cut by the distance left, because on a round trip the closest point of the line can be the way back.
internal fun aheadOf(route: List<GeoPoint>, remainingMeters: Int?): List<GeoPoint> {
    if (remainingMeters == null || route.size < 2) return route
    if (remainingMeters <= 0) return route.takeLast(1)
    var left = remainingMeters.toDouble()
    for (i in route.lastIndex downTo 1) {
        val length = ReplayNavigationEngine.haversineMeters(route[i - 1], route[i])
        if (left <= length) {
            val back = if (length == 0.0) 0.0 else left / length
            val here = GeoPoint(
                route[i].latitude + (route[i - 1].latitude - route[i].latitude) * back,
                route[i].longitude + (route[i - 1].longitude - route[i].longitude) * back,
            )
            return listOf(here) + route.drop(i)
        }
        left -= length
    }
    return route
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

    // Every piece of the line between two distances that comes within [maxOffMeters], in the order of the line.
    fun placesNear(place: GeoPoint, maxOffMeters: Double, fromMeters: Double, toMeters: Double): List<LineOffset> {
        val from = fromMeters.coerceAtLeast(0.0)
        val to = toMeters.coerceAtMost(lengthMeters)
        if (line.size < 2 || from > to) return emptyList()
        val lonScale = METERS_PER_DEGREE * cos(Math.toRadians(place.latitude))
        val found = mutableListOf<LineOffset>()
        for (i in along.firstAtLeast(from).coerceAtLeast(1) until line.size) {
            if (along[i - 1] > to) break
            val length = along[i] - along[i - 1]
            if (length == 0.0) continue
            val ax = (line[i - 1].longitude - place.longitude) * lonScale
            val ay = (line[i - 1].latitude - place.latitude) * METERS_PER_DEGREE
            val dx = (line[i].longitude - line[i - 1].longitude) * lonScale
            val dy = (line[i].latitude - line[i - 1].latitude) * METERS_PER_DEGREE
            val t = (-(ax * dx + ay * dy) / (dx * dx + dy * dy)).coerceIn(((from - along[i - 1]) / length).coerceIn(0.0, 1.0), ((to - along[i - 1]) / length).coerceIn(0.0, 1.0))
            val off = hypot(ax + t * dx, ay + t * dy)
            if (off <= maxOffMeters) found += LineOffset(off, along[i - 1] + t * length)
        }
        return found
    }

    // Measured over a few metres, because the points of a line can be very close together.
    fun courseAt(alongMeters: Double): Double = ReplayNavigationEngine.bearingDegrees(
        pointAt((alongMeters - COURSE_REACH_METERS).coerceAtLeast(0.0)), pointAt((alongMeters + COURSE_REACH_METERS).coerceAtMost(lengthMeters)),
    )

    // The rest of the line. At least a metre of it, because a route needs two ends.
    fun after(alongMeters: Double): List<GeoPoint> {
        val from = alongMeters.coerceIn(0.0, (lengthMeters - 1.0).coerceAtLeast(0.0))
        return listOf(pointAt(from)) + line.filterIndexed { i, _ -> along[i] > from }
    }

    // Not longer than the line itself.
    fun between(fromMeters: Double, toMeters: Double): List<GeoPoint> =
        listOf(pointAt(fromMeters)) + line.filterIndexed { i, _ -> along[i] > fromMeters && along[i] < toMeters } + pointAt(toMeters)

    fun pointAt(alongMeters: Double): GeoPoint {
        val i = along.firstAtLeast(alongMeters)
        if (i == line.size) return line.last()
        if (i == 0) return line.first()
        val part = (alongMeters - along[i - 1]) / (along[i] - along[i - 1])
        return GeoPoint(
            line[i - 1].latitude + (line[i].latitude - line[i - 1].latitude) * part,
            line[i - 1].longitude + (line[i].longitude - line[i - 1].longitude) * part,
        )
    }

    // The nearest point of the line itself when one is within [snapMeters]. A distance that was rounded would otherwise land just past it.
    fun pointNear(alongMeters: Double, snapMeters: Double): GeoPoint {
        val next = along.firstAtLeast(alongMeters)
        val nearest = (next - 1..next).filter { it in line.indices }.minBy { abs(along[it] - alongMeters) }
        return if (abs(along[nearest] - alongMeters) <= snapMeters) line[nearest] else pointAt(alongMeters)
    }

    private companion object {
        const val METERS_PER_DEGREE = 111_320.0
        const val COURSE_REACH_METERS = 10.0
    }
}
