package net.techbuz.ridehud.data.navigation

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteSource
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext

// Hosted Stadia Maps Valhalla routing adapter supporting local debug keys and the release backend proxy.
class StadiaValhallaRoutingProvider(
    private val apiKey: String,
    private val endpointBaseUrl: String = DEFAULT_ENDPOINT,
    httpClient: OkHttpClient = OkHttpClient(),
    private val proxyConfig: BackendProxyConfig? = null,
    private val languageProvider: () -> String = { "en" },
    private val unitSystemProvider: () -> UnitSystem = { UnitSystem.METRIC },
    private val context: Context? = null,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    pingIntervalMs: Long = PING_INTERVAL_MS,
) : RoutingProvider {

    // A cancelled call leaves its HTTP/2 connection in the pool, so without pings a dead one would serve every later request.
    internal val httpClient = httpClient.newBuilder()
        .pingInterval(pingIntervalMs, TimeUnit.MILLISECONDS)
        .apply { if (apiKey.isBlank() && proxyConfig?.isConfigured == true) followRedirects(false) }
        .build()

    override suspend fun computeRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationLabel: String,
        profile: RiderProfile,
        originHeadingDegrees: Double?,
        rideStyle: RideStyle,
        stops: List<RouteStop>,
        avoid: RouteAvoid,
    ): Result<NavigationRoute> = withContext(dispatcher) {
        val useDirectDebugKey = apiKey.isNotBlank()
        val activeProxy = proxyConfig?.takeIf { it.isConfigured }
        val localized = context?.let(AppLocales::localizedContext)
        if (!useDirectDebugKey && activeProxy == null) {
            return@withContext Result.failure(
                IllegalStateException(localized?.getString(R.string.routing_no_api_or_proxy) ?: "No Stadia Maps API key or backend proxy configured")
            )
        }

        // This also catches a cancellation, but withContext throws it again for a cancelled caller.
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
                ).copy(rideStyle = rideStyle.forProfile(profile), avoid = avoid, source = RouteSource.ONLINE)
            }
        }
    }

    // execute() blocks its thread and does not notice a cancelled coroutine.
    @OptIn(InternalCoroutinesApi::class)
    private suspend fun <T> Call.executeCancellable(read: suspend (Response) -> T): T {
        val hook = currentCoroutineContext().job.invokeOnCompletion(onCancelling = true) {
            // Cancelling closes a socket, which does not belong on the caller's thread, often the main one.
            dispatcher.dispatch(EmptyCoroutineContext) { cancel() }
        }
        return try {
            execute().use { read(it) }
        } finally {
            hook.dispose()
        }
    }

    companion object {
        private const val PING_INTERVAL_MS = 10_000L
        private const val DEFAULT_ENDPOINT = "https://api.stadiamaps.com/route/v1"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
