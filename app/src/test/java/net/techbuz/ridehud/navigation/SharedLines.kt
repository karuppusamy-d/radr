package net.techbuz.ridehud.navigation

import com.google.crypto.tink.util.Bytes
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.data.group.RegroupStop
import net.techbuz.ridehud.data.group.SharedRoute
import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.domain.navigation.RouteStop
import kotlin.math.cos
import kotlin.math.roundToInt

private const val METERS_PER_DEGREE = 111_194.93

// Made-up roads on a flat grid, in metres east and north of the meeting point.
internal fun at(east: Int, north: Int) =
    GeoPoint(13.0 + north / METERS_PER_DEGREE, 80.0 + east / (METERS_PER_DEGREE * cos(Math.toRadians(13.0))))

internal fun road(vararg points: Pair<Int, Int>): List<GeoPoint> = points.map { (east, north) -> at(east, north) }

// A fix every [step] metres, from one end to the other.
internal fun List<GeoPoint>.fixes(step: Double = 15.0): List<GeoPoint> =
    RouteLine(this).let { line -> (0..(line.lengthMeters / step).toInt()).map { line.pointAt(it * step) } }

// Counted along the line, because the way out and the way back can have the same corners.
internal fun List<GeoPoint>.between(fromMeters: Int, toMeters: Int): List<GeoPoint> {
    val line = RouteLine(this)
    val corners = indices.filter { RouteLine(take(it + 1)).lengthMeters.let { along -> along > fromMeters && along < toMeters } }
    return listOf(line.pointAt(fromMeters.toDouble())) + corners.map(::get) + line.pointAt(toMeters.toDouble())
}

internal fun sharedRoute(points: List<GeoPoint>, vararg stops: Pair<Int, String>): SharedRoute {
    val line = RouteLine(points)
    val regroup = stops.map { (meters, name) -> RegroupStop(RouteStop(line.pointNear(meters.toDouble(), 1.0), name), meters.toDouble()) }
    val corners = (1 until points.lastIndex).map { i ->
        Triple(RouteLine(points.take(i + 1)).lengthMeters, ManeuverType.TURN_LEFT, "Corner $i")
    }
    val turns = corners + regroup.map { Triple(it.alongMeters, ManeuverType.ARRIVE, it.place.label) } + Triple(line.lengthMeters, ManeuverType.ARRIVE, "End")
    val route = NavigationRoute(
        routeId = "group-0-test", destinationLabel = "End", riderProfile = RiderProfile.BICYCLE, totalDistanceMeters = line.lengthMeters.roundToInt(), geometry = points,
        maneuvers = turns.sortedBy { it.first }.mapIndexed { i, (meters, type, name) ->
            RouteManeuver("g-$i", type, ManeuverModifier.NONE, name, line.pointAt(meters), meters.roundToInt())
        },
        stops = regroup.map { it.place }, groupRouteId = "group-0-test",
        noArrivalBeforeMeters = if (points.first() == points.last()) (line.lengthMeters / 2).roundToInt() else null,
    )
    return SharedRoute(route, RouteStop(points.first(), "Town Gate"), regroup, 0, Bytes.copyFrom(ByteArray(32)))
}
