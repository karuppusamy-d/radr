package net.techbuz.ridehud.domain.navigation

import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.RideStyle

interface RoutingProvider {
    suspend fun computeRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationLabel: String,
        profile: RiderProfile,
        // Rider's course over ground, so a reroute starts the way they are already moving.
        originHeadingDegrees: Double? = null,
        rideStyle: RideStyle = RideStyle.BALANCED,
        // Places to visit on the way, in riding order.
        stops: List<RouteStop> = emptyList(),
        avoid: RouteAvoid = RouteAvoid(),
    ): Result<NavigationRoute>
}

internal suspend fun RoutingProvider.reroute(route: NavigationRoute, here: GeoPoint, heading: Double?, stops: List<RouteStop> = route.stops) =
    computeRoute(
        here, route.geometry.last(), route.destinationLabel, route.riderProfile, heading,
        rideStyle = route.fallbackFrom ?: route.rideStyle,
        stops = stops,
        avoid = route.avoid,
    )
