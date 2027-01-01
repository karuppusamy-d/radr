package net.techbuz.ridehud.domain.navigation

import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

data class GeoPoint(
    val latitude: Double,
    val longitude: Double,
)

data class LocationFix(
    val point: GeoPoint,
    val horizontalAccuracyMeters: Double,
    val speedMetersPerSecond: Double,
    val bearingDegrees: Double?,
    val timestampEpochMs: Long,
    // When it was taken, by the clock that runs since the phone was switched on. Null when the source does not say.
    val elapsedMs: Long? = null,
)

interface LocationProvider {
    suspend fun lastKnownLocation(): LocationFix?

    // A fix taken now; the cached last location can be hours old or left behind by a mock provider.
    suspend fun currentLocation(): LocationFix? = lastKnownLocation()

    fun locationUpdates(intervalMs: Long = 1_000L): Flow<LocationFix>
}

data class RouteManeuver(
    val maneuverId: String,
    val maneuverType: ManeuverType,
    val maneuverModifier: ManeuverModifier,
    val roadName: String,
    val location: GeoPoint,
    val distanceFromStartMeters: Int,
)

data class RouteStop(
    val point: GeoPoint,
    val label: String,
)

// Roads the rider would rather not use. Routers go around them where they can, and still use them when there is no other way.
data class RouteAvoid(val highways: Boolean = false, val tolls: Boolean = false, val ferries: Boolean = false) {
    val any: Boolean get() = highways || tolls || ferries
}

// Which router planned a route. The order counts: joined legs are only as good as the first of theirs in this list.
enum class RouteSource {
    ONLINE,

    // Read from the map tiles, which know few turn restrictions.
    PHONE_BASIC,
    PHONE,
    ;

    val isOnPhone: Boolean get() = this != ONLINE
}

data class NavigationRoute(
    val routeId: String,
    val destinationLabel: String,
    val riderProfile: RiderProfile,
    val totalDistanceMeters: Int,
    val geometry: List<GeoPoint>,
    val maneuvers: List<RouteManeuver>,
    // Opaque handle carrying the backing SDK route (for example uniffi.ferrostar.Route) without leaking it into domain callers.
    val enginePayload: Any? = null,
    val rideStyle: RideStyle = RideStyle.BALANCED,
    // A temporary standard route should retry the rider's original choice on the next reroute.
    val fallbackFrom: RideStyle? = null,
    // Each stop has its own ARRIVE maneuver before the final one, in the same order.
    val stops: List<RouteStop> = emptyList(),
    val avoid: RouteAvoid = RouteAvoid(),
    // The basic offline router reads the map tiles, which do not say where tolls are.
    val tollsUnchecked: Boolean = false,
    // Routes from the hosted router may not be shared, so a route that nobody marked counts as one.
    val source: RouteSource = RouteSource.ONLINE,
    // The id of the shared route these directions belong to, also after a reroute. Null outside a group ride.
    val groupRouteId: String? = null,
    // Of a group's round trip, where the destination is near the start. An arrival is final there, so nobody arrives before riding this far.
    val noArrivalBeforeMeters: Int? = null,
    // Places of regroup stops in [stops]. What comes after one of them does not count before the rider has been there.
    val holdsAtStops: List<Int> = emptyList(),
    // On a way back to the group, how far along the shared route the rider was when it was planned.
    val leftLineAtMeters: Double? = null,
    // About how far along this route a ride goes on after a restart, and how many of its stops are behind the rider. Never saved with the route.
    val resumesAtMeters: Double? = null,
    val resumesAfterStops: Int = 0,
)

// Turns one route per leg into a single ride that arrives at each stop on the way.
internal fun joinLegs(legs: List<NavigationRoute>, stops: List<RouteStop>): NavigationRoute {
    require(legs.size == stops.size + 1) { "Expected ${stops.size + 1} route legs, got ${legs.size}" }
    if (stops.isEmpty()) return legs.single()
    val geometry = ArrayList<GeoPoint>()
    val maneuvers = ArrayList<RouteManeuver>()
    var ridden = 0
    for ((i, leg) in legs.withIndex()) {
        geometry += if (geometry.isNotEmpty() && geometry.last() == leg.geometry.firstOrNull()) leg.geometry.drop(1) else leg.geometry
        for (maneuver in leg.maneuvers) {
            // Setting off again needs no instruction of its own, the next turn is what the rider waits for.
            if (i > 0 && maneuver.maneuverType == ManeuverType.DEPART) continue
            // Offline routes give a road without a name the label of the place ahead, and a stop's name must stay off the lock screen.
            val borrowed = i < stops.size && maneuver.maneuverType != ManeuverType.ARRIVE && maneuver.roadName == SidecarJson.truncateRoadName(leg.destinationLabel)
            maneuvers += maneuver.copy(
                roadName = if (borrowed) "" else maneuver.roadName,
                maneuverId = "s${i + 1}-${maneuver.maneuverId}",
                distanceFromStartMeters = ridden + maneuver.distanceFromStartMeters,
            )
        }
        ridden += leg.totalDistanceMeters
    }
    return legs.last().copy(totalDistanceMeters = ridden, geometry = geometry, maneuvers = maneuvers, stops = stops, source = legs.minOf { it.source })
}

data class NavigationProgress(
    val state: SessionState = SessionState.IDLE,
    val maneuverId: String? = null,
    val maneuverType: ManeuverType = ManeuverType.UNKNOWN,
    val maneuverModifier: ManeuverModifier = ManeuverModifier.NONE,
    val distanceToManeuverMeters: Int? = null,
    val roadName: String? = null,
    val speedKmh: Int = 0,
    val remainingDistanceMeters: Int? = null,
    val etaEpochSeconds: Long? = null,
    val isOffRoute: Boolean = false,
    val isRerouting: Boolean = false,
    // Rider pose and current leg length feed the watch Chase Radar; null when the engine has no fix yet.
    val riderLocation: GeoPoint? = null,
    val headingDegrees: Double? = null,
    val legDistanceMeters: Int? = null,
    // The route this describes, which is still the old one until the first fix after a reroute.
    val routeId: String? = null,
    // Stops not reached yet, so a reroute does not send the rider back to one they have been to.
    val remainingStops: List<RouteStop> = emptyList(),
)

// What is left of the ride on one route, for the phone's own screens.
data class RideLeft(val routeId: String?, val meters: Int?, val stops: List<RouteStop>)

// Off the route the engine counts a straight line to the next turn, so what was left where the rider turned off still says more.
internal fun RideLeft?.after(progress: NavigationProgress): RideLeft {
    val offRoute = progress.isOffRoute && progress.state != SessionState.ARRIVED
    val meters = if (offRoute) this?.takeIf { it.routeId == progress.routeId }?.meters else progress.remainingDistanceMeters
    return RideLeft(progress.routeId, meters, progress.remainingStops)
}

// Until the first fix on a new route, the progress still describes the old one.
internal fun RideLeft?.on(route: NavigationRoute): RideLeft = this?.takeIf { it.routeId == route.routeId } ?: RideLeft(route.routeId, null, route.stops)

interface NavigationEngine {
    val progress: StateFlow<NavigationProgress>
    fun startNavigation(route: NavigationRoute)
    fun stopNavigation()
}
