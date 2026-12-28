package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.LocationProvider
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.joinLegs
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RouteWithStopsTest {
    // One degree of latitude is about 111 km, so 0.01 is about 1.1 km.
    private fun north(steps: Double, east: Double = 80.25) = GeoPoint(13.0 + steps / 100, east)

    private fun leg(from: GeoPoint, to: GeoPoint, label: String): NavigationRoute {
        val meters = ReplayNavigationEngine.haversineMeters(from, to).toInt()
        return NavigationRoute(
            "leg-$label", label, RiderProfile.MOTORCYCLE, meters, listOf(from, to),
            listOf(
                RouteManeuver("v-1", ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Road", from, 0),
                RouteManeuver("v-2", ManeuverType.ARRIVE, ManeuverModifier.NONE, label, to, meters),
            ),
        )
    }

    private val home = north(0.0)
    private val cafe = RouteStop(north(1.0), "Cafe")
    private val outAndBack = joinLegs(listOf(leg(home, cafe.point, "Cafe"), leg(cafe.point, home, "Home")), listOf(cafe))

    @Test
    fun aRoadWithoutANameNeverShowsTheNameOfTheStop() {
        val unnamed = leg(home, cafe.point, "Cafe").let { l -> l.copy(maneuvers = l.maneuvers.map { it.copy(roadName = "Cafe") }) }
        val route = joinLegs(listOf(unnamed, leg(cafe.point, home, "Home")), listOf(cafe))
        assertEquals(listOf("", "Cafe", "Home"), route.maneuvers.map { it.roadName })
    }

    private class Fixes : LocationProvider {
        val fixes = MutableSharedFlow<LocationFix>(extraBufferCapacity = 64)

        override suspend fun lastKnownLocation(): LocationFix? = null

        override fun locationUpdates(intervalMs: Long): Flow<LocationFix> = fixes
    }

    private fun ride(route: NavigationRoute, vararg points: GeoPoint): List<NavigationProgress> {
        val seen = mutableListOf<NavigationProgress>()
        runTest {
            val gps = Fixes()
            val engine = ReplayNavigationEngine(gps, backgroundScope, epochSecondsProvider = { 0L })
            engine.startNavigation(route)
            runCurrent()
            points.forEachIndexed { i, point ->
                gps.fixes.emit(LocationFix(point, 5.0, 10.0, null, i * 1_000L))
                runCurrent()
                seen += engine.progress.value
            }
        }
        return seen
    }

    @Test
    fun legsBecomeOneRouteThatArrivesAtEachStop() {
        assertEquals(listOf(home, cafe.point, home), outAndBack.geometry)
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE, ManeuverType.ARRIVE), outAndBack.maneuvers.map { it.maneuverType })
        assertEquals(listOf("Road", "Cafe", "Home"), outAndBack.maneuvers.map { it.roadName })
        assertEquals(3, outAndBack.maneuvers.map { it.maneuverId }.toSet().size)
        assertEquals(outAndBack.totalDistanceMeters, outAndBack.maneuvers.last().distanceFromStartMeters)
        assertEquals("Home", outAndBack.destinationLabel)
        assertThrows(IllegalArgumentException::class.java) { joinLegs(listOf(outAndBack), listOf(cafe)) }
    }

    @Test
    fun aTripHomeThroughAStopOnlyArrivesOnTheWayBack() {
        val seen = ride(outAndBack, home, north(0.4), north(0.8), north(1.0), north(0.6), north(0.2), home)
        assertEquals(List(6) { SessionState.NAVIGATING } + SessionState.ARRIVED, seen.map { it.state })
        assertEquals(listOf("Cafe", "Cafe", "Cafe"), seen.take(3).map { it.roadName })
        assertEquals(listOf(1, 1, 1, 0, 0, 0, 0), seen.map { it.remainingStops.size })
        assertEquals("Home", seen[4].roadName)
    }

    @Test
    fun passingTheDestinationOnTheWayToAStopIsNotAnArrival() {
        val shop = RouteStop(north(2.0), "Shop")
        val end = north(1.0)
        val route = joinLegs(listOf(leg(home, shop.point, "Shop"), leg(shop.point, end, "End")), listOf(shop))
        val seen = ride(route, home, north(0.5), end, north(1.5), shop.point, north(1.5), end)
        assertEquals(SessionState.NAVIGATING, seen[2].state)
        assertEquals(SessionState.ARRIVED, seen.last().state)
    }

    @Test
    fun parkingJustShortOfAStopCountsAsAVisitEvenWhenTheRiderLeavesAnotherWay() {
        // About 20 m short of the stop, then off to the side.
        val seen = ride(outAndBack, home, north(0.8), north(0.982), GeoPoint(13.0098, 80.2540))
        assertEquals(1, seen[1].remainingStops.size)
        assertEquals("Cafe", seen[2].roadName)
        assertEquals(0, seen[2].remainingStops.size)
        assertEquals(SessionState.OFF_ROUTE, seen[3].state)
        assertEquals(0, seen[3].remainingStops.size)
        assertEquals(outAndBack.routeId, seen[3].routeId)
    }

    @Test
    fun aStopStaysOnTheListWhenTheRiderTurnsOffBeforeIt() {
        val seen = ride(outAndBack, home, north(0.5), GeoPoint(13.005, 80.2540))
        assertEquals(SessionState.OFF_ROUTE, seen.last().state)
        assertEquals(listOf(cafe), seen.last().remainingStops)
    }

    // Somebody who starts late along the way has less to ride than the route says.
    @Test
    fun whereTheRiderMetTheRouteCountsForAnArrival() {
        val route = leg(home, north(2.0), "Home").copy(noArrivalBeforeMeters = 1_100)
        fun rideFrom(start: Double) = ride(route, *(0..10).map { north(start + (2.0 - start) * it / 10) }.toTypedArray()).last().state
        assertEquals(SessionState.ARRIVED, rideFrom(1.4))
        assertEquals(SessionState.NAVIGATING, ride(route.copy(noArrivalBeforeMeters = 3_000), home, north(1.0), north(2.0)).last().state)
    }
}
