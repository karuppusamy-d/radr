package net.techbuz.ridehud.ui

import android.app.Application
import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.navigation.NearbyResult
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.map.MapTap
import net.techbuz.ridehud.map.TapSource
import net.techbuz.ridehud.map.TappedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class SelectedPlaceTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val here = GeoPoint(13.05, 80.25)
    private fun tap(source: TapSource, name: String? = null, kind: String? = null, local: String? = null) =
        MapTap(here, TappedPlace(source, here, name, local, kind))

    @Test
    fun aTappedMarkerOpensWithTheRidersOwnName() {
        val mine = listOf(RouteStop(GeoPoint(13.2, 80.2), "Far"), RouteStop(here, "Dad's shop"))
        assertEquals("Dad's shop", tap(TapSource.SAVED).toSelectedPlace(context, emptyList(), mine, emptyList())?.name)
        assertNull(tap(TapSource.TRIP).toSelectedPlace(context, emptyList(), emptyList(), emptyList()))
        val result = SearchResult("1", "Shell", "Fuel, Adyar - 2.3 km", here, isOffline = true)
        val opened = tap(TapSource.RESULT).toSelectedPlace(context, emptyList(), emptyList(), listOf(NearbyResult(result)))!!
        assertEquals("Shell" to "Fuel, Adyar", opened.name to opened.detail(context))
    }

    // At zoom 8 the map rounds a marker's position to steps of about 19 m.
    @Test
    fun aMarkerOpensWhenTheMapIsZoomedOut() {
        val stop = RouteStop(GeoPoint(13.05009, 80.25009), "Lunch")
        val home = RouteStop(GeoPoint(13.05002, 80.25), "Home")
        val pump = SearchResult("1", "Pump", "Fuel", stop.point)
        val farPump = SearchResult("2", "Far pump", "Fuel", GeoPoint(13.06, 80.25))
        assertEquals("Lunch", tap(TapSource.TRIP).toSelectedPlace(context, listOf(RouteStop(GeoPoint(13.4, 80.2), "Hill"), stop), listOf(home), emptyList())?.name)
        assertEquals("Home", tap(TapSource.SAVED).toSelectedPlace(context, listOf(stop), listOf(home), emptyList())?.name)
        assertEquals("Pump", tap(TapSource.RESULT).toSelectedPlace(context, emptyList(), emptyList(), listOf(NearbyResult(farPump), NearbyResult(pump)))?.name)
    }

    @Test
    fun anUnnamedPlaceIsCalledByItsTypeOnce() {
        val pump = tap(TapSource.POI, kind = "fuel").toSelectedPlace(context, emptyList(), emptyList(), emptyList())!!
        assertEquals(context.getString(R.string.place_type_fuel), pump.name)
        assertEquals("", pump.detail(context))
        val named = tap(TapSource.POI, name = "Shell", kind = "fuel").toSelectedPlace(context, emptyList(), emptyList(), emptyList())!!
        assertEquals("Shell" to pump.name, named.name to named.detail(context))
        assertEquals("${pump.name} in Adyar", named.copy(area = "Adyar").detail(context))
    }

    @Test
    fun anEmptySpotOpensNothingButAPressDropsAPin() {
        val empty = MapTap(here, roadName = "ECR")
        assertNull(empty.toSelectedPlace(context, emptyList(), emptyList(), emptyList()))
        assertEquals("Dropped pin" to "Near ECR", empty.toDroppedPin(context).let { it.name to it.detail(context) })
    }

    @Test
    fun theSheetKnowsWhatThePlaceIsOnThisTrip() {
        val end = RouteStop(GeoPoint(13.4, 80.2), "Hill")
        val stops = listOf(RouteStop(GeoPoint(13.1, 80.2), "Tea"), RouteStop(here, "Lunch"))
        fun role(name: String, point: GeoPoint?) = tripRole(SelectedPlace(name, point), stops, end)
        assertEquals(TripRole.Stop(1), role("Lunch", here))
        assertEquals(TripRole.Destination, role("Hill", end.point))
        assertEquals("a sign of the same place a few meters away", TripRole.Stop(1), role("Lunch", GeoPoint(13.0505, 80.25)))
        assertEquals("the shop next door", TripRole.None, role("Bakery", GeoPoint(13.0505, 80.25)))
        assertEquals(TripRole.None, role("Online result", null))
    }

    @Test
    fun twoPinsCloseTogetherAreDifferentPlaces() {
        val first = MapTap(here).toDroppedPin(context)
        val second = MapTap(GeoPoint(13.0505, 80.25)).toDroppedPin(context)
        val end = RouteStop(here, first.name)
        assertEquals(TripRole.None, tripRole(second, emptyList(), end))
        assertEquals(TripRole.Destination, tripRole(first, emptyList(), end))
    }
}
