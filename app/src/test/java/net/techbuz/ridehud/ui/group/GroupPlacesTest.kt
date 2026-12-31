package net.techbuz.ridehud.ui.group

import android.os.Looper
import androidx.lifecycle.viewmodel.CreationExtras
import kotlinx.coroutines.runBlocking
import net.techbuz.ridehud.data.group.HILLS
import net.techbuz.ridehud.data.navigation.NearbyPlaces
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.pins.PinRole
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.Geocoder
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.map.MapTap
import net.techbuz.ridehud.map.TapSource
import net.techbuz.ridehud.map.TappedPlace
import net.techbuz.ridehud.navigation.TestRideHudApplication
import net.techbuz.ridehud.navigation.at
import net.techbuz.ridehud.navigation.road
import net.techbuz.ridehud.navigation.sharedRoute
import net.techbuz.ridehud.offline.valhalla.LatLon
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = TestRideHudApplication::class)
class GroupPlacesTest {
    @Test
    fun `places beside the line are offered from where the leader is`() {
        val shared = sharedRoute(road(0 to 0, 0 to 30_000), 9_000 to "Cafe")
        // [east] is how far the place is from the line.
        fun place(kind: String, east: Int, north: Int) = PlaceSearchResult(
            id = north.toLong(), name = "$kind $north", nameEn = null, category = kind, kind = kind, location = at(east, north).let { LatLon(it.latitude, it.longitude) },
            context = null, isGenericName = false, importance = 0.0, distanceMeters = 100.0, score = 0.0,
        )
        val all = listOf(place("fuel", 50, 2_000), place("fuel", 50, 12_000), place("fuel", 400, 13_000), place("toilets", -60, 8_000))
        val nearby = NearbyPlaces(nearest = { _, category, _, _ -> if (category == "drinking_water") Result.failure(IllegalStateException()) else Result.success(all.filter { it.category == category }) })
        val found = runBlocking { shared.stopsFrom(nearby, 5_000.0) }
        assertEquals("on the line, ahead, and in the order of the ride", listOf("toilets 8000" to 8_000, "fuel 12000" to 12_000), found.map { it.place.label to it.alongMeters.roundToInt() })
    }

    // A stop there would not be stored.
    @Test
    fun `places at the start and at the end of the line are not offered`() {
        val shared = sharedRoute(road(0 to 0, 0 to 30_000))
        fun found(from: Double, vararg north: Int) = runBlocking {
            val all = north.map { n ->
                PlaceSearchResult(
                    id = n.toLong(), name = "fuel $n", nameEn = null, category = "fuel", kind = "fuel", location = at(50, n).let { LatLon(it.latitude, it.longitude) },
                    context = null, isGenericName = false, importance = 0.0, distanceMeters = 100.0, score = 0.0,
                )
            }
            shared.stopsFrom(NearbyPlaces(nearest = { _, category, _, _ -> Result.success(all.filter { it.category == category }) }), from).map { it.place.label }
        }
        assertEquals(listOf("fuel 500"), found(0.0, -20, 0, 500))
        assertEquals(listOf("fuel 29900"), found(29_000.0, 29_900, 30_000, 30_040))
        assertEquals(emptyList<String>(), found(shared.line.lengthMeters, 30_000, 30_040))
    }

