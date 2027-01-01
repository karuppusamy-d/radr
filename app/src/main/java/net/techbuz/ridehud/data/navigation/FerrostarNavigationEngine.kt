package net.techbuz.ridehud.data.navigation

import android.location.Location
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.LocationProvider
import net.techbuz.ridehud.domain.navigation.NavigationEngine
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.core.protocol.RiderProfile
import com.stadiamaps.ferrostar.core.FerrostarCore
import com.stadiamaps.ferrostar.core.http.OkHttpClientProvider
import com.stadiamaps.ferrostar.core.location.NavigationLocationProviding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import uniffi.ferrostar.CourseFiltering
import uniffi.ferrostar.NavigationControllerConfig
import uniffi.ferrostar.Route
import uniffi.ferrostar.RouteDeviationTracking
import uniffi.ferrostar.WaypointAdvanceMode
import uniffi.ferrostar.WellKnownRouteProvider
import uniffi.ferrostar.stepAdvanceDistanceEntryAndExit
import uniffi.ferrostar.stepAdvanceDistanceToEndOfStep

// Thin adapter isolating pre-1.0 Ferrostar Core types from RideHud's domain and presentation layers.
class FerrostarNavigationEngine(
    valhallaEndpointUrl: String,
    riderProfile: RiderProfile,
    locationProvider: LocationProvider,
    private val scope: CoroutineScope,
    private val epochSecondsProvider: () -> Long = { System.currentTimeMillis() / 1_000L },
    okHttpClient: OkHttpClient = OkHttpClient(),
) : NavigationEngine {

    private val locationAdapter = object : NavigationLocationProviding {
        override suspend fun lastLocation(): Location? =
            locationProvider.lastKnownLocation()?.toAndroidLocation()

        override fun locationUpdates(intervalMillis: Long): Flow<Location> =
            locationProvider.locationUpdates(intervalMillis).map { it.toAndroidLocation() }
    }

    private val controllerConfig = NavigationControllerConfig(
        waypointAdvance = WaypointAdvanceMode.WaypointWithinRange(100.0),
        stepAdvanceCondition = stepAdvanceDistanceEntryAndExit(
            distanceToEndOfStep = 30u,
            distanceAfterEndOfStep = 5u,
            minimumHorizontalAccuracy = 32u,
        ),
        arrivalStepAdvanceCondition = stepAdvanceDistanceToEndOfStep(
            distance = 25u,
            minimumHorizontalAccuracy = 32u,
        ),
        routeDeviationTracking = RouteDeviationTracking.StaticThreshold(
            minimumHorizontalAccuracy = 15u,
            maxAcceptableDeviation = 30.0,
        ),
        snappedLocationCourseFiltering = CourseFiltering.SNAP_TO_ROUTE,
    )

    private val core: FerrostarCore = FerrostarCore(
        wellKnownRouteProvider = WellKnownRouteProvider.Valhalla(
            endpointUrl = valhallaEndpointUrl,
            profile = FerrostarMappers.toValhallaCostingProfile(riderProfile),
        ),
        httpClient = OkHttpClientProvider(okHttpClient),
        locationProvider = locationAdapter,
        navigationControllerConfig = controllerConfig,
    )

    private val _progress = MutableStateFlow(NavigationProgress())
    override val progress: StateFlow<NavigationProgress> = _progress.asStateFlow()

    private var stateCollectorJob: Job? = null

    override fun startNavigation(route: NavigationRoute) {
        val ferrostarRoute = requireNotNull(route.enginePayload as? Route) {
            "FerrostarNavigationEngine requires route.enginePayload to be uniffi.ferrostar.Route"
        }
        stateCollectorJob?.cancel()
        core.startNavigation(route = ferrostarRoute, config = controllerConfig)
        stateCollectorJob = scope.launch {
            core.state.collect { navState ->
                _progress.value = FerrostarMappers.mapNavigationState(navState, epochSecondsProvider())
            }
        }
    }

    override fun stopNavigation() {
        stateCollectorJob?.cancel()
        stateCollectorJob = null
        core.stopNavigation()
        _progress.value = NavigationProgress()
    }

    private fun LocationFix.toAndroidLocation(): Location = Location("ridehud").apply {
        latitude = point.latitude
        longitude = point.longitude
        accuracy = horizontalAccuracyMeters.toFloat()
        speed = speedMetersPerSecond.toFloat()
        if (bearingDegrees != null) {
            bearing = bearingDegrees.toFloat()
        }
        time = timestampEpochMs
    }
}
