package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.RoutingProvider
import com.radr.core.protocol.RiderProfile
import com.radr.offline.valhalla.BicycleCostingOptions
import com.radr.offline.valhalla.CostingOptions
import com.radr.offline.valhalla.LatLon
import com.radr.offline.valhalla.MotorcycleCostingOptions
import com.radr.offline.valhalla.OfflineValhallaRouter
import com.radr.offline.valhalla.RideStyle
import com.radr.offline.valhalla.ValhallaCosting
import com.radr.offline.valhalla.ValhallaRouteRequest
import kotlinx.coroutines.CancellationException
import java.util.UUID

// Routes on installed Valhalla tiles and parses the JSON through ValhallaRouteCodec so Ferrostar and the watch HUD see the same contract as Stadia Valhalla.
class ValhallaNativeRoutingProvider(
    private val router: OfflineValhallaRouter,
    private val motorcycleOptions: () -> MotorcycleCostingOptions? = { null },
    private val bicycleOptions: () -> BicycleCostingOptions? = { null },
    private val routeIdFactory: () -> String = { "offline-valhalla-${UUID.randomUUID()}" },
) : RoutingProvider {

    override suspend fun computeRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationLabel: String,
        profile: RiderProfile,
        originHeadingDegrees: Double?,
        rideStyle: RideStyle,
    ): Result<NavigationRoute> {
        return try {
            val style = rideStyle.forProfile(profile)
            val (costing, costingOptions) = costingFor(profile, style)
            val request = ValhallaRouteRequest(
                origin = LatLon(origin.latitude, origin.longitude),
                destination = LatLon(destination.latitude, destination.longitude),
                costing = costing,
                originHeadingDegrees = originHeadingDegrees,
                costingOptions = costingOptions,
            )
            val rawJson = router.route(request).getOrElse { return Result.failure(it) }
            val route = ValhallaRouteCodec.parseValhallaResponse(
                rawJson = rawJson,
                destinationLabel = destinationLabel,
                profile = profile,
                routeId = routeIdFactory(),
            )
            Result.success(route.copy(rideStyle = style))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun costingFor(profile: RiderProfile, style: RideStyle): Pair<ValhallaCosting, CostingOptions?> = when (profile) {
        RiderProfile.BICYCLE -> ValhallaCosting.BICYCLE to bicycleOptions()
        RiderProfile.MOTORCYCLE, RiderProfile.UNKNOWN -> ValhallaCosting.MOTORCYCLE to
            if (style == RideStyle.BALANCED) motorcycleOptions() else MotorcycleCostingOptions.forStyle(style)
    }
}
