package com.radr.app.ui

import com.radr.app.data.navigation.NearbyResult
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.domain.navigation.SearchResult
import com.radr.app.map.MapTap
import com.radr.app.map.TapSource
import com.radr.app.map.TappedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectedPlaceTest {
    private val here = GeoPoint(13.05, 80.25)
    private fun tap(source: TapSource, name: String? = null, kind: String? = null, local: String? = null) =
        MapTap(here, TappedPlace(source, here, name, local, kind))

    @Test
    fun aTappedMarkerOpensWithTheRidersOwnName() {
        val mine = listOf(RouteStop(GeoPoint(13.2, 80.2), "Far"), RouteStop(here, "Dad's shop"))
        assertEquals("Dad's shop", tap(TapSource.SAVED).toSelectedPlace(emptyList(), mine, emptyList())?.name)
        assertNull(tap(TapSource.TRIP).toSelectedPlace(emptyList(), emptyList(), emptyList()))
        val result = SearchResult("1", "Shell", "Fuel, Adyar - 2.3 km (offline)", here)
        val opened = tap(TapSource.RESULT).toSelectedPlace(emptyList(), emptyList(), listOf(NearbyResult(result)))!!
        assertEquals("Shell" to "Fuel, Adyar", opened.name to opened.detail)
    }

    // At zoom 8 the map rounds a marker's position to steps of about 19 m.
    @Test
    fun aMarkerOpensWhenTheMapIsZoomedOut() {
        val stop = RouteStop(GeoPoint(13.05009, 80.25009), "Lunch")
        val home = RouteStop(GeoPoint(13.05002, 80.25), "Home")
        val pump = SearchResult("1", "Pump", "Fuel", stop.point)
        val farPump = SearchResult("2", "Far pump", "Fuel", GeoPoint(13.06, 80.25))
        assertEquals("Lunch", tap(TapSource.TRIP).toSelectedPlace(listOf(RouteStop(GeoPoint(13.4, 80.2), "Hill"), stop), listOf(home), emptyList())?.name)
        assertEquals("Home", tap(TapSource.SAVED).toSelectedPlace(listOf(stop), listOf(home), emptyList())?.name)
        assertEquals("Pump", tap(TapSource.RESULT).toSelectedPlace(emptyList(), emptyList(), listOf(NearbyResult(farPump), NearbyResult(pump)))?.name)
    }

    @Test
    fun anUnnamedPlaceIsCalledByItsTypeOnce() {
        val pump = tap(TapSource.POI, kind = "fuel").toSelectedPlace(emptyList(), emptyList(), emptyList())!!
        assertEquals("", pump.detail)
        val named = tap(TapSource.POI, name = "Shell", kind = "fuel").toSelectedPlace(emptyList(), emptyList(), emptyList())!!
        assertEquals("Shell" to pump.name, named.name to named.detail)
        assertEquals("${pump.name} in Adyar", named.copy(area = "Adyar").detail)
    }

    @Test
    fun anEmptySpotOpensNothingButAPressDropsAPin() {
        val empty = MapTap(here, roadName = "ECR")
        assertNull(empty.toSelectedPlace(emptyList(), emptyList(), emptyList()))
        assertEquals("Dropped pin" to "Near ECR", empty.toDroppedPin().let { it.name to it.detail })
    }

    @Test
    fun theSheetKnowsWhatThePlaceIsOnThisTrip() {
        val end = RouteStop(GeoPoint(13.4, 80.2), "Hill")
        val stops = listOf(RouteStop(GeoPoint(13.1, 80.2), "Tea"), RouteStop(here, "Lunch"))
        fun role(name: String, point: GeoPoint?) = tripRole(SelectedPlace(name, point), stops, end)
        assertEquals(TripRole.Stop(1), role("Lunch", here))
        assertEquals(TripRole.Destination, role("Hill", end.point))
        assertEquals("a sign of the same place a few metres away", TripRole.Stop(1), role("Lunch", GeoPoint(13.0505, 80.25)))
        assertEquals("the shop next door", TripRole.None, role("Bakery", GeoPoint(13.0505, 80.25)))
        assertEquals(TripRole.None, role("Online result", null))
    }

    @Test
    fun twoPinsCloseTogetherAreDifferentPlaces() {
        val first = MapTap(here).toDroppedPin()
        val second = MapTap(GeoPoint(13.0505, 80.25)).toDroppedPin()
        val end = RouteStop(here, first.name)
        assertEquals(TripRole.None, tripRole(second, emptyList(), end))
        assertEquals(TripRole.Destination, tripRole(first, emptyList(), end))
    }
}
