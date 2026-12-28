package net.techbuz.ridehud.navigation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.data.group.RegroupStop
import net.techbuz.ridehud.data.group.SharedRoute
import net.techbuz.ridehud.data.navigation.PersistedActiveRoute
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.data.navigation.SavedGroupWay
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.LocationProvider
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.offline.valhalla.RideStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext

// Made-up GPS through the real engine, tracker and rerouter.
@OptIn(ExperimentalCoroutinesApi::class)
class GroupWayTest {
    private class Request(val from: GeoPoint, val to: String, val stops: List<String>, val profile: RiderProfile, val style: RideStyle, val avoid: RouteAvoid)

    // 10 km north, with the cafe in the middle.
    private val straight = road(0 to 0, 0 to 10_000)
    private val outAndBack = road(0 to 0, 0 to 5_000, 0 to 0)
    private val block = road(0 to 0, 0 to 4_000, 4_000 to 4_000, 4_000 to 0, 0 to 0)

    private inner class Rider(private val scope: TestScope, val shared: SharedRoute, start: NavigationRoute = shared.route, var saved: SavedGroupWay = SavedGroupWay(shared.route.routeId)) : LocationProvider {
        var stops = shared.regroupStops
        var isRiding = true
        var isInGroup = true
        var hasSignal = true
        val requests = mutableListOf<Request>()
        val routes = mutableListOf(start)
        val notes = mutableListOf<String?>()
        private var clock = 100_000L
        private val gps = MutableSharedFlow<LocationFix>()
        private val engine = ReplayNavigationEngine(this, scope.backgroundScope)
        val progress get() = engine.progress.value
        val route get() = routes.last()
        private val router = object : RoutingProvider {
            override suspend fun computeRoute(
                origin: GeoPoint, destination: GeoPoint, destinationLabel: String, profile: RiderProfile, originHeadingDegrees: Double?, rideStyle: RideStyle, stops: List<RouteStop>,
                avoid: RouteAvoid,
            ): Result<NavigationRoute> {
                requests += Request(origin, destinationLabel, stops.map { it.label }, profile, rideStyle, avoid)
                if (!hasSignal) return Result.failure(IOException("no map here"))
                val places = stops + RouteStop(destination, destinationLabel)
                val points = listOf(origin) + places.map { it.point }
                val turns = places.mapIndexed { i, place -> RouteManeuver("r-$i", ManeuverType.ARRIVE, ManeuverModifier.NONE, place.label, place.point, RouteLine(points.take(i + 2)).lengthMeters.toInt()) }
                return Result.success(NavigationRoute("r${requests.size}", destinationLabel, profile, RouteLine(points).lengthMeters.toInt(), points, turns, stops = stops))
            }
        }
        val rerouter = RideRerouter(
            routing = router, progress = engine.progress, route = start, elapsedMs = { clock }, hasArrived = { progress.state == SessionState.ARRIVED }, onNote = { notes += it },
            replaceRoute = { found ->
                routes += found.copy(groupRouteId = shared.route.routeId)
                engine.startNavigation(found)
                true
            },
            routingContext = EmptyCoroutineContext,
            group = GroupWay(router, { if (isInGroup) GroupPlan(shared, isRiding, stops) else null }, start, saved) { saved = it },
        )

        init {
            engine.startNavigation(start)
            scope.backgroundScope.launch { rerouter.follow() }
            scope.runCurrent()
        }

        override suspend fun lastKnownLocation(): LocationFix? = null
        override fun locationUpdates(intervalMs: Long): Flow<LocationFix> = gps

        // One fix a second, at 54 km/h.
        suspend fun ride(vararg points: Pair<Int, Int>) = ride(road(*points))

        suspend fun ride(points: List<GeoPoint>) {
            for ((from, to) in points.fixes().zipWithNext()) {
                clock += 1_000
                gps.emit(LocationFix(to, 5.0, 15.0, ReplayNavigationEngine.bearingDegrees(from, to), clock))
                scope.runCurrent()
            }
        }

        // The app is stopped and started with what it has stored.
        fun restarted() = Rider(scope, shared, PersistedActiveRoute.from("s", 1, route).toNavigationRoute(), saved).also {
            it.stops = stops
            it.isRiding = isRiding
        }

        fun isOnSharedRoute() = route.isOn(shared)

        // Where the shared route begins that the directions are on now.
        fun cutAt() = (shared.line.lengthMeters - route.totalDistanceMeters).also { assertTrue("on the shared route", isOnSharedRoute()) }
    }