    // One wrong tap there would send it to the whole group.
    @Test
    fun `home is not offered as a meeting point`() {
        val app = RuntimeEnvironment.getApplication() as TestRideHudApplication
        runBlocking {
            app.container.savedPins.setHomeOrWork(PinRole.HOME, "Home", GeoPoint(13.0005, 80.0))
            app.container.savedPins.add("Tea stall", GeoPoint(13.1, 80.1))
        }
        val model = GroupRideViewModel.factory(app.container, mayLocate = false).create(GroupRideViewModel::class.java, CreationExtras.Empty)
        fun await(isThere: () -> Boolean) {
            val deadline = System.nanoTime() + 10_000_000_000
            while (!isThere() && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
        }
        // It starts at Home.
        model.rideTogether(HILLS, null)
        await { model.ui.value.create?.meetingPoint != null }
        assertEquals("Hill Cafe", model.ui.value.create?.meetingPoint?.label)
        model.pickMeetingPoint(null)
        await { model.ui.value.create?.meeting?.run { saved.isNotEmpty() && suggested != null } == true }
        val meeting = checkNotNull(model.ui.value.create?.meeting)
        assertEquals(listOf("Hill Cafe") to listOf("Tea stall"), meeting.onTrip.map { it.place.label } to meeting.saved.map { it.place.label })
        assertNotNull("no map is installed", meeting.gap)
    }

    // What the maps of a region answer: [all] places of a kind, closest first, at most as many as asked for.
    private class Region(private val all: List<PlaceSearchResult>) {
        val nearby = NearbyPlaces(
            nearest = { focus, category, kind, limit ->
                val here = GeoPoint(focus.latitude, focus.longitude)
                Result.success(
                    all.filter { it.category == category && it.kind == kind }.map { it.copy(distanceMeters = ReplayNavigationEngine.haversineMeters(here, GeoPoint(it.location.latitude, it.location.longitude))) }
                        .sortedBy { it.distanceMeters }.take(limit),
                )
            },
        )
    }

    private var nextId = 0L

    private fun place(category: String, kind: String, east: Int, north: Int, name: String = "$kind $east,$north") = PlaceSearchResult(
        id = nextId++, name = name, nameEn = null, category = category, kind = kind, location = at(east, north).let { LatLon(it.latitude, it.longitude) },
        context = "Old Town", isGenericName = false, importance = 0.0, distanceMeters = null, score = 0.0,
    )

    @Test
    fun `fuel, tea and food beside the start of the route are suggested in the order of the ride`() {
        val region = Region(
            listOf(
                place("fuel", "fuel", 50, 300), place("fuel", "fuel", 50, 4_000), place("fuel", "fuel", 400, 4_500), place("fuel", "fuel", 50, 6_000), place("fuel", "fuel", 50, 7_000),
                place("food", "cafe", -50, 5_000), place("food", "cafe", -50, 16_000),
                place("food", "restaurant", 50, 9_000), place("food", "fast_food", 50, 3_000), place("food", "fast_food", 50, 10_000), place("food", "ice_cream", 50, 2_000),
            ),
        )
        val found = runBlocking { region.nearby.meetingPlacesAlong(road(0 to 0, 0 to 60_000), listOf(at(0, 0))) }
        assertEquals(
            "at most two of each, not far off, not later than 15 km and not where the leader is",
            listOf("fast_food 50,3000", "fuel 50,4000", "cafe -50,5000", "fuel 50,6000", "restaurant 50,9000"), found.map { it.place.label },
        )
        assertEquals(listOf(MeetingType.MEAL, MeetingType.FUEL, MeetingType.TEA, MeetingType.FUEL, MeetingType.MEAL), found.map { it.type })
        assertFalse("the distance is from a point that means nothing to the leader", found.any { "km" in it.detail.orEmpty() })
    }

    @Test
    fun `a street full of cafes at the leader does not hide the ones further on`() {
        val street = (0 until 400).map { place("food", "cafe", 20, it) }
        val further = listOf(place("food", "cafe", 20, 900), place("food", "cafe", 20, 1_200))
        val region = Region(street + further)
        val names = further.map { it.name }
        assertEquals("along the route", names, runBlocking { region.nearby.meetingPlacesAlong(road(0 to 0, 0 to 5_000), listOf(at(0, 0))) }.map { it.place.label })
        assertEquals("around the leader", names, runBlocking { region.nearby.meetingPlacesAround(at(0, 0), listOf(at(0, 0))) }.map { it.place.label })
    }

    // Often the same company on both sides of a highway.
    @Test
    fun `two pumps with one name side by side are one suggestion, and the next pump is the other`() {
        val region = Region(listOf(place("fuel", "fuel", -50, 2_000, "Fuel station"), place("fuel", "fuel", 50, 2_020, "Fuel station"), place("fuel", "fuel", 50, 4_000), place("fuel", "fuel", 50, 6_000)))
        val expected = listOf("Fuel station", "fuel 50,4000")
        assertEquals("along the route", expected, runBlocking { region.nearby.meetingPlacesAlong(road(0 to 0, 0 to 9_000), listOf(at(0, 0))) }.map { it.place.label })
        assertEquals("around the leader", expected, runBlocking { region.nearby.meetingPlacesAround(at(0, 0), listOf(at(0, 0))) }.map { it.place.label })
    }

    @Test
    fun `the search shows every place with the name, and the merged one only without places on the phone`() {
        class Answers(vararg val found: SearchResult) : Geocoder {
            override suspend fun search(query: String, focusPoint: GeoPoint?) = Result.success(found.toList())
        }
        val stalls = Answers(SearchResult("1", "Tea stall", "Cafe, Old Town", at(0, 0)), SearchResult("2", "Tea stall", "Cafe, New Town", at(0, 5_000)))
        val merged = Answers(SearchResult("3", "Tea stall", "12 km away", at(0, 0)))
        fun found(onPhone: Geocoder) = runBlocking { meetingPlacesNamed("Tea stall", at(0, 0), onPhone, merged) }.map { it.point to it.detail }
        assertEquals(listOf(at(0, 0) to "Cafe, Old Town", at(0, 5_000) to "Cafe, New Town"), found(stalls))
        assertEquals("its distance is from another place", listOf(at(0, 0) to null), found(Answers()))
    }

    @Test
    fun `places around the start are the closest ones, but never close to a private place`() {
        val home = at(0, 3_000)
        val region = Region(listOf(place("fuel", "fuel", 0, 200), place("fuel", "fuel", 0, 2_800), place("fuel", "fuel", 0, 5_000), place("food", "cafe", 700, 0), place("food", "restaurant", 0, 20_000)))
        val found = runBlocking { region.nearby.meetingPlacesAround(at(0, 0), listOf(at(0, 0), home)) }
        assertEquals(listOf("cafe 700,0", "fuel 0,5000"), found.map { it.place.label })
        assertEquals(emptyList<MeetingPlace>(), runBlocking { region.nearby.meetingPlacesAlong(road(0 to 0, 0 to 400), listOf(at(0, 0))) })
        val broken = NearbyPlaces(nearest = { _, _, _, _ -> Result.failure(IllegalStateException()) })
        assertEquals(emptyList<MeetingPlace>(), runBlocking { broken.meetingPlacesAround(at(0, 0), emptyList()) + broken.meetingPlacesAlong(road(0 to 0, 0 to 9_000), emptyList()) })
    }

    @Test
    fun `a tap is named by the place, its type, its road or not at all`() {
        val app = RuntimeEnvironment.getApplication()
        val here = at(0, 0)
        fun name(tap: MapTap) = tap.toMeetingPlace(app).run { place.label to detail }
        assertEquals("City Fuels" to "Fuel station", name(MapTap(here, TappedPlace(TapSource.POI, at(5, 5), "City Fuels", kind = "fuel"), "Lake Road")))
        assertEquals("Fuel station" to null, name(MapTap(here, TappedPlace(TapSource.POI, at(5, 5), kind = "fuel"), "Lake Road")))
        assertEquals("Lake Road" to null, name(MapTap(here, roadName = "Lake Road")))
        assertEquals("Dropped pin" to null, name(MapTap(here)))
    }
}
