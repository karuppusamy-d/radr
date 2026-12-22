package com.radr.app.domain.navigation

import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SessionState
import com.radr.offline.valhalla.RideStyle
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
)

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
)

interface NavigationEngine {
    val progress: StateFlow<NavigationProgress>
    fun startNavigation(route: NavigationRoute)
    fun stopNavigation()
}
