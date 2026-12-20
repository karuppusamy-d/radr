package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.Geocoder
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.RoutingProvider
import com.radr.app.domain.navigation.SearchResult
import com.radr.core.protocol.RiderProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class FallbackProvidersTest {

    private class FixedRouting(private val result: Result<NavigationRoute>) : RoutingProvider {
        var calls = 0
        override suspend fun computeRoute(origin: GeoPoint, destination: GeoPoint, destinationLabel: String, profile: RiderProfile, originHeadingDegrees: Double?): Result<NavigationRoute> {
            calls += 1
            return result
        }
    }

    private class FixedGeocoder(private val result: Result<List<SearchResult>>) : Geocoder {
        override suspend fun search(query: String, focusPoint: GeoPoint?) = result
    }

    private val here = GeoPoint(13.0, 80.2)
    private val online = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE).copy(routeId = "online")
    private val offline = online.copy(routeId = "offline")

    private fun hit(title: String) = SearchResult(title, title, "", here)

    @Test
    fun routingPrefersOnlineAndFallsBackToTheOfflineGraph() = runBlocking {
        val ok = FallbackRoutingProvider(FixedRouting(Result.success(online)), FixedRouting(Result.success(offline)))
        assertEquals("online", ok.computeRoute(here, here, "x", RiderProfile.MOTORCYCLE).getOrThrow().routeId)

        val down = FallbackRoutingProvider(FixedRouting(Result.failure(IOException("HTTP 503"))), FixedRouting(Result.success(offline)))
        assertEquals("offline", down.computeRoute(here, here, "x", RiderProfile.MOTORCYCLE).getOrThrow().routeId)

        val keyless = FixedRouting(Result.success(offline))
        assertEquals("offline", FallbackRoutingProvider(null, keyless).computeRoute(here, here, "x", RiderProfile.MOTORCYCLE).getOrThrow().routeId)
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

        val failingOnline = OfflineFirstGeocoder(
            online = FixedGeocoder(Result.failure(IOException("offline"))),
            offline = FixedGeocoder(Result.success(listOf(hit("Vandalur")))),
            bundled = FixedGeocoder(Result.success(emptyList())),
        )
        assertEquals("Vandalur", failingOnline.search("van", here).getOrThrow().single().title)
        assertTrue(failingOnline.search("van", here).isSuccess)
    }

    @Test
    fun offlineRoutingChainPrefersValhallaAndFallsBackToPmtiles() = runBlocking {
        val valhallaRoute = online.copy(routeId = "offline-valhalla")
        val pmtilesRoute = online.copy(routeId = "offline-pmtiles")

        val valhallaFirst = FallbackRoutingProvider(
            online = null,
            offline = FallbackRoutingProvider(
                online = FixedRouting(Result.success(valhallaRoute)),
                offline = FixedRouting(Result.success(pmtilesRoute)),
            ),
        )
        assertEquals("offline-valhalla", valhallaFirst.computeRoute(here, here, "x", RiderProfile.MOTORCYCLE).getOrThrow().routeId)

        val valhallaMissing = FallbackRoutingProvider(
            online = null,
            offline = FallbackRoutingProvider(
                online = FixedRouting(Result.failure(IOException("tiles not installed"))),
                offline = FixedRouting(Result.success(pmtilesRoute)),
            ),
        )
        assertEquals("offline-pmtiles", valhallaMissing.computeRoute(here, here, "x", RiderProfile.MOTORCYCLE).getOrThrow().routeId)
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
