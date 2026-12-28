package net.techbuz.ridehud.data.navigation

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException

// Hosted Stadia Maps Valhalla routing adapter supporting local debug keys and the release backend proxy.
class StadiaValhallaRoutingProvider(
    private val apiKey: String,
    private val endpointBaseUrl: String = DEFAULT_ENDPOINT,
    httpClient: OkHttpClient = OkHttpClient(),
    private val proxyConfig: BackendProxyConfig? = null,
    private val languageProvider: () -> String = { "en" },
    private val unitSystemProvider: () -> UnitSystem = { UnitSystem.METRIC },
    private val context: Context? = null,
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
        val localized = context?.let(AppLocales::localizedContext)
        if (!useDirectDebugKey && activeProxy == null) {
            return@withContext Result.failure(
                IllegalStateException(localized?.getString(R.string.routing_no_api_or_proxy) ?: "No Stadia Maps API key or backend proxy configured")
            )
        }

        runCatching {
            val requestBody = ValhallaRouteCodec.buildRequestJson(
                origin = origin,
                destination = destination,
                profile = profile,
                originHeadingDegrees = originHeadingDegrees,
                rideStyle = rideStyle,
                stops = stops,
                avoid = avoid,
                units = unitSystemProvider(),
                language = languageProvider(),
            ).toRequestBody(JSON_MEDIA_TYPE)
            val requestBuilder = Request.Builder().post(requestBody)
            if (useDirectDebugKey) {
                requestBuilder.url("$endpointBaseUrl?api_key=$apiKey")
            } else {
                requestBuilder.url(activeProxy!!.routeEndpoint())
                activeProxy.authProvider.getHeaders().toHeaderMap().forEach { (name, value) ->
                    requestBuilder.header(name, value)
                }
            }

            httpClient.newCall(requestBuilder.build()).executeCancellable { response ->
                if (!useDirectDebugKey) activeProxy?.recordTrial(response)
                val body = response.body.string()
                if (!response.isSuccessful) {
                    val message = localized?.getString(R.string.routing_valhalla_http_failed, response.code)
                        ?: "Valhalla routing failed with HTTP ${response.code}"
                    throw IOException(message)
                }
                ValhallaRouteCodec.parseValhallaResponse(
                    rawJson = body,
                    destinationLabel = destinationLabel,
                    profile = profile,
                    stops = stops,
                ).copy(rideStyle = rideStyle.forProfile(profile), avoid = avoid)
            }
        }.onFailure {
            // A cancelled caller must see the cancellation, not a failed route.
            ensureActive()
        }
    }

    // execute() blocks its thread and does not notice a cancelled coroutine.
    private suspend fun <T> Call.executeCancellable(read: suspend (Response) -> T): T = coroutineScope {
        val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                this@executeCancellable.cancel()
            }
        }
        try {
            execute().use { read(it) }
        } finally {
            canceller.cancel()
        }
    }

    companion object {
        private const val DEFAULT_ENDPOINT = "https://api.stadiamaps.com/route/v1"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
