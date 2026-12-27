package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.Geocoder
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.domain.navigation.reroute
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.RideStyle
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class FallbackProvidersTest {

    private class FixedRouting(var result: Result<NavigationRoute>, val duringRequest: () -> Unit = {}) : RoutingProvider {
        var calls = 0
        var style: RideStyle? = null
        var heading: Double? = null
        var stops = emptyList<RouteStop>()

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
            calls += 1
            duringRequest()
            style = rideStyle
            heading = originHeadingDegrees
            this.stops = stops
            return result.map { it.copy(rideStyle = rideStyle) }
        }
    }

    private class FixedGeocoder(private val result: Result<List<SearchResult>>) : Geocoder {
        var calls = 0

        override suspend fun search(query: String, focusPoint: GeoPoint?) = result.also { calls += 1 }
    }

    private val free = EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, true)
    private val here = GeoPoint(13.0, 80.2)
    private val online = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE).copy(routeId = "online")
    private val offline = online.copy(routeId = "offline")

    private fun hit(title: String) = SearchResult(title, title, "", here)

    @Test
    fun tripsWithManyStopsGoOnlineOnlyWithASubscription() = runBlocking {
        val remote = FixedRouting(Result.success(online))
        val local = FixedRouting(Result.failure(IOException("two regions")))
        val graph = FixedRouting(Result.success(offline))
        var access = free
        val provider = FallbackRoutingProvider(remote, local, graph) { access }
        suspend fun plan(count: Int): NavigationRoute {
            val stops = List(count) { RouteStop(here, "Stop $it") }
            return provider.computeRoute(here, here, "x", RiderProfile.MOTORCYCLE, stops = stops).getOrThrow()
        }
        assertEquals("online", plan(2).routeId)
        assertEquals(2, remote.stops.size)
        assertEquals("offline", plan(3).routeId)
        assertEquals(1, remote.calls)
        assertEquals(3, local.stops.size)
        assertEquals(3, graph.stops.size)
        access = free.copy(tier = RideHudTier.PRO_SUBSCRIPTION)
        assertEquals("online", plan(3).routeId)
    }

    @Test
    fun routingPrefersOnlineAndFallsBackToTheOfflineGraph() = runBlocking {
        val local = FixedRouting(Result.success(offline))
        val graph = FixedRouting(Result.success(offline.copy(routeId = "graph")))
        val ok = FallbackRoutingProvider(FixedRouting(Result.success(online)), local, graph) { free }
        assertEquals("online", ok.computeRoute(here, here, "x", RiderProfile.MOTORCYCLE).getOrThrow().routeId)

        val down = FallbackRoutingProvider(FixedRouting(Result.failure(IOException("HTTP 503"))), local, graph) { free }
        assertEquals("offline", down.computeRoute(here, here, "x", RiderProfile.MOTORCYCLE).getOrThrow().routeId)

        val keyless = FixedRouting(Result.success(offline))
        val noKey = FallbackRoutingProvider(null, keyless, graph) { free }
        assertEquals("offline", noKey.computeRoute(here, here, "x", RiderProfile.MOTORCYCLE).getOrThrow().routeId)
        assertEquals(0, graph.calls)
        assertEquals(1, keyless.calls)
    }

    @Test
    fun geocoderMergesOfflinePlacesWithBundledPois() = runBlocking {
        val geocoder = OfflineFirstGeocoder(
            online = null,
            offline = FixedGeocoder(Result.success(listOf(hit("Guindy"), hit("Marina Beach")))),
            bundled = FixedGeocoder(Result.success(listOf(hit("Marina Beach"), hit("Marina Lighthouse")))),
        )
        assertEquals(listOf("Guindy", "Marina Beach", "Marina Lighthouse"), geocoder.search("x", here).getOrThrow().map { it.title })

        val limit = OnlineSearchException("limit reached")
        val failingOnline = OfflineFirstGeocoder(
            online = FixedGeocoder(Result.failure(limit)),
            offline = FixedGeocoder(Result.success(listOf(hit("Vandalur")))),
            bundled = FixedGeocoder(Result.success(emptyList())),
        )
        val answer = failingOnline.searchOnline("van", here)
        assertEquals("Vandalur", answer.places.getOrThrow().single().title)
        assertEquals(limit, answer.failure)
    }

    @Test
    fun geocoderGoesOnlineOnlyWhenAsked() = runBlocking {
        val remote = FixedGeocoder(Result.success(listOf(hit("Mysore Palace"), hit("Guindy"))))
        val geocoder = OfflineFirstGeocoder(
            online = remote,
            offline = FixedGeocoder(Result.success(listOf(hit("guindy"), hit("Palace Road")))),
            bundled = FixedGeocoder(Result.success(emptyList())),
        )
        assertEquals(listOf("guindy", "Palace Road"), geocoder.search("x", here).getOrThrow().map { it.title })
        assertEquals(0, remote.calls)

        val answer = geocoder.searchOnline("x", here)
        assertEquals(listOf("Mysore Palace", "Guindy", "Palace Road"), answer.places.getOrThrow().map { it.title })
        assertNull(answer.failure)
        assertEquals(1, remote.calls)
    }

    @Test
    fun onlineResultWithoutCoordinatesNeverHidesTheInstalledPlace() = runBlocking {
        val geocoder = OfflineFirstGeocoder(
            online = FixedGeocoder(Result.success(listOf(hit("Guindy").copy(point = null)))),
            offline = FixedGeocoder(Result.success(listOf(hit("Guindy")))),
            bundled = FixedGeocoder(Result.success(emptyList())),
        )
        assertEquals(listOf(null, here), geocoder.searchOnline("guindy", here).places.getOrThrow().map { it.point })
    }

    @Test
    fun missingMapIsNoErrorWhenTheRiderCanSearchOnline() = runBlocking {
        fun geocoder(online: Geocoder?, problem: Exception) = OfflineFirstGeocoder(
            online = online,
            offline = FixedGeocoder(Result.failure(problem)),
            bundled = FixedGeocoder(Result.success(emptyList())),
        )
        val nothingFound = FixedGeocoder(Result.success(emptyList()))
        val noMap = PlaceSearchException.NotInstalled(null)
        assertEquals(emptyList<SearchResult>(), geocoder(nothingFound, noMap).search("x", here).getOrThrow())
        assertEquals(noMap, geocoder(null, noMap).search("x", here).exceptionOrNull())

        val broken = PlaceSearchException.InvalidDatabase("places.sqlite", null)
        assertEquals(broken, geocoder(nothingFound, broken).search("x", here).exceptionOrNull())
        assertEquals(emptyList<SearchResult>(), geocoder(nothingFound, broken).searchOnline("x", here).places.getOrThrow())
    }

    @Test
    fun offlineRoutingChainPrefersValhallaAndFallsBackToPmtiles() = runBlocking {
        val valhallaRoute = online.copy(routeId = "offline-valhalla")
        val pmtilesRoute = online.copy(routeId = "offline-pmtiles")

        val valhallaFirst = FallbackRoutingProvider(
            online = null,
            native = FixedRouting(Result.success(valhallaRoute)),
            pmtiles = FixedRouting(Result.success(pmtilesRoute)),
            entitlement = { free },
        )
        assertEquals("offline-valhalla", valhallaFirst.computeRoute(here, here, "x", RiderProfile.MOTORCYCLE).getOrThrow().routeId)

        val valhallaMissing = FallbackRoutingProvider(
            online = null,
            native = FixedRouting(Result.failure(IOException("tiles not installed"))),
            pmtiles = FixedRouting(Result.success(pmtilesRoute)),
            entitlement = { free },
        )
        assertEquals("offline-pmtiles", valhallaMissing.computeRoute(here, here, "x", RiderProfile.MOTORCYCLE).getOrThrow().routeId)
    }

    @Test
    fun lifetimeUsesLocalPresetsAndSubscriptionCanFallBackWithHeading() = runBlocking {
        var access = free.copy(tier = RideHudTier.PRO_LIFETIME)
        val remote = FixedRouting(Result.failure(IOException("no signal")))
        val native = FixedRouting(Result.success(offline))
        val graph = FixedRouting(Result.success(offline))
        val provider = FallbackRoutingProvider(remote, native, graph) { access }
        suspend fun route(style: RideStyle, profile: RiderProfile = RiderProfile.MOTORCYCLE) =
            provider.computeRoute(here, here, "x", profile, 170.0, style).getOrThrow()

        assertEquals(RideStyle.CURVY, route(RideStyle.CURVY).rideStyle)
        assertEquals(0, remote.calls)
        access = free.copy(tier = RideHudTier.PRO_SUBSCRIPTION)
        assertEquals(RideStyle.SCENIC, route(RideStyle.SCENIC).rideStyle)
        assertEquals(RideStyle.SCENIC, remote.style)
        assertEquals(170.0, native.heading)
        assertEquals(0, graph.calls)
        assertEquals(RideStyle.BALANCED, route(RideStyle.SCENIC, RiderProfile.BICYCLE).rideStyle)
        access = free
        assertEquals(RideStyle.BALANCED, route(RideStyle.CURVY).rideStyle)
        assertEquals(RideStyle.BALANCED, remote.style)
        assertEquals(RideStyle.FASTEST, route(RideStyle.FASTEST).rideStyle)
    }

    @Test
    fun pmtilesNeverClaimsToApplyScenicPreferences() = runBlocking {
        val graph = FixedRouting(Result.success(offline))
        val provider = FallbackRoutingProvider(null, FixedRouting(Result.failure(IOException())), graph) {
            free.copy(tier = RideHudTier.PRO_LIFETIME)
        }
        val route = provider.computeRoute(here, here, "x", RiderProfile.MOTORCYCLE, 90.0, RideStyle.SCENIC).getOrThrow()
        assertEquals(RideStyle.BALANCED, route.rideStyle)
        assertEquals(90.0, graph.heading)
    }

    @Test
    fun consecutiveReroutesRetryRequestedStyleAcrossPersistedPmtilesFallback() = runBlocking {
        var access = free.copy(tier = RideHudTier.PRO_LIFETIME)
        val native = FixedRouting(Result.failure(IOException()))
        val provider = FallbackRoutingProvider(null, native, FixedRouting(Result.success(offline))) { access }
        val initial = online.copy(rideStyle = RideStyle.SCENIC)
        val first = provider.reroute(initial, here, 90.0).getOrThrow()
        assertEquals(RideStyle.BALANCED, first.rideStyle)
        val restored = PersistedActiveRoute.from("s", 2, first).toNavigationRoute()
        val second = provider.reroute(restored, here, 100.0).getOrThrow()
        assertEquals(RideStyle.SCENIC, native.style)
        assertEquals(RideStyle.BALANCED, second.rideStyle)
        native.result = Result.success(offline)
        val third = provider.reroute(second, here, 120.0).getOrThrow()
        assertEquals(RideStyle.SCENIC, third.rideStyle)
        assertEquals(120.0, native.heading)
        access = free
        assertEquals(RideStyle.BALANCED, provider.reroute(second, here, null).getOrThrow().rideStyle)
    }

    @Test
    fun downgradeDuringHostedRequestCannotApplyPaidCostingLocally() = runBlocking {
        var access = free.copy(tier = RideHudTier.PRO_SUBSCRIPTION)
        val hosted = FixedRouting(Result.failure(IOException())) { access = free }
        val native = FixedRouting(Result.success(offline))
        val graph = FixedRouting(Result.success(offline))
        val provider = FallbackRoutingProvider(hosted, native, graph) { access }
        val result = provider.reroute(online.copy(rideStyle = RideStyle.CURVY), here, null).getOrThrow()
        assertEquals(RideStyle.CURVY, hosted.style)
        assertEquals(RideStyle.BALANCED, native.style)
        assertEquals(0, graph.calls)
        assertEquals(RideStyle.BALANCED, result.rideStyle)
    }

    @Test
    fun lossOfOnlineAccessDuringHostedSuccessUsesLocalStyle() = runBlocking {
        var access = free.copy(tier = RideHudTier.PRO_SUBSCRIPTION)
        val hosted = FixedRouting(Result.success(online)) { access = free.copy(tier = RideHudTier.PRO_LIFETIME) }
        val native = FixedRouting(Result.success(offline))
        val provider = FallbackRoutingProvider(hosted, native, native) { access }
        val result = provider.reroute(online.copy(rideStyle = RideStyle.CURVY), here, null).getOrThrow()
        assertEquals("offline", result.routeId)
        assertEquals(RideStyle.CURVY, result.rideStyle)
    }

    @Test
    fun lossOfOnlineAccessDuringAHostedTripWithManyStopsUsesTheOfflineRoute() = runBlocking {
        var access = free.copy(tier = RideHudTier.PRO_SUBSCRIPTION)
        val hosted = FixedRouting(Result.success(online)) { access = free }
        val native = FixedRouting(Result.success(offline))
        val stops = List(FREE_ONLINE_STOPS + 1) { RouteStop(here, "Stop $it") }
        val result = FallbackRoutingProvider(hosted, native, native) { access }.computeRoute(here, here, "Goal", RiderProfile.MOTORCYCLE, stops = stops).getOrThrow()
        assertEquals("offline", result.routeId)
    }

    @Test
    fun downgradeDuringNativeRequestDiscardsPaidResult() = runBlocking {
        var access = free.copy(tier = RideHudTier.PRO_LIFETIME)
        val native = FixedRouting(Result.success(online)) { access = free }
        val graph = FixedRouting(Result.success(offline))
        val provider = FallbackRoutingProvider(null, native, graph) { access }
        val result = provider.reroute(online.copy(rideStyle = RideStyle.CURVY), here, null).getOrThrow()
        assertEquals(RideStyle.BALANCED, result.rideStyle)
        assertEquals(1, graph.calls)
    }

    @Test
    fun chainedOfflineGeocoderPrefersSqliteAndFallsBackToPmtiles() = runBlocking {
        val sqliteHits = ChainedOfflineGeocoder(
            primary = FixedGeocoder(Result.success(listOf(hit("Marina Beach (FTS5)")))),
            fallback = FixedGeocoder(Result.success(listOf(hit("Marina Beach (PMTiles)")))),
        )
        assertEquals(listOf("Marina Beach (FTS5)"), sqliteHits.search("marina", here).getOrThrow().map { it.title })

        val sqliteUnavailable = ChainedOfflineGeocoder(
            primary = FixedGeocoder(Result.failure(IOException("places.sqlite missing"))),
            fallback = FixedGeocoder(Result.success(listOf(hit("Guindy (PMTiles)")))),
        )
        assertEquals(listOf("Guindy (PMTiles)"), sqliteUnavailable.search("guindy", here).getOrThrow().map { it.title })

        val sqliteEmpty = ChainedOfflineGeocoder(
            primary = FixedGeocoder(Result.success(emptyList())),
            fallback = FixedGeocoder(Result.success(listOf(hit("Adyar (PMTiles)")))),
        )
        assertEquals(listOf("Adyar (PMTiles)"), sqliteEmpty.search("adyar", here).getOrThrow().map { it.title })
    }
}
