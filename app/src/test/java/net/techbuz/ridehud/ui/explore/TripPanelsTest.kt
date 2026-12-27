package net.techbuz.ridehud.ui.explore

import android.app.Application
import android.content.Context
import net.techbuz.ridehud.data.navigation.LineOffset
import net.techbuz.ridehud.data.navigation.NearbyResult
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.MAX_STOPS
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.UnitSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class TripPanelsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private fun north(steps: Int, name: String) = RouteStop(GeoPoint(13.0 + steps / 100.0, 80.2), name)
    private val draft = TripDraft.of(listOf(north(20, "Tea"), north(60, "Lunch")), north(90, "Hill"))
    private fun TripDraft.names() = places.map { it.label }

    @Test
    fun aDraftMovesPlacesAndTheLastOneIsTheDestination() {
        assertFalse(draft.changed)
        val moved = draft.move(2, 0)
        assertEquals(listOf("Hill", "Tea", "Lunch"), moved.names())
        assertTrue(moved.changed)
        assertEquals("rows keep their identity while they move", listOf(2, 0, 1), moved.rows.map { it.id })
        assertEquals(draft, draft.move(0, -1))
        assertEquals(draft, draft.move(1, 1))
    }

    @Test
    fun aDraftAlwaysKeepsADestination() {
        val one = draft.remove(2).remove(0)
        assertEquals(listOf("Lunch"), one.names())
        assertFalse(one.canRemove)
        assertEquals(one, one.remove(0))
    }

    @Test
    fun aNewStopGoesWhereItFitsAndNeverAfterTheDestination() {
        assertEquals(listOf("Tea", "Fuel", "Lunch", "Hill"), draft.add(north(40, "Fuel"), north(0, "").point).names())
        assertEquals(listOf("Fuel", "Tea", "Lunch", "Hill"), draft.add(north(10, "Fuel"), north(0, "").point).names())
        assertEquals(listOf("Tea", "Lunch", "Fuel", "Hill"), draft.add(north(80, "Fuel"), null).names())
        val twice = draft.add(north(20, "Tea"), north(0, "").point)
        assertEquals(4, twice.rows.map { it.id }.toSet().size)
        val full = TripDraft.of(List(MAX_STOPS) { north(it, "S$it") }, north(90, "Hill"))
        assertFalse(full.canAdd)
        assertEquals(full, full.add(north(50, "More"), null))
    }

    @Test
    fun theSummarySaysWhatIsAvoided() {
        val all = RouteAvoid(highways = true, tolls = true, ferries = true)
        assertEquals("avoiding highways, tolls and ferries", avoidSummary(context, all, RiderProfile.MOTORCYCLE))
        assertEquals("avoiding ferries", avoidSummary(context, all, RiderProfile.BICYCLE))
        assertNull(avoidSummary(context, RouteAvoid(), RiderProfile.MOTORCYCLE))
    }

    @Test
    fun distancesSayWhatTheyAreMeasuredFrom() {
        val metric = UnitSystem.METRIC
        val here = GeoPoint(13.0, 80.2)
        val place = GeoPoint(13.1, 80.2)
        assertEquals("On your route", placeDistance(context, place, 12.0, here, metric))
        assertEquals("${RideHudFormat.distance(context, 400, metric)} from your route", placeDistance(context, place, 400.0, here, metric))
        assertTrue(placeDistance(context, place, null, here, metric)!!.endsWith(" away in a straight line"))
        assertNull(placeDistance(context, place, null, null, metric))
        assertNull(placeDistance(context, null, null, here, metric))
        val result = SearchResult("1", "Pump", "Fuel - 1 km (offline)", place)
        assertEquals("Fuel - 1 km (offline)", nearbySubtitle(context, NearbyResult(result), metric))
        assertEquals("On your route, ${RideHudFormat.distance(context, 2_000, metric)} ahead", nearbySubtitle(context, NearbyResult(result, LineOffset(5.0, 2_000.0)), metric))
    }

    @Test
    fun theRideBarWaitsForTheFirstPosition() = assertNull(rideSummary(context, null, RideHudSettings(), 0))

    @Test
    fun longRidesAreShownInHours() {
        assertEquals(listOf("59 min", "1 hr", "2 hr 5 min"), listOf(59, 60, 125).map { RideHudFormat.duration(context, it) })
    }
}
