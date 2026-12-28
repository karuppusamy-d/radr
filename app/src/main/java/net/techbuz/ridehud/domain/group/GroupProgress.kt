package net.techbuz.ridehud.domain.group

import net.techbuz.ridehud.data.navigation.LineOffset
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine.Companion.bearingDegrees
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine.Companion.haversineMeters
import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import kotlin.math.abs

// How far a rider is along the shared line, whatever route their directions are on. Unlike RouteTracker it follows a rider who turns around, so it does not mistake the way back for the way out.
internal class GroupProgress(private val line: RouteLine, startMeters: Double? = null) {
    // [isForward] when the rider goes the way the line goes. False also while that is not known.
    class Match(val alongMeters: Double, val offMeters: Double, val isForward: Boolean)

    // The last place on the line, also while the rider is away from it. Null before the first match.
    var alongMeters: Double? = startMeters?.coerceIn(0.0, line.lengthMeters)
        private set

    private var lastPoint: GeoPoint? = alongMeters?.let(line::pointAt)

    // Metres ridden since the last match, up to the newest point of [trail].
    private var riddenMeters = 0.0

    // Far enough apart that a standing rider's GPS noise neither adds distance nor gives a direction.
    private val trail = ArrayDeque<GeoPoint>()

    // Null when no part of the line that the rider can have reached is near. Places after [upToMeters] do not count.
    fun locate(point: GeoPoint, upToMeters: Double = Double.MAX_VALUE): Match? {
        val sinceTrail = trail.lastOrNull()?.let { haversineMeters(it, point) } ?: 0.0
        val course = course(point)
        val last = alongMeters
        val found = if (last == null) {
            first(point, course, upToMeters)
        } else {
            val reach = 2 * maxOf(riddenMeters + sinceTrail, lastPoint?.let { haversineMeters(it, point) } ?: 0.0) + FREE_METERS
            nearest(line.placesNear(point, ON_LINE_METERS, last - reach, minOf(last + reach, upToMeters)), course, last)
        }
        if (trail.isEmpty() || sinceTrail >= TRAIL_STEP_METERS) {
            riddenMeters += sinceTrail
            trail.addLast(point)
            if (trail.size > TRAIL_POINTS) trail.removeFirst()
        }
        if (found != null) {
            alongMeters = found.alongMeters
            lastPoint = point
            riddenMeters = 0.0
        }
        return found
    }

    // Somebody can start along the way. A rider who stands has no direction, so away from the meeting point it waits for one.
    private fun first(point: GeoPoint, course: Double?, upToMeters: Double): Match? {
        nearest(line.placesNear(point, ON_LINE_METERS, 0.0, minOf(FREE_METERS, upToMeters)), course, 0.0)?.let { return it }
        return if (course == null) null else nearest(line.placesNear(point, ON_LINE_METERS, 0.0, upToMeters), course, 0.0)
    }

    // The way out and the way back can be one road. The direction tells them apart, and then the nearest to where the rider was counts.
    private fun nearest(places: List<LineOffset>, course: Double?, last: Double): Match? {
        val forward = if (course == null) emptyList() else places.filter { turn(course, line.courseAt(it.alongMeters)) < SAME_DIRECTION_DEGREES }
        val candidates = forward.ifEmpty { places }
        if (candidates.isEmpty()) return null
        // Neighbouring pieces of the line are one place, and the closest point of it is where the rider is.
        val passes = mutableListOf(mutableListOf(candidates.first()))
        for (place in candidates.drop(1)) {
            if (place.alongMeters - passes.last().last().alongMeters > ONE_PLACE_METERS) passes += mutableListOf(place) else passes.last() += place
        }
        val best = passes.map { pass -> pass.minBy { it.offMeters } }.minBy { abs(it.alongMeters - last) }
        return Match(best.alongMeters, best.offMeters, isForward = forward.isNotEmpty())
    }

    // Over the last 30 m. Null for a rider who has not ridden that far, or has just turned around.
    private fun course(point: GeoPoint): Double? {
        var meters = 0.0
        var next = point
        for (from in trail.reversed()) {
            meters += haversineMeters(from, next)
            next = from
            if (meters >= COURSE_METERS) return if (haversineMeters(from, point) >= COURSE_METERS / 2) bearingDegrees(from, point) else null
        }
        return null
    }

    private fun turn(a: Double, b: Double): Double = abs((a - b + 540) % 360 - 180)

    private companion object {
        // The same as for the directions, so that both agree on who is on the line.
        const val ON_LINE_METERS = 45.0
        const val FREE_METERS = 150.0
        const val COURSE_METERS = 30.0
        const val SAME_DIRECTION_DEGREES = 90.0
        const val ONE_PLACE_METERS = 100.0
        const val TRAIL_STEP_METERS = 10.0
        const val TRAIL_POINTS = 6
    }
}
