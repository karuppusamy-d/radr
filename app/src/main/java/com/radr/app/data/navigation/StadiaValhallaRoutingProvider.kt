package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.RouteManeuver
import com.radr.app.domain.navigation.RoutingProvider
import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.RiderProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToInt

// Hosted Stadia Maps Valhalla routing adapter supporting selectable motorcycle and bicycle costing profiles.
class StadiaValhallaRoutingProvider(
    private val apiKey: String,
    private val endpointBaseUrl: String = DEFAULT_ENDPOINT,
    private val httpClient: OkHttpClient = OkHttpClient(),
) : RoutingProvider {

    override suspend fun computeRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationLabel: String,
        profile: RiderProfile,
    ): Result<NavigationRoute> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.success(
                buildOfflinePreviewRoute(origin, destination, "$destinationLabel (local preview)", profile)
            )
        }

        runCatching {
            val requestBody = ValhallaRouteCodec.buildRequestJson(origin, destination, profile)
                .toRequestBody(JSON_MEDIA_TYPE)
            val url = "$endpointBaseUrl?api_key=$apiKey"
            val request = Request.Builder()
                .url(url)
                .post(requestBody)
                .build()

            httpClient.newCall(request).execute().use { response ->
                val body = response.body.string()
                if (!response.isSuccessful) {
                    throw IOException("Valhalla routing failed with HTTP ${response.code}")
                }
                ValhallaRouteCodec.parseValhallaResponse(
                    rawJson = body,
                    destinationLabel = destinationLabel,
                    profile = profile,
                )
            }
        }
    }

    companion object {
        private const val DEFAULT_ENDPOINT = "https://api.stadiamaps.com/route/v1"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        // Generates a deterministic two-leg corridor preview when no Stadia API key is configured for local M1 testing.
        fun buildOfflinePreviewRoute(
            origin: GeoPoint,
            destination: GeoPoint,
            destinationLabel: String,
            profile: RiderProfile,
        ): NavigationRoute {
            val corner = GeoPoint(destination.latitude, origin.longitude)
            val leg1Meters = ReplayNavigationEngine.haversineMeters(origin, corner).roundToInt().coerceAtLeast(10)
            val leg2Meters = ReplayNavigationEngine.haversineMeters(corner, destination).roundToInt().coerceAtLeast(10)
            val totalMeters = leg1Meters + leg2Meters
            val turningRight = destination.longitude >= origin.longitude

            return NavigationRoute(
                routeId = "local-${UUID.randomUUID()}",
                destinationLabel = destinationLabel,
                riderProfile = profile,
                totalDistanceMeters = totalMeters,
                geometry = listOf(origin, corner, destination),
                maneuvers = listOf(
                    RouteManeuver(
                        maneuverId = "m-01",
                        maneuverType = if (turningRight) ManeuverType.TURN_RIGHT else ManeuverType.TURN_LEFT,
                        maneuverModifier = if (turningRight) ManeuverModifier.RIGHT else ManeuverModifier.LEFT,
                        roadName = "Towards $destinationLabel",
                        location = corner,
                        distanceFromStartMeters = leg1Meters,
                    ),
                    RouteManeuver(
                        maneuverId = "m-02",
                        maneuverType = ManeuverType.ARRIVE,
                        maneuverModifier = ManeuverModifier.NONE,
                        roadName = destinationLabel,
                        location = destination,
                        distanceFromStartMeters = totalMeters,
                    ),
                ),
            )
        }
    }
}
