package com.radr.app.domain.navigation

import com.radr.core.protocol.RiderProfile

interface RoutingProvider {
    suspend fun computeRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationLabel: String,
        profile: RiderProfile,
        // Rider's course over ground, so a reroute starts the way they are already moving.
        originHeadingDegrees: Double? = null,
    ): Result<NavigationRoute>
}
