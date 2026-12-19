package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.RoutingProvider
import com.radr.core.protocol.RiderProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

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
        originHeadingDegrees: Double?,
    ): Result<NavigationRoute> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("No Stadia Maps API key configured"))
        }

        runCatching {
            val requestBody = ValhallaRouteCodec.buildRequestJson(origin, destination, profile, originHeadingDegrees)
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
    }
}
