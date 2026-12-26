package com.radr.app.data.navigation

import android.content.Context
import com.radr.app.R
import com.radr.app.data.navigation.ValhallaRouteCodec.toValhallaUnits
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.RouteAvoid
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.domain.navigation.RoutingProvider
import com.radr.app.i18n.AppLocales
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.UnitSystem
import com.radr.offline.valhalla.BicycleCostingOptions
import com.radr.offline.valhalla.CostingOptions
import com.radr.offline.valhalla.LatLon
import com.radr.offline.valhalla.MotorcycleCostingOptions
import com.radr.offline.valhalla.OfflineValhallaRouter
import com.radr.offline.valhalla.RideStyle
import com.radr.offline.valhalla.ValhallaCosting
import com.radr.offline.valhalla.ValhallaRouteRequest
import com.radr.offline.valhalla.ValhallaTileSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

// Routes on installed Valhalla tiles and parses the JSON through ValhallaRouteCodec so Ferrostar and the watch HUD see the same contract as Stadia Valhalla.
class ValhallaNativeRoutingProvider(
    private val router: OfflineValhallaRouter,
    private val motorcycleOptions: () -> MotorcycleCostingOptions? = { null },
    private val bicycleOptions: () -> BicycleCostingOptions? = { null },
    private val routeIdFactory: () -> String = { "offline-valhalla-${UUID.randomUUID()}" },
    // Blocking; tile sets that hold every point of the trip. Null leaves the choice to the router's own source.
    private val tileSourcesFor: ((List<GeoPoint>) -> List<ValhallaTileSource>)? = null,
    private val languageProvider: () -> String = { "en" },
    private val unitSystemProvider: () -> UnitSystem = { UnitSystem.METRIC },
    private val context: Context? = null,
) : RoutingProvider {

    override suspend fun computeRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationLabel: String,
        profile: RiderProfile,
        originHeadingDegrees: Double?,
        rideStyle: RideStyle,
        stops: List<RouteStop>,
        avoid: RouteAvoid,
    ): Result<NavigationRoute> {
        return try {
            val style = rideStyle.forProfile(profile)
            val (costing, costingOptions) = costingFor(profile, style, avoid)
            val request = ValhallaRouteRequest(
                origin = LatLon(origin.latitude, origin.longitude),
                destination = LatLon(destination.latitude, destination.longitude),
                costing = costing,
                originHeadingDegrees = originHeadingDegrees,
                costingOptions = costingOptions,
                units = unitSystemProvider().toValhallaUnits(),
                language = languageProvider().trim().takeIf { it.isNotEmpty() },
                stops = stops.map { LatLon(it.point.latitude, it.point.longitude) },
            )
            val points = listOf(origin) + stops.map { it.point } + destination
            val rawJson = routeOnInstalledTiles(request, points).getOrElse { return Result.failure(it) }
            val route = ValhallaRouteCodec.parseValhallaResponse(
                rawJson = rawJson,
                destinationLabel = destinationLabel,
                profile = profile,
                routeId = routeIdFactory(),
                stops = stops,
            )
            Result.success(route.copy(rideStyle = style, avoid = avoid))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Each region is its own road graph, so a trip runs on one that holds all of it; Valhalla would otherwise snap a far point to the nearest border road.
    private suspend fun routeOnInstalledTiles(request: ValhallaRouteRequest, points: List<GeoPoint>): Result<String> {
        val sourcesFor = tileSourcesFor ?: return router.route(request)
        val sources = withContext(Dispatchers.IO) { sourcesFor(points) }
        val message = context?.let(AppLocales::localizedContext)?.getString(R.string.routing_outside_downloaded_regions)
            ?: "Part of the trip is outside the downloaded regions"
        var last: Result<String> = Result.failure(IllegalStateException(message))
        for (source in sources) {
            last = router.route(request, source)
            if (last.isSuccess) return last
        }
        return last
    }

    private fun costingFor(profile: RiderProfile, style: RideStyle, avoid: RouteAvoid): Pair<ValhallaCosting, CostingOptions?> = when (profile) {
        RiderProfile.BICYCLE -> ValhallaCosting.BICYCLE to bicycleOptions().avoiding(avoid)
        RiderProfile.MOTORCYCLE, RiderProfile.UNKNOWN -> ValhallaCosting.MOTORCYCLE to
            (if (style == RideStyle.BALANCED) motorcycleOptions() else MotorcycleCostingOptions.forStyle(style)).avoiding(avoid)
    }
}
