package net.techbuz.ridehud.data.group

import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.data.map.LineMapGaps
import net.techbuz.ridehud.data.navigation.FallbackRoutingProvider
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.samePlace
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

// A planned trip that the leader wants to ride with a group.
internal data class SharedTrip(
    val destination: RouteStop,
    // Null when the trip starts from wherever the rider is.
    val start: RouteStop?,
    val stops: List<RouteStop>,
    val profile: RiderProfile,
    val style: RideStyle,
    val avoid: RouteAvoid,
    // Places that are only where the leader was while planning. The group must never learn them.
    val ownPositions: Set<GeoPoint>,
) {
    // Null when the leader has to pick one.
    val defaultMeetingPoint: RouteStop? get() = defaultMeetingPoint(home = null)

    // [home] is the saved Home. A trip can begin there, for example one that was reversed.
    fun defaultMeetingPoint(home: GeoPoint?): RouteStop? = listOfNotNull(start, stops.firstOrNull()).firstOrNull { it.point !in ownPositions && !it.point.isAtHome(home) }

    // Riders are already at the meeting point when the ride starts. When it is a stop, the way to it is not part of the ride either.
    fun stopsFrom(meetingPoint: RouteStop): List<RouteStop> {
        val index = stops.indexOfFirst { it.isAt(meetingPoint) }
        // A round trip passes its start again later, and the stops before that still belong to it.
        return if (index > 0 && start?.isAt(meetingPoint) == true) stops else stops.drop(index + 1)
    }

    private fun RouteStop.isAt(other: RouteStop) = samePlace(point, label, other.point, other.label)

    override fun toString(): String = "SharedTrip(${stops.size} stops)"
}

// The pin of Home can be on the building, and the start of a trip on the road in front of it.
internal fun GeoPoint.isAtHome(home: GeoPoint?): Boolean = home != null && ReplayNavigationEngine.haversineMeters(home, this) <= HOME_REACH_METERS

private const val HOME_REACH_METERS = 150.0

internal sealed interface SharedRoutePlan {
    // The only thing that can become a package, so a route from the leader's own position cannot. [NavigationRoute.source] says which router found it.
    class Planned(val route: NavigationRoute, val meetingPoint: RouteStop) : SharedRoutePlan

    data object NeedsMeetingPoint : SharedRoutePlan

    // The meeting point, a stop or the destination is where the leader was, for example in a reversed trip. They have to pick another place.
    data object UsesOwnPosition : SharedRoutePlan

    // When not even a route was found, the gaps are those along straight lines between the places, which is only an [isEstimate].
    class MissingMaps(val gaps: LineMapGaps, val isEstimate: Boolean) : SharedRoutePlan

    class NoRoute(val error: Throwable) : SharedRoutePlan
}

// Plans the route of a group ride on this phone alone.
internal class SharedRoutePlanner(
    routing: FallbackRoutingProvider,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    // Blocking, see OfflineMapCoverage.covers.
    private val isCovered: (GeoPoint) -> Boolean,
) {
    private val routing = routing.onPhoneOnly()

    suspend fun plan(trip: SharedTrip, meetingPoint: RouteStop? = trip.defaultMeetingPoint): SharedRoutePlan {
        val stops = if (meetingPoint == null) trip.stops else trip.stopsFrom(meetingPoint)
        val places = (listOfNotNull(meetingPoint) + stops + trip.destination).map { it.point }
        // Comes first, because a meeting point would not help such a trip.
        if (places.any { it in trip.ownPositions }) return SharedRoutePlan.UsesOwnPosition
        if (meetingPoint == null) return SharedRoutePlan.NeedsMeetingPoint
        val planned = routing.computeRoute(
            meetingPoint.point, trip.destination.point, trip.destination.label, trip.profile, rideStyle = trip.style, stops = stops, avoid = trip.avoid,
        )
        val route = planned.getOrNull()
        val gaps = if (route != null) gapsAlong(route.geometry) else gapsAlong(places).takeIf { it.gaps.isNotEmpty() } ?: gapsAt(places)
        return when {
            gaps.gaps.isNotEmpty() -> SharedRoutePlan.MissingMaps(gaps, isEstimate = route == null)
            route != null -> SharedRoutePlan.Planned(route, meetingPoint)
            else -> SharedRoutePlan.NoRoute(checkNotNull(planned.exceptionOrNull()))
        }
    }

    private suspend fun gapsAlong(line: List<GeoPoint>): LineMapGaps = withContext(io) { LineMapGaps.along(line) { isCoveredNow(it) } }

    // A router fails on a place without a map even when the hole is too small to matter on the way.
    private suspend fun gapsAt(places: List<GeoPoint>): LineMapGaps = withContext(io) { LineMapGaps.atPlaces(places) { isCoveredNow(it) } }

    private fun CoroutineScope.isCoveredNow(point: GeoPoint): Boolean {
        ensureActive()
        return isCovered(point)
    }
}
