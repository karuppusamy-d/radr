package com.radr.app.domain.navigation

import com.radr.core.protocol.RiderProfile
import com.radr.offline.valhalla.RideStyle

interface RoutingProvider {
    suspend fun computeRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationLabel: String,
        profile: RiderProfile,
        // Rider's course over ground, so a reroute starts the way they are already moving.
        originHeadingDegrees: Double? = null,
        rideStyle: RideStyle = RideStyle.BALANCED,
    ): Result<NavigationRoute>
}

internal suspend fun RoutingProvider.reroute(route: NavigationRoute, here: GeoPoint, heading: Double?) =
    computeRoute(
        here, route.geometry.last(), route.destinationLabel, route.riderProfile, heading,
        rideStyle = route.fallbackFrom ?: route.rideStyle,
    )
