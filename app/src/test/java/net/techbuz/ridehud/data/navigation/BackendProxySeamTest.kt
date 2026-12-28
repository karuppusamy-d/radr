package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.RideStyle
import okio.Buffer
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendProxySeamTest {

    @Test
    fun regionEndpointsPreserveBasePathAndNormalizeTrailingSlashes() {
        val config = BackendProxyConfig(" https://proxy.ridehud.example/api/// ")
        val regions = "https://proxy.ridehud.example/api/v1/regions"
        assertEquals("$regions/catalog", config.catalogEndpoint())
        assertEquals("$regions/in-tamil-nadu/manifest", config.regionManifestEndpoint("in-tamil-nadu"))
        assertEquals("$regions/in-tamil-nadu/download-urls", config.regionDownloadUrlsEndpoint("in-tamil-nadu"))
    }

    @Test
    fun proxySearchAndRoutingRejectRedirectsBeforeForwardingCredentials() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val redirects = AtomicInteger()
        val forwarded = AtomicInteger()
        server.createContext("/v1/") { exchange ->
            exchange.requestBody.close()
            redirects.incrementAndGet()
            exchange.responseHeaders.add("Location", "http://localhost:${server.address.port}/other")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/other") { exchange ->
            if (exchange.requestHeaders.getFirst("X-Play-Purchase-Token") != null) forwarded.incrementAndGet()
            exchange.sendResponseHeaders(401, -1)
            exchange.close()
        }
        server.start()
        try {
            val proxy = BackendProxyConfig("http://127.0.0.1:${server.address.port}") {
                BackendProxyAuthHeaders(appCheckToken = "token", playPurchaseToken = "receipt")
            }
            val search = StadiaPeliasGeocoder("", proxyConfig = proxy).search("Marina", null)
            val route = StadiaValhallaRoutingProvider("", proxyConfig = proxy).computeRoute(
                GeoPoint(13.058, 80.254), GeoPoint(13.06, 80.258), "Marina", RiderProfile.BICYCLE,
            )
            assertEquals(2, redirects.get())
            assertEquals(0, forwarded.get())
            assertTrue(search.exceptionOrNull()?.message.orEmpty().contains("302"))
            assertTrue(route.exceptionOrNull()?.message.orEmpty().contains("302"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun routingAndSearchReportTheFreeRequestsLeft() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/") { exchange ->
            exchange.requestBody.close()
            exchange.responseHeaders.add("X-RideHud-Quota-Remaining", if (exchange.requestURI.path == "/v1/route") "0" else "4")
            exchange.responseHeaders.add("X-RideHud-Quota-Reset", "2027-01-01T00:00:00.000Z")
            exchange.sendResponseHeaders(403, -1)
            exchange.close()
        }
        server.start()
        try {
            val trial = OnlineTrial(MemoryUsedUpTrialStore(), now = { 0 }) { "rider" }
            val proxy = BackendProxyConfig("http://127.0.0.1:${server.address.port}", trial = trial)
            StadiaValhallaRoutingProvider("", proxyConfig = proxy)
                .computeRoute(GeoPoint(13.058, 80.254), GeoPoint(13.06, 80.258), "Marina", RiderProfile.BICYCLE)
            assertEquals(false, trial.hasRequestsLeft())
            StadiaPeliasGeocoder("", proxyConfig = proxy).search("Marina", null)
            assertEquals(true, trial.hasRequestsLeft())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun cancelledRouteRequestCancelsTheHttpCall() = runBlocking {
        val received = CompletableDeferred<Unit>()
        val answer = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/route") { exchange ->
            received.complete(Unit)
            answer.await(20, TimeUnit.SECONDS)
            exchange.close()
        }
        server.start()
        try {
            val httpCancelled = CompletableDeferred<Unit>()
            val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                override fun canceled(call: Call) {
                    httpCancelled.complete(Unit)
                }
            }).build()
            val provider = StadiaValhallaRoutingProvider("", httpClient = client, proxyConfig = BackendProxyConfig("http://127.0.0.1:${server.address.port}"))
            var result: Result<*>? = null
            val request = launch(Dispatchers.Default) {
                result = provider.computeRoute(GeoPoint(13.058, 80.254), GeoPoint(13.06, 80.258), "Marina", RiderProfile.BICYCLE)
            }
            withTimeout(5_000) {
                received.await()
                request.cancel()
                httpCancelled.await()
                request.join()
            }
            assertNull(result)
        } finally {
            answer.countDown()
            server.stop(0)
        }
    }

    @Test
    fun waitingForATokenCountsTowardTheOnlineHeadStart() = runTest {
        val tokenWait = CompletableDeferred<Unit>()
        val proxy = BackendProxyConfig("https://proxy.ridehud.example") {
            try {
                awaitCancellation()
            } finally {
                tokenWait.complete(Unit)
            }
        }
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE).copy(routeId = "native")
        val native = FixedRoute(Result.success(route))
        val result = FallbackRoutingProvider(StadiaValhallaRoutingProvider("", proxyConfig = proxy), native, native) {
            EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, true)
        }.computeRoute(GeoPoint(13.058, 80.254), GeoPoint(13.06, 80.258), "Marina", RiderProfile.MOTORCYCLE)
        assertEquals("native", result.getOrThrow().routeId)
        assertEquals(FallbackRoutingProvider.NATIVE_AFTER_MS, currentTime)
        tokenWait.await()
    }

    private class FixedRoute(private val result: Result<NavigationRoute>) : RoutingProvider {
        override suspend fun computeRoute(
            origin: GeoPoint,
            destination: GeoPoint,
            destinationLabel: String,
            profile: RiderProfile,
            originHeadingDegrees: Double?,
            rideStyle: RideStyle,
            stops: List<RouteStop>,
            avoid: RouteAvoid,
        ) = result
    }

    private fun stubClient(
        responseJson: String,
        code: Int = 200,
        onRequest: (Request) -> Unit,
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val req = chain.request()
            onRequest(req)
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("OK")
                .body(responseJson.toResponseBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }
        .build()

    @Test
    fun valhallaProviderUsesBackendProxyWithAuthHeadersWhenApiKeyIsBlank() = runTest {
        var captured: Request? = null
        val sampleShape = encodePolyline6(
            listOf(
                GeoPoint(13.0580, 80.2540),
                GeoPoint(13.0604, 80.2580),
            )
        ).replace("\\", "\\\\")
        val responseJson = """
            {
              "trip": {
                "summary": { "length": 0.55, "time": 70.0 },
                "legs": [
                  {
                    "shape": "$sampleShape",
                    "maneuvers": [
                      { "type": 1, "street_names": ["Anna Salai"], "length": 0.55, "begin_shape_index": 0 },
                      { "type": 4, "instruction": "Arrive", "length": 0.0, "begin_shape_index": 1 }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val proxyConfig = BackendProxyConfig(
            baseUrl = "https://proxy.ridehud.example/",
            authProvider = BackendProxyAuthProvider {
                BackendProxyAuthHeaders(
                    bearerToken = "jwt-bearer-123",
                    appCheckToken = "app-check-abc",
                    playPurchaseToken = "play-sub-xyz",
                    playProductId = "ridehud_pro_annual",
                )
            },
        )
        val provider = StadiaValhallaRoutingProvider(
            apiKey = "",
            httpClient = stubClient(responseJson) { captured = it },
            proxyConfig = proxyConfig,
        )

        val route = provider.computeRoute(
            origin = GeoPoint(13.0580, 80.2540),
            destination = GeoPoint(13.0604, 80.2580),
            destinationLabel = "Marina Beach",
            profile = RiderProfile.MOTORCYCLE,
            originHeadingDegrees = 45.0,
            rideStyle = RideStyle.CURVY,
        ).getOrThrow()

        assertEquals(550, route.totalDistanceMeters)
        assertEquals(RideStyle.CURVY, route.rideStyle)
        val body = Buffer().also { captured!!.body!!.writeTo(it) }.readUtf8()
        assertTrue(body.contains("\"heading\":45"))
        assertTrue(body.contains("\"costing_options\":{\"motorcycle\":{\"use_highways\":0.0"))
        assertTrue(body.contains("\"exclude_unpaved\":true"))
        val req = requireNotNull(captured)
        assertEquals("https://proxy.ridehud.example/v1/route", req.url.toString())
        assertNull(req.url.queryParameter("api_key"))
        assertEquals("Bearer jwt-bearer-123", req.header("Authorization"))
        assertEquals("app-check-abc", req.header("X-Firebase-AppCheck"))
        assertEquals("play-sub-xyz", req.header("X-Play-Purchase-Token"))
        assertEquals("ridehud_pro_annual", req.header("X-Play-Product-Id"))
    }

    @Test
    fun valhallaProviderPreservesDirectDebugApiKeyWhenPresent() = runTest {
        var captured: Request? = null
        val sampleShape = encodePolyline6(listOf(GeoPoint(13.0580, 80.2540), GeoPoint(13.0604, 80.2580)))
            .replace("\\", "\\\\")
        val responseJson = """
            {"trip":{"summary":{"length":0.5,"time":60},"legs":[{"shape":"$sampleShape","maneuvers":[{"type":4,"length":0,"begin_shape_index":1}]}]}}
        """.trimIndent()

        val provider = StadiaValhallaRoutingProvider(
            apiKey = "local-dev-key",
            httpClient = stubClient(responseJson) { captured = it },
            proxyConfig = BackendProxyConfig(
                baseUrl = "https://proxy.ridehud.example",
                authProvider = BackendProxyAuthProvider {
                    BackendProxyAuthHeaders(appCheckToken = "should-not-be-sent")
                },
            ),
        )

        val result = provider.computeRoute(
            origin = GeoPoint(13.0580, 80.2540),
            destination = GeoPoint(13.0604, 80.2580),
            destinationLabel = "Marina Beach",
            profile = RiderProfile.BICYCLE,
        )
        assertTrue(result.isSuccess)
        val req = requireNotNull(captured)
        assertEquals("https://api.stadiamaps.com/route/v1?api_key=local-dev-key", req.url.toString())
        assertNull(req.header("X-Firebase-AppCheck"))
    }

    @Test
    fun peliasGeocoderUsesBackendProxyAndParsesV2GeoJsonWhenApiKeyIsBlank() = runTest {
        var captured: Request? = null
        val v2GeoJson = """
            {
              "features": [
                {
                  "geometry": { "coordinates": [80.2824, 13.0500] },
                  "properties": {
                    "gid": "foursquare:venue:999",
                    "name": "Marina Beach",
                    "formatted_address_line": "Kamarajar Salai, Chennai",
                    "coarse_location": "Chennai, TN, India"
                  }
                }
              ]
            }
        """.trimIndent()

        val geocoder = StadiaPeliasGeocoder(
            apiKey = "",
            httpClient = stubClient(v2GeoJson) { captured = it },
            proxyConfig = BackendProxyConfig(
                baseUrl = "https://proxy.ridehud.example",
                authProvider = BackendProxyAuthProvider {
                    BackendProxyAuthHeaders(
                        appCheckToken = "app-check-search",
                        playIntegrityToken = "integrity-token-1",
                    )
                },
            ),
        )

        val results = geocoder.search("Marina", focusPoint = GeoPoint(13.06, 80.26)).getOrThrow()
        assertEquals(1, results.size)
        assertEquals("foursquare:venue:999", results[0].id)
        assertEquals("Marina Beach", results[0].title)
        assertEquals("Kamarajar Salai, Chennai", results[0].subtitle)

        val req = requireNotNull(captured)
        assertEquals("/v1/search", req.url.encodedPath)
        assertEquals("Marina", req.url.queryParameter("text"))
        assertEquals("6", req.url.queryParameter("size"))
        assertEquals("autocomplete", req.url.queryParameter("mode"))
        assertEquals("en", req.url.queryParameter("lang"))
        assertEquals("13.06", req.url.queryParameter("focus.point.lat"))
        assertEquals("80.26", req.url.queryParameter("focus.point.lon"))
        assertNull(req.url.queryParameter("api_key"))
        assertEquals("app-check-search", req.header("X-Firebase-AppCheck"))
        assertEquals("integrity-token-1", req.header("X-Play-Integrity-Token"))
    }

    private fun proxyGeocoder(responseJson: String, code: Int = 200, onRequest: (Request) -> Unit = {}) = StadiaPeliasGeocoder(
        apiKey = "",
        httpClient = stubClient(responseJson, code, onRequest),
        proxyConfig = BackendProxyConfig("https://proxy.ridehud.example") { BackendProxyAuthHeaders(appCheckToken = "token") },
    )

    @Test
    fun suggestionWithoutCoordinatesIsKeptAndLocatedOnRequest() = runTest {
        val gid = "openstreetmap:poi:way/656323590"
        val suggestion = """{"features":[
            {"properties":{"id":"656323590","gid":"$gid","name":"Mysore Palace","coarse_location":"Mysore, Karnataka, India"}},
            {"geometry":null,"properties":{"name":"Unreachable"}}
        ]}"""
        val palace = proxyGeocoder(suggestion).search("Mysore Palace").getOrThrow().single()
        assertEquals(SearchResult(gid, "Mysore Palace", "Mysore, Karnataka, India", point = null), palace)

        var captured: Request? = null
        val details = """{"features":[{"geometry":{"coordinates":[76.6554,12.3052]},"properties":{"gid":"$gid","name":"Mysore Palace"}}]}"""
        assertEquals(GeoPoint(12.3052, 76.6554), proxyGeocoder(details) { captured = it }.locate(palace).getOrThrow())
        val req = requireNotNull(captured)
        assertEquals("/v1/place", req.url.encodedPath)
        assertEquals(gid, req.url.queryParameter("id"))
        assertEquals("token", req.header("X-Firebase-AppCheck"))

        assertTrue(proxyGeocoder("""{"features":[]}""").locate(palace).isFailure)
        val located = palace.copy(point = GeoPoint(1.0, 2.0))
        assertEquals(located.point, proxyGeocoder("", 500) { error("no request expected") }.locate(located).getOrThrow())
    }

    @Test
    fun onlineLimitsReachTheRiderInPlainWords() = runTest {
        fun failure(code: String, status: Int) = proxyGeocoder("""{"error":{"code":"$code","message":"x"}}""", status)
        val monthly = failure("TRIAL_QUOTA_EXCEEDED", 429).search("Marina").exceptionOrNull()
        assertTrue(monthly is OnlineSearchException && monthly.message!!.contains("this month"))
        val burst = failure("RATE_LIMIT_EXCEEDED", 429).search("Marina").exceptionOrNull()
        assertTrue(burst is OnlineSearchException && burst.message!!.contains("Wait a minute"))
        val other = proxyGeocoder("<html>", 502).search("Marina").exceptionOrNull()
        assertTrue(other !is OnlineSearchException && other!!.message!!.contains("502"))
    }

    @Test
    fun peliasGeocoderPreservesDirectDebugApiKeyWhenPresent() = runTest {
        var captured: Request? = null
        val geocoder = StadiaPeliasGeocoder(
            apiKey = "local-dev-key",
            httpClient = stubClient("""{"features":[]}""") { captured = it },
            proxyConfig = BackendProxyConfig(baseUrl = "https://proxy.ridehud.example"),
        )

        val results = geocoder.search("Guindy").getOrThrow()
        assertTrue(results.isEmpty())
        val req = requireNotNull(captured)
        assertEquals("api.stadiamaps.com", req.url.host)
        assertEquals("local-dev-key", req.url.queryParameter("api_key"))
    }

    private fun encodePolyline6(points: List<GeoPoint>): String {
        val sb = StringBuilder()
        var lastLat = 0
        var lastLon = 0
        for (p in points) {
            val lat = (p.latitude * 1e6).toInt()
            val lon = (p.longitude * 1e6).toInt()
            encodeDelta(lat - lastLat, sb)
            encodeDelta(lon - lastLon, sb)
            lastLat = lat
            lastLon = lon
        }
        return sb.toString()
    }

    private fun encodeDelta(delta: Int, sb: StringBuilder) {
        var v = if (delta < 0) (delta shl 1).inv() else (delta shl 1)
        while (v >= 0x20) {
            sb.append((((0x20 or (v and 0x1f)) + 63).toChar()))
            v = v ushr 5
        }
        sb.append((v + 63).toChar())
    }
}
