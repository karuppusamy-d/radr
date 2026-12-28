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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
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

    // [keepsComputing] stands for native code that does not stop when it is cancelled.
    private class TimedRouting(
        private val scope: TestScope,
        private val takesMs: Long,
        private val result: Result<NavigationRoute>,
        private val keepsComputing: Boolean = false,
    ) : RoutingProvider {
        var startedAt: Long? = null
        var cancelledAt: Long? = null
        val cancelled get() = cancelledAt != null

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
            startedAt = scope.currentTime
            try {
                if (keepsComputing) withContext(NonCancellable) { delay(takesMs) } else delay(takesMs)
            } catch (e: CancellationException) {
                cancelledAt = scope.currentTime
                throw e
            }
            return result.map { it.copy(rideStyle = rideStyle) }
        }
    }

    private fun TestScope.finds(id: String, afterMs: Long) = TimedRouting(this, afterMs, Result.success(online.copy(routeId = id)))

    private fun TestScope.fails(afterMs: Long, message: String = "no route") = TimedRouting(this, afterMs, Result.failure(IOException(message)))

    private suspend fun RoutingProvider.plan(style: RideStyle = RideStyle.BALANCED) =
        computeRoute(here, here, "x", RiderProfile.MOTORCYCLE, rideStyle = style)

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
    fun onlineAnswerWithinThreeSecondsNeedsNoLocalRouter() = runTest {
        val native = finds("native", 100)
        val pmtiles = finds("pmtiles", 100)
        val route = FallbackRoutingProvider(finds("online", 2_900), native, pmtiles) { free }.plan().getOrThrow()
        assertEquals("online", route.routeId)
        assertEquals(2_900, currentTime)
        assertNull(native.startedAt)
        assertNull(pmtiles.startedAt)
    }

    @Test
    fun earlyOnlineFailureGoesToTheLocalRoutersAtOnce() = runTest {
        val native = fails(500)
        val pmtiles = finds("pmtiles", 500)
        val route = FallbackRoutingProvider(fails(1_000), native, pmtiles) { free }.plan().getOrThrow()
        assertEquals("pmtiles", route.routeId)
        assertEquals(1_000L, native.startedAt)
        assertEquals(1_500L, pmtiles.startedAt)
        assertEquals(2_000, currentTime)
    }

    @Test
    fun withoutAnOnlineRouterNothingWaitsForOne() = runTest {
        val found = FallbackRoutingProvider(null, fails(200), finds("pmtiles", 300)) { free }.plan().getOrThrow()
        assertEquals("pmtiles", found.routeId)
        assertEquals(500, currentTime)
        val failure = FallbackRoutingProvider(null, fails(200), fails(300, "no map")) { free }.plan().exceptionOrNull()
        assertEquals("no map", failure?.message)
        assertEquals(1_000, currentTime)
    }

    @Test
    fun nativeRouteWinsOverASlowOnlineRequestAndCancelsIt() = runTest {
        val remote = finds("online", 30_000)
        val native = finds("native", 500)
        val pmtiles = finds("pmtiles", 1)
        val route = FallbackRoutingProvider(remote, native, pmtiles) { free }.plan().getOrThrow()
        assertEquals("native", route.routeId)
        assertEquals(3_000L, native.startedAt)
        assertEquals(3_500, currentTime)
        assertNull(pmtiles.startedAt)
        runCurrent()
        assertTrue(remote.cancelled)
    }

    @Test
    fun lateOnlineRouteDoesNotWaitForANativeRouterThatKeepsComputing() = runTest {
        val native = TimedRouting(this, 40_000, Result.success(offline), keepsComputing = true)
        val provider = FallbackRoutingProvider(finds("online", 5_000), native, finds("pmtiles", 1)) { free }
        // Rerouting calls it this way, and withContext would wait for anything still attached to its job.
        val route = withContext(CoroutineName("reroute")) { provider.plan().getOrThrow() }
        assertEquals("online", route.routeId)
        assertEquals(3_000L, native.startedAt)
        assertEquals(5_000, currentTime)
    }

    @Test
    fun nativeRouteStillCountsAfterTheOnlineRequestFailsLate() = runTest {
        val pmtiles = finds("pmtiles", 1)
        val route = FallbackRoutingProvider(fails(4_000), finds("native", 3_000), pmtiles) { free }.plan().getOrThrow()
        assertEquals("native", route.routeId)
        assertEquals(6_000, currentTime)
        assertNull(pmtiles.startedAt)
    }

    @Test
    fun pmtilesStartsOnceTheOnlineRequestHasHadTenSeconds() = runTest {
        val remote = finds("online", 30_000)
        val pmtiles = finds("pmtiles", 700)
        val route = FallbackRoutingProvider(remote, fails(100), pmtiles) { free }.plan().getOrThrow()
        assertEquals("pmtiles", route.routeId)
        assertEquals(10_000L, pmtiles.startedAt)
        assertEquals(10_700, currentTime)
        runCurrent()
        assertTrue(remote.cancelled)
    }

    @Test
    fun pmtilesStartsAsSoonAsBothOthersHaveFailed() = runTest {
        val onlineLast = finds("pmtiles", 1)
        assertTrue(FallbackRoutingProvider(fails(6_000), fails(100), onlineLast) { free }.plan().isSuccess)
        assertEquals(6_000L, onlineLast.startedAt)

        val before = currentTime
        val nativeLast = finds("pmtiles", 1)
        assertTrue(FallbackRoutingProvider(finds("online", 50_000), fails(12_000), nativeLast) { free }.plan().isSuccess)
        assertEquals(before + 15_000, nativeLast.startedAt)
    }

    @Test
    fun onlineRouteBeatsPmtilesWhenItComesFirst() = runTest {
        suspend fun plan(onlineMs: Long) = FallbackRoutingProvider(finds("online", onlineMs), fails(100), finds("pmtiles", 5_000)) { free }.plan().getOrThrow()
        assertEquals("online", plan(8_000).routeId)
        assertEquals(8_000, currentTime)
        assertEquals("online", plan(12_000).routeId)
        assertEquals(20_000, currentTime)
    }

    @Test
    fun riderWithoutAnOfflineMapGetsTheLateOnlineRoute() = runTest {
        val route = FallbackRoutingProvider(finds("online", 40_000), fails(10), fails(10)) { free }.plan().getOrThrow()
        assertEquals("online", route.routeId)
        assertEquals(40_000, currentTime)
    }

    @Test
    fun onlineRequestThatNeverEndsLeavesThePmtilesFailure() = runTest {
        val remote = TimedRouting(this, 3_600_000, Result.success(online), keepsComputing = true)
        val result = FallbackRoutingProvider(remote, fails(10, "no tiles"), fails(10, "no map")) { free }.plan()
        assertEquals("no map", result.exceptionOrNull()?.message)
        assertEquals(FallbackRoutingProvider.ONLINE_LIMIT_MS, currentTime)
    }

    @Test
    fun onlineRequestIsCancelledAtItsLimitWhileALocalRouterStillRuns() = runTest {
        val remote = finds("online", 3_600_000)
        val route = FallbackRoutingProvider(remote, finds("native", 90_000), fails(1)) { free }.plan().getOrThrow()
        assertEquals("native", route.routeId)
        assertEquals(FallbackRoutingProvider.ONLINE_LIMIT_MS, remote.cancelledAt)
    }

    @Test
    fun callerThatIsAlreadyCancelledStartsNothing() = runTest {
        val remote = finds("online", 1)
        // Starts new coroutines at once, as another thread could, so only a check up front can prevent the request.
        val inline = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
        }
        launch(inline) {
            currentCoroutineContext().cancel()
            FallbackRoutingProvider(remote, fails(1), fails(1)) { free }.plan()
        }.join()
        assertNull(remote.startedAt)
    }

    @Test
    fun callerCancelledDuringANativeInterruptGetsNoOtherRoute() = runTest {
        val pmtiles = finds("pmtiles", 1)
        var result: Result<NavigationRoute>? = null
        launch {
            val caller = currentCoroutineContext()
            val native = FixedRouting(Result.success(offline)) {
                caller.cancel()
                throw CancellationException("interrupted")
            }
            result = FallbackRoutingProvider(null, native, pmtiles) { free }.plan()
        }.join()
        assertNull(result)
        assertNull(pmtiles.startedAt)
    }

    @Test
    fun cancelledCallerStopsEveryRouter() = runTest {
        val remote = finds("online", 30_000)
        val native = finds("native", 30_000)
        val whileNative = launch { FallbackRoutingProvider(remote, native, fails(1)) { free }.plan() }
        advanceTimeBy(4_000)
        whileNative.cancelAndJoin()
        runCurrent()
        assertTrue(remote.cancelled)
        assertTrue(native.cancelled)

        val pmtiles = finds("pmtiles", 30_000)
        val whilePmtiles = launch { FallbackRoutingProvider(finds("online", 30_000), fails(1), pmtiles) { free }.plan() }
        advanceTimeBy(11_000)
        whilePmtiles.cancelAndJoin()
        runCurrent()
        assertTrue(pmtiles.cancelled)
    }

    @Test
    fun cancellationInsideTheNativeRouterOnlyFailsThatRouter() = runTest {
        val native = FixedRouting(Result.success(offline)) { throw CancellationException("interrupted") }
        val route = FallbackRoutingProvider(null, native, finds("pmtiles", 1)) { free }.plan().getOrThrow()
        assertEquals("pmtiles", route.routeId)
    }

    @Test
    fun accessLostDuringASlowOnlineRequestDiscardsPaidRoutes() = runTest {
        var access = free.copy(tier = RideHudTier.PRO_SUBSCRIPTION)
        val provider = FallbackRoutingProvider(finds("online", 5_000), finds("native", 3_000), finds("pmtiles", 1)) { access }
        launch {
            delay(4_000)
            access = free
        }
        val downgraded = provider.plan(RideStyle.SCENIC).getOrThrow()
        assertEquals("pmtiles", downgraded.routeId)
        assertEquals(RideStyle.BALANCED, downgraded.rideStyle)
        assertNull(downgraded.fallbackFrom)

        access = free.copy(tier = RideHudTier.PRO_SUBSCRIPTION)
        val noTiles = FallbackRoutingProvider(finds("online", 30_000), fails(1), finds("pmtiles", 1)) { access }
        assertEquals(RideStyle.SCENIC, noTiles.plan(RideStyle.SCENIC).getOrThrow().fallbackFrom)
    }

    @Test
    fun changeToLifetimeDropsTheLateOnlineRouteAndKeepsTheNativeOne() = runTest {
        var access = free.copy(tier = RideHudTier.PRO_SUBSCRIPTION)
        launch {
            delay(4_000)
            access = free.copy(tier = RideHudTier.PRO_LIFETIME)
        }
        val route = FallbackRoutingProvider(finds("online", 5_000), finds("native", 4_000), finds("pmtiles", 1)) { access }.plan(RideStyle.SCENIC).getOrThrow()
        assertEquals("native", route.routeId)
        assertEquals(RideStyle.SCENIC, route.rideStyle)
        assertEquals(7_000, currentTime)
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
