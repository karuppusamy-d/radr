package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.RouteAvoid
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.domain.navigation.RoutingProvider
import com.radr.core.protocol.RiderProfile
import com.radr.offline.valhalla.RideStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

// Hosted Stadia Maps Valhalla routing adapter supporting local debug keys and the release backend proxy.
class StadiaValhallaRoutingProvider(
    private val apiKey: String,
    private val endpointBaseUrl: String = DEFAULT_ENDPOINT,
    httpClient: OkHttpClient = OkHttpClient(),
    private val proxyConfig: BackendProxyConfig? = null,
) : RoutingProvider {

    private val httpClient = if (apiKey.isBlank() && proxyConfig?.isConfigured == true) {
        httpClient.newBuilder().followRedirects(false).build()
    } else {
        httpClient
    }

    override suspend fun computeRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationLabel: String,
        profile: RiderProfile,
        originHeadingDegrees: Double?,
        rideStyle: RideStyle,
        stops: List<RouteStop>,
        avoid: RouteAvoid,
    ): Result<NavigationRoute> = withContext(Dispatchers.IO) {
        val useDirectDebugKey = apiKey.isNotBlank()
        val activeProxy = proxyConfig?.takeIf { it.isConfigured }
        if (!useDirectDebugKey && activeProxy == null) {
            return@withContext Result.failure(
                IllegalStateException("No Stadia Maps API key or backend proxy configured")
            )
        }

        runCatching {
            val requestBody = ValhallaRouteCodec.buildRequestJson(origin, destination, profile, originHeadingDegrees, rideStyle, stops, avoid)
                .toRequestBody(JSON_MEDIA_TYPE)
            val requestBuilder = Request.Builder().post(requestBody)
            if (useDirectDebugKey) {
                requestBuilder.url("$endpointBaseUrl?api_key=$apiKey")
            } else {
                requestBuilder.url(activeProxy!!.routeEndpoint())
                activeProxy.authProvider.getHeaders().toHeaderMap().forEach { (name, value) ->
                    requestBuilder.header(name, value)
                }
            }

            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                if (!useDirectDebugKey) activeProxy?.recordTrial(response)
                val body = response.body.string()
                if (!response.isSuccessful) {
                    throw IOException("Valhalla routing failed with HTTP ${response.code}")
                }
                ValhallaRouteCodec.parseValhallaResponse(
                    rawJson = body,
                    destinationLabel = destinationLabel,
                    profile = profile,
                    stops = stops,
                ).copy(rideStyle = rideStyle.forProfile(profile), avoid = avoid)
            }
        }
    }

    companion object {
        private const val DEFAULT_ENDPOINT = "https://api.stadiamaps.com/route/v1"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
