package net.techbuz.ridehud.ui.group

import android.os.Looper
import androidx.lifecycle.viewmodel.CreationExtras
import kotlinx.coroutines.runBlocking
import net.techbuz.ridehud.data.group.HILLS
import net.techbuz.ridehud.data.navigation.NearbyPlaces
import net.techbuz.ridehud.data.pins.PinRole
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.navigation.TestRideHudApplication
import net.techbuz.ridehud.navigation.at
import net.techbuz.ridehud.navigation.road
import net.techbuz.ridehud.navigation.sharedRoute
import net.techbuz.ridehud.offline.valhalla.LatLon
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchResult
import org.junit.Assert.assertEquals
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
            app.container.savedPins.setHomeOrWork(PinRole.HOME, "Home", GeoPoint(13.0, 80.0))
            app.container.savedPins.add("Tea stall", GeoPoint(13.1, 80.1))
        }
        val model = GroupRideViewModel.factory(app.container, mayLocate = false).create(GroupRideViewModel::class.java, CreationExtras.Empty)
        model.rideTogether(HILLS, null)
        model.pickMeetingPoint(true)
        val deadline = System.nanoTime() + 10_000_000_000
        while (model.ui.value.create?.saved.isNullOrEmpty() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals(listOf("Tea stall"), model.ui.value.create?.saved?.map { it.label })
    }
}
