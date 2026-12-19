package com.radr.app.domain.navigation

import com.radr.core.protocol.RiderProfile

interface RoutingProvider {
    suspend fun computeRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationLabel: String,
        profile: RiderProfile,
    ): Result<NavigationRoute>
}