    private fun rideTest(points: List<GeoPoint>, vararg stops: Pair<Int, String>, block: suspend Rider.() -> Unit) = runTest { Rider(this, sharedRoute(points, *stops)).block() }

    private fun assertMeters(expected: Int, actual: Double) = assertEquals(expected.toDouble(), actual, 60.0)

    // On the line

    @Test
    fun onTheLineNothingEverChangesTheDirections() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000)
        stops = listOf(RegroupStop(RouteStop(at(0, 3_000), "Lookout"), 3_000.0)) + stops
        ride(0 to 2_000, 0 to 6_000)
        stops = emptyList()
        ride(0 to 6_000, 0 to 9_990)
        assertEquals(1, routes.size)
        assertEquals(0, requests.size)
        assertEquals(SessionState.ARRIVED, progress.state)
    }

    // Leaving it

    @Test
    fun aRiderWhoLeavesIsLedToTheRegroupStopAndThenOnAlongTheLine() = rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 2_000, 300 to 2_000)
        val request = requests.first()
        assertEquals("Cafe" to emptyList<String>(), request.to to request.stops)
        assertEquals("the vehicle of the group, the default style, no roads to avoid", listOf(RiderProfile.BICYCLE, RideStyle.BALANCED, RouteAvoid()), listOf(request.profile, request.style, request.avoid))
        assertEquals(listOf("Cafe", "Lake"), route.stops.map { it.label })
        assertEquals("End", route.destinationLabel)
        assertEquals("on the shared line from the cafe on", shared.route.geometry.last(), route.geometry.last())
        assertTrue(RouteLine(route.geometry).offsetOf(at(0, 6_500)).offMeters < 1)
        assertEquals("still the ride of the group", shared.route.routeId, route.groupRouteId)
        assertNull(notes.last())
    }

    @Test
    fun theStopThatTheLeaderSetComesFirst() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000)
        stops = listOf(RegroupStop(RouteStop(at(0, 4_000), "Lookout"), 4_000.0)) + stops
        ride(0 to 2_000, 300 to 2_000)
        assertEquals(setOf("Lookout"), requests.map { it.to }.toSet())
        assertEquals(listOf("Lookout", "Cafe"), route.stops.map { it.label })
        // It changes while the rider follows the way there, which no rerouting would do.
        val way = route.geometry
        ride(way.between(0, 300))
        assertEquals(SessionState.NAVIGATING, progress.state)
        stops = stops.drop(1)
        ride(way.between(300, 400))
        assertEquals(setOf("Lookout", "Cafe"), requests.map { it.to }.toSet())
        assertEquals(listOf("Cafe"), route.stops.map { it.label })
    }

    @Test
    fun beforeTheStartTheWayLeadsToTheMeetingPoint() = rideTest(straight, 5_000 to "Cafe") {
        isRiding = false
        stops = emptyList()
        ride(1_000 to 0, 900 to 0)
        assertEquals("Town Gate", requests.single().to)
        assertEquals(listOf("Town Gate", "Cafe"), route.stops.map { it.label })
        ride(900 to 0, 0 to 0, 0 to 400)
        assertMeters(150, cutAt())
        ride(0 to 400, 300 to 400)
        assertEquals("the group still waits there", "Town Gate", requests.last().to)
        // Now it rides, so the rider goes to where it waits next.
        isRiding = true
        stops = shared.regroupStops
        ride(300 to 400, 400 to 400, 400 to 600)
        assertEquals("Cafe", requests.last().to)
    }

    @Test
    fun aStopThatIsBehindTheRiderIsNotTheWay() = rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 5_300, 300 to 5_300)
        assertEquals("the group is still at the cafe, but this rider has passed it", "Lake", requests.first().to)
        ride(300 to 5_300, 0 to 5_300, 0 to 8_300, 300 to 8_300)
        assertEquals("End" to emptyList<String>(), requests.last().let { it.to to it.stops })
        assertEquals("r${requests.size}", route.routeId)
    }

    // Coming back

    @Test
    fun backOnTheLineForTenSecondsBringsTheSharedRouteBack() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000, 500 to 2_000, 500 to 3_000, 0 to 3_000, 0 to 3_100)
        assertTrue("not yet", !isOnSharedRoute())
        ride(0 to 3_100, 0 to 3_300)
        assertMeters(3_160, cutAt())
        assertEquals(listOf("Cafe"), route.stops.map { it.label })
        val count = routes.size
        ride(0 to 3_300, 0 to 9_990)
        assertEquals("and then nothing changes any more", count, routes.size)
        assertEquals(SessionState.ARRIVED, progress.state)
    }

    @Test
    fun comingBackThroughTheRegroupStop() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000, 500 to 2_000, 500 to 5_000, 0 to 5_000)
        assertEquals("the cafe is reached", emptyList<RouteStop>(), progress.remainingStops)
        ride(0 to 5_000, 0 to 5_400)
        assertMeters(5_160, cutAt())
        assertEquals(setOf("Cafe"), requests.map { it.to }.toSet())
    }

    @Test
    fun crossingTheLineIsNotComingBack() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000, 500 to 2_000, 500 to 3_000, -500 to 3_000)
        assertTrue(!isOnSharedRoute())
    }

    @Test
    fun aRoundTripIsNotCutShort() = rideTest(block, 8_000 to "Cafe") {
        ride(0 to 0, 0 to 1_000, 200 to 1_000, 200 to 1_500, 0 to 1_500, 0 to 1_800)
        assertMeters(1_660, cutAt())
        // Back home for something forgotten: the destination is there, but the ride has only begun.
        ride(0 to 1_800, 0 to 0)
        assertNotEquals(SessionState.ARRIVED, progress.state)
    }

    @Test
    fun whoeverComesHomeOnTheLastRoadHasNotArrived() = rideTest(block) {
        ride(0 to 0, 0 to 400, 400 to 400, 400 to 0, 0 to 0)
        assertNotEquals(SessionState.ARRIVED, progress.state)
    }

    @Test
    fun aRoundTripWithoutStopsDoesNotLeadHomeBeforeItsMiddle() = rideTest(block) {
        ride(0 to 0, 0 to 1_000, 300 to 1_000)
        assertEquals("", requests.first().to)
        assertEquals("the middle is no stop", emptyList<RouteStop>(), route.stops)
        assertTrue(route.maneuvers.none { it.maneuverType == ManeuverType.ARRIVE && it !== route.maneuvers.last() })
        ride(300 to 1_000, 300 to 3_700, 3_700 to 3_700, 4_000 to 3_700, 4_000 to 3_000)
        assertTrue(isOnSharedRoute())
        ride(4_000 to 3_000, 4_000 to 1_000, 3_700 to 1_000)
        assertEquals("End", requests.last().to)
    }

    @Test
    fun comingBackOnTheWrongLegDoesNotSkipTheStopAtTheEnd() = rideTest(outAndBack, 5_000 to "Cafe") {
        // Off at 3 km, a long way around, and back on the same road towards home.
        ride(0 to 0, 0 to 3_000, 500 to 3_000, 500 to 1_500, 0 to 1_500, 0 to 1_000)
        assertTrue("that is the way back, and the cafe is still ahead", !isOnSharedRoute())
        assertTrue(requests.all { it.to == "Cafe" })
        assertEquals("the road home does not count before", listOf("Cafe"), progress.remainingStops.map { it.label })
        // Turned around, it is the way out again, further back than before.
        ride(0 to 1_000, 0 to 1_500)
        assertMeters(1_160, cutAt())
        assertEquals(listOf("Cafe"), route.stops.map { it.label })
    }

    @Test
    fun turningShortlyBeforeTheEndOfALegIsTheWayHome() {
        for (short in listOf(0, 20, 40)) rideTest(outAndBack, 5_000 to "Cafe") {
            ride(0 to 0, 0 to 5_000 - short, 0 to 2_000, 300 to 2_000)
            assertEquals("$short m before it", "End", requests.last().to)
            ride(300 to 2_000, 300 to 1_500, 0 to 1_500, 0 to 1_000)
            assertMeters(8_660, cutAt())
        }
    }

    @Test
    fun aLateRiderStartsAlongTheWay() = rideTest(outAndBack, 5_000 to "Cafe") {
        ride(800 to 2_000, 700 to 2_000)
        assertEquals("Cafe", requests.single().to)
        ride(700 to 2_000, 0 to 2_000, 0 to 2_400)
        assertMeters(2_160, cutAt())
    }

    @Test
    fun nobodyIsTakenPastThePlaceWhereEveryoneWaits() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 4_000, 500 to 4_000, 500 to 6_000, 0 to 6_000, 0 to 6_600)
        assertTrue("on the line, but the group waits further back", !isOnSharedRoute())
        assertEquals(setOf("Cafe"), requests.map { it.to }.toSet())
        assertEquals("until the rider says otherwise", "Cafe", progress.remainingStops.first().label)
        with(restarted()) {
            ride(0 to 6_600, 0 to 6_700)
            assertEquals("Cafe", progress.remainingStops.first().label)
        }
        assertNull(rerouter.skipStop())
        ride(0 to 6_600, 0 to 6_900)
        assertTrue(cutAt() > 6_500)
    }

    // A restart

    @Test
    fun aRestartWhileAwayGoesOnWithTheWayBack() = rideTest(outAndBack, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 3_000, 500 to 3_000)
        with(restarted()) {
            ride(500 to 3_000, 500 to 3_500, 0 to 3_500, 0 to 3_800)
            assertMeters(3_660, cutAt())
            assertTrue(requests.all { it.to == "Cafe" })
        }
    }

    @Test
    fun aRestartOnTheWayHomeKnowsTheLeg() = rideTest(outAndBack, 5_000 to "Cafe") {
        ride(outAndBack.between(0, 7_000))
        with(restarted()) {
            ride(0 to 3_000, 0 to 2_500, 300 to 2_500)
            assertEquals("End", requests.last().to)
        }
    }

    // The same road in the same direction, so only the stored distance tells the laps apart.
    @Test
    fun aRestartInTheSecondLapKnowsTheLap() = rideTest(block + block.drop(1), 3_000 to "Cafe", 26_000 to "Lake") {
        ride(block + at(0, 1_500))
        with(restarted()) {
            ride(0 to 1_500, 0 to 1_700, 300 to 1_700)
            assertEquals(setOf("Lake"), requests.map { it.to }.toSet())
        }
    }

    // Skipping, adding, and no route

    @Test
    fun aSkippedStopOnTheLineOnlyLosesItsArrival() = rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 2_000)
        hasSignal = false
        assertNull(rerouter.skipStop())
        assertMeters(2_000, cutAt())
        assertEquals("no new route was needed", 0, requests.size)
        assertEquals(listOf("Lake"), route.stops.map { it.label })
        hasSignal = true
        ride(0 to 2_000, 300 to 2_000)
        assertEquals("nor does the way back lead there", "Lake", requests.first().to)
        assertEquals(listOf("Lake"), route.stops.map { it.label })
        with(restarted()) {
            ride(300 to 2_000, 300 to 3_000, 0 to 3_000, 0 to 3_300)
            assertEquals(listOf("Lake"), route.stops.map { it.label }.also { assertTrue(isOnSharedRoute()) })
        }
    }

    @Test
    fun aSkippedStopOnTheWayBackLeadsToTheNextOne() = rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 2_000, 300 to 2_000)
        assertNull(rerouter.skipStop())
        assertEquals("Lake", requests.last().to)
        ride(300 to 2_000, 300 to 2_300)
        assertEquals(setOf("Lake"), requests.drop(requests.indexOfFirst { it.to == "Lake" }).map { it.to }.toSet())
    }

    @Test
    fun anAddedStopIsVisitedBeforeTheSharedRouteComesBack() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000)
        rerouter.addStop(RouteStop(at(500, 3_000), "Pump"))
        assertEquals("Cafe" to listOf("Pump"), requests.single().let { it.to to it.stops })
        assertEquals(listOf("Pump", "Cafe"), route.stops.map { it.label })
        ride(0 to 2_000, 0 to 2_500)
        assertTrue("still on the line, but on the way to the pump", !isOnSharedRoute())
        with(restarted()) {
            ride(0 to 2_500, 0 to 2_900)
            assertTrue("a restart does not forget it", !isOnSharedRoute())
            ride(0 to 2_900, 500 to 3_000, 0 to 3_000, 0 to 3_400)
            assertMeters(3_160, cutAt())
        }
    }

    @Test
    fun anAddedStopBehindTheRegroupStopComesAfterIt() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000)
        rerouter.addStop(RouteStop(at(500, 7_000), "Pump"))
        assertEquals("End" to listOf("Cafe", "Pump"), requests.single().let { it.to to it.stops })
        ride(0 to 2_000, 0 to 2_800)
        assertEquals("and nothing is asked again", 1, requests.size)
        assertNull(rerouter.skipStop())
        assertEquals(listOf("Pump"), route.stops.map { it.label })
        ride(0 to 2_800, 0 to 2_900)
        assertNull(rerouter.skipStop())
        assertTrue("without it the shared route is back", isOnSharedRoute())
    }

    @Test
    fun withoutARouteTheDirectionsStayAndTheLineStillCounts() = rideTest(straight, 5_000 to "Cafe") {
        hasSignal = false
        ride(0 to 0, 0 to 2_000, 600 to 2_000)
        assertEquals("no new route yet: no map here", notes.last())
        assertTrue(requests.size > 1)
        assertEquals(1, routes.size)
        assertEquals(SessionState.OFF_ROUTE, progress.state)
        // Back further down the line than the directions look by themselves.
        ride(600 to 2_000, 600 to 1_000, 0 to 1_000, 0 to 1_300)
        assertMeters(1_160, cutAt())
        assertEquals(SessionState.NAVIGATING, progress.state)
        assertNull(notes.last())
    }

    @Test
    fun arrivingOnTheWayBackIsArriving() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 9_500, 200 to 9_500, 200 to 10_000, 0 to 10_000)
        assertEquals(SessionState.ARRIVED, progress.state)
        assertEquals("End", route.destinationLabel)
        assertEquals(shared.route.routeId, route.groupRouteId)
    }

    @Test
    fun outsideTheGroupAReroutedRideIsAnOrdinaryOne() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000)
        isInGroup = false
        ride(0 to 2_000, 300 to 2_000, 300 to 3_000, 0 to 3_000, 0 to 3_400)
        assertEquals("End" to listOf("Cafe"), requests.first().let { it.to to it.stops })
        assertTrue("and stays on its own route", routes.drop(1).none { it.isOn(shared) })
    }
}
