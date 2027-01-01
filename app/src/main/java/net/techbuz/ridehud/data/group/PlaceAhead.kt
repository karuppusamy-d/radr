package net.techbuz.ridehud.data.group

import net.techbuz.ridehud.data.group.RiderPosition.Companion.isOnEarth
import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.domain.group.GroupRideRules
import net.techbuz.ridehud.domain.navigation.GeoPoint
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

// Where a rider should be [ageMs] after the fix, so that their pin does not stay behind them. Only a guess, so nothing but a pin may use it.
// Null when there is nothing to guess: they stand, have no GPS or have arrived. [line] is null when they ride another version of the route.
internal fun RiderPosition.ahead(ageMs: Long, line: RouteLine?): GeoPoint? {
    if (!isMoving) return null
    if (isOnRoute && line != null) return alongLine(ageMs, line)
    if (speedKmh < GroupRideRules.AHEAD_OFF_LINE_KMH) return null
    val meters = metersIn(ageMs, GroupRideRules.AHEAD_OFF_LINE_MS)
    val course = Math.toRadians(headingDegrees)
    // A degree of longitude is next to nothing at a pole, and the position comes from another phone.
    return point.moved(north = cos(course) * meters, east = sin(course) * meters).takeIf { it.isOnEarth() }
}

// Only then a speed and a direction say anything.
internal val RiderPosition.isMoving: Boolean get() = !isStanding && !hasNoGps && !hasArrived && speedKmh > GroupRideRules.STANDING_KMH

private fun RiderPosition.alongLine(ageMs: Long, line: RouteLine): GeoPoint? {
    // Near the reported distance only, because a line can pass the same place twice.
    val from = line.placesNear(point, SEARCH_METERS, alongMeters - SEARCH_METERS, alongMeters + SEARCH_METERS).minByOrNull { it.offMeters }?.alongMeters ?: return null
    val turned = abs((headingDegrees - line.courseAt(from) + 540.0).mod(360.0) - 180.0)
    val meters = metersIn(ageMs, GroupRideRules.AHEAD_ON_LINE_MS)
    val to = when {
        turned <= GroupRideRules.ALONG_LINE_DEGREES -> from + meters
        turned >= 180.0 - GroupRideRules.ALONG_LINE_DEGREES -> from - meters
        else -> return null
    }
    // Keeps its distance from the line, or a pin would jump sideways whenever its rider stops.
    val (start, end) = line.pointAt(from) to line.pointAt(to.coerceIn(0.0, line.lengthMeters))
    return GeoPoint(point.latitude + end.latitude - start.latitude, point.longitude + end.longitude - start.longitude)
}

private fun RiderPosition.metersIn(ageMs: Long, atMostMs: Long) = speedKmh / 3.6 * ageMs.coerceIn(0, atMostMs) / 1000.0

private fun GeoPoint.moved(north: Double, east: Double) =
    GeoPoint(latitude + north / METERS_PER_DEGREE, longitude + east / (METERS_PER_DEGREE * cos(Math.toRadians(latitude))))

private const val METERS_PER_DEGREE = 111_320.0
private const val SEARCH_METERS = 100.0
