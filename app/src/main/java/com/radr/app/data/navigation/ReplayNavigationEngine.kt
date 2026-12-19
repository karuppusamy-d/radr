package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.LocationFix
import com.radr.app.domain.navigation.LocationProvider
import com.radr.app.domain.navigation.NavigationEngine
import com.radr.app.domain.navigation.NavigationProgress
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.RouteManeuver
import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.SidecarJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// Pure Kotlin route-progression engine used for offline M0/Gate G3 replay validation and deterministic unit tests.
class ReplayNavigationEngine(
    private val locationProvider: LocationProvider,
    private val scope: CoroutineScope,
    private val offRouteThresholdMeters: Double = 45.0,
    private val maxAccuracyMeters: Double = 50.0,
    private val epochSecondsProvider: () -> Long = { System.currentTimeMillis() / 1_000L },
) : NavigationEngine {

    private val _progress = MutableStateFlow(NavigationProgress())
    override val progress: StateFlow<NavigationProgress> = _progress.asStateFlow()

    private var job: Job? = null

    override fun startNavigation(route: NavigationRoute) {
        job?.cancel()
        var maneuverIndex = 0
        job = scope.launch {
            locationProvider.locationUpdates().collect { fix ->
                if (fix.horizontalAccuracyMeters > maxAccuracyMeters) {
                    _progress.value = _progress.value.copy(
                        state = SessionState.GPS_UNAVAILABLE,
                        speedKmh = (fix.speedMetersPerSecond * 3.6).roundToInt().coerceAtLeast(0),
                    )
                    return@collect
                }

                val maneuvers = route.maneuvers
                if (maneuvers.isEmpty()) {
                    _progress.value = NavigationProgress(state = SessionState.ARRIVED)
                    return@collect
                }

                val minDistanceToPolyline = route.geometry.minOfOrNull { haversineMeters(fix.point, it) } ?: 0.0
                val isOffRoute = minDistanceToPolyline > offRouteThresholdMeters

                while (maneuverIndex < maneuvers.lastIndex &&
                    haversineMeters(fix.point, maneuvers[maneuverIndex].location) <= STEP_ADVANCE_RADIUS_M
                ) {
                    maneuverIndex += 1
                }

                val current = maneuvers[maneuverIndex]
                val distToManeuver = haversineMeters(fix.point, current.location).roundToInt()
                val reachedFinal = maneuverIndex == maneuvers.lastIndex && distToManeuver <= ARRIVAL_RADIUS_M
                val remaining = if (reachedFinal) {
                    0
                } else {
                    (route.totalDistanceMeters - current.distanceFromStartMeters + distToManeuver).coerceAtLeast(distToManeuver)
                }
                val speedMps = fix.speedMetersPerSecond.coerceAtLeast(0.0)
                val speedKmh = (speedMps * 3.6).roundToInt()
                val effectiveMps = speedMps.coerceAtLeast(defaultSpeedMps(route.riderProfile))
                val etaSec = epochSecondsProvider() + (remaining / effectiveMps).roundToInt()

                _progress.value = NavigationProgress(
                    state = when {
                        reachedFinal -> SessionState.ARRIVED
                        isOffRoute -> SessionState.OFF_ROUTE
                        else -> SessionState.NAVIGATING
                    },
                    maneuverId = current.maneuverId,
                    maneuverType = if (reachedFinal) ManeuverType.ARRIVE else current.maneuverType,
                    maneuverModifier = if (reachedFinal) ManeuverModifier.NONE else current.maneuverModifier,
                    distanceToManeuverMeters = if (reachedFinal) 0 else distToManeuver,
                    roadName = SidecarJson.truncateRoadName(current.roadName),
                    speedKmh = speedKmh,
                    remainingDistanceMeters = remaining,
                    etaEpochSeconds = etaSec,
                    isOffRoute = isOffRoute,
                    isRerouting = false,
                )
            }
        }
    }

    override fun stopNavigation() {
        job?.cancel()
        job = null
        _progress.value = NavigationProgress()
    }

    private fun defaultSpeedMps(profile: RiderProfile): Double = when (profile) {
        RiderProfile.BICYCLE -> 5.0
        RiderProfile.MOTORCYCLE, RiderProfile.UNKNOWN -> 12.0
    }

    companion object {
        private const val STEP_ADVANCE_RADIUS_M = 20.0
        private const val ARRIVAL_RADIUS_M = 25.0

        fun haversineMeters(a: GeoPoint, b: GeoPoint): Double {
            val r = 6_371_000.0
            val dLat = Math.toRadians(b.latitude - a.latitude)
            val dLon = Math.toRadians(b.longitude - a.longitude)
            val lat1 = Math.toRadians(a.latitude)
            val lat2 = Math.toRadians(b.latitude)
            val h = sin(dLat / 2) * sin(dLat / 2) +
                cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
            return 2.0 * r * atan2(sqrt(h), sqrt(1.0 - h))
        }

        // Sample offline fixtures for motorcycle and bicycle Gate G3 verification.
        fun sampleRoute(profile: RiderProfile): NavigationRoute {
            val p0 = GeoPoint(12.9716, 77.5946)
            val p1 = GeoPoint(12.9734, 77.5946)
            val p2 = GeoPoint(12.9734, 77.5974)
            return NavigationRoute(
                routeId = "fixture-${profile.name.lowercase()}",
                destinationLabel = "Cubbon Park Gate",
                riderProfile = profile,
                totalDistanceMeters = 500,
                geometry = listOf(p0, p1, p2),
                maneuvers = listOf(
                    RouteManeuver(
                        maneuverId = "m-01",
                        maneuverType = ManeuverType.TURN_RIGHT,
                        maneuverModifier = ManeuverModifier.RIGHT,
                        roadName = "MG Road",
                        location = p1,
                        distanceFromStartMeters = 200,
                    ),
                    RouteManeuver(
                        maneuverId = "m-02",
                        maneuverType = ManeuverType.ARRIVE,
                        maneuverModifier = ManeuverModifier.NONE,
                        roadName = "Cubbon Park Gate",
                        location = p2,
                        distanceFromStartMeters = 500,
                    ),
                ),
            )
        }

        fun sampleFixes(profile: RiderProfile): List<LocationFix> {
            val speedMps = if (profile == RiderProfile.BICYCLE) 5.0 else 15.0
            return listOf(
                LocationFix(GeoPoint(12.9716, 77.5946), 5.0, speedMps, 0.0, 1_000L),
                LocationFix(GeoPoint(12.9726, 77.5946), 5.0, speedMps, 0.0, 2_000L),
                LocationFix(GeoPoint(12.9734, 77.5946), 5.0, speedMps, 90.0, 3_000L),
                LocationFix(GeoPoint(12.9734, 77.5960), 5.0, speedMps, 90.0, 4_000L),
                LocationFix(GeoPoint(12.9734, 77.5974), 5.0, 0.0, 90.0, 5_000L),
            )
        }
    }
}
