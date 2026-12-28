package net.techbuz.ridehud.navigation

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.data.group.RegroupStop
import net.techbuz.ridehud.data.group.SharedRoute
import net.techbuz.ridehud.data.group.StraightRouter
import net.techbuz.ridehud.data.navigation.PersistedActiveRoute
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.data.navigation.SavedGroupWay
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.LocationProvider
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.offline.valhalla.RideStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.roundToInt
import kotlin.math.tan

// Made-up GPS through the real engine, tracker and rerouter.
@OptIn(ExperimentalCoroutinesApi::class)
class GroupWayTest {
    private class Request(val from: GeoPoint, val to: String, val stops: List<String>, val profile: RiderProfile, val style: RideStyle, val avoid: RouteAvoid)

    // 10 km north, with the cafe in the middle.
    private val straight = road(0 to 0, 0 to 10_000)
    private val outAndBack = road(0 to 0, 0 to 5_000, 0 to 0)
    private val block = road(0 to 0, 0 to 4_000, 4_000 to 4_000, 4_000 to 0, 0 to 0)

    // 16 km, of which the first 2 km are also the last ones.
    private val lollipop = road(0 to 0, 0 to 2_000, 3_000 to 2_000, 3_000 to 5_000, 0 to 5_000, 0 to 0)

    private inner class Rider(private val scope: TestScope, val shared: SharedRoute, start: NavigationRoute = shared.route, var saved: SavedGroupWay = SavedGroupWay(shared.route.routeId)) : LocationProvider {
        var stops = shared.regroupStops
        var isRiding = true
        var isInGroup = true
        var hasSignal = true

        // How much longer the phone plans a way than the straight line that the rider takes.
        var detour = 0

        // How far the phone sends the rider to another road first, because it prefers that one.
        var eastward = 0

        // How long a request takes, whether or not it finds a way.
        var routingSeconds = 0
        private var running = 0
        var mostAtOnce = 0
        val requests = mutableListOf<Request>()
        val routes = mutableListOf(start)
        val notes = mutableListOf<String?>()
        var steps = 0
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
                running += 1
                mostAtOnce = maxOf(mostAtOnce, running)
                try {
                    delay(routingSeconds * 1_000L)
                } finally {
                    running -= 1
                }
                if (!hasSignal) return Result.failure(IOException("no map here"))
                val places = stops + RouteStop(destination, destinationLabel)
                val points = listOf(origin) + (if (detour > 0) listOf(GeoPoint(origin.latitude - detour / 2 / 111_194.93, origin.longitude)) else emptyList()) +
                    (if (eastward > 0) listOf(RouteLine(listOf(origin, GeoPoint(origin.latitude, origin.longitude + 0.1))).pointAt(eastward.toDouble())) else emptyList()) + places.map { it.point }
                val turns = places.mapIndexed { i, place -> RouteManeuver("r-$i", ManeuverType.ARRIVE, ManeuverModifier.NONE, place.label, place.point, RouteLine(points.take(points.size - places.size + i + 1)).lengthMeters.toInt()) }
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
            group = GroupWay(router, { if (isInGroup) GroupPlan(shared, isRiding, stops) else null }, start, saved, EmptyCoroutineContext) { saved = it }.also { engine.hasRiddenHalf = it::hasRiddenHalf },
        )

        init {
            engine.startNavigation(start)
            scope.backgroundScope.launch { rerouter.follow() }
            scope.runCurrent()
        }

        override suspend fun lastKnownLocation(): LocationFix? = null
        override fun locationUpdates(intervalMs: Long): Flow<LocationFix> = gps

        // One fix a second, at 54 km/h unless [speed] says otherwise.
        suspend fun ride(vararg points: Pair<Int, Int>, speed: Double = 15.0) = ride(road(*points), speed)

        suspend fun ride(points: List<GeoPoint>, speed: Double = 15.0) {
            for ((from, to) in points.fixes(speed).zipWithNext()) fix(to, speed, ReplayNavigationEngine.bearingDegrees(from, to))
        }

        suspend fun fix(at: GeoPoint, speed: Double = 0.0, course: Double? = null, accuracy: Double = 5.0) {
            wait(1)
            gps.emit(LocationFix(at, accuracy, speed, course, clock))
            scope.runCurrent()
        }

        // At a red light, with a little GPS noise.
        suspend fun stand(east: Int, north: Int, seconds: Int) = repeat(seconds) { fix(at(east + it % 3, north - it % 2)) }

        // A tunnel, where the phone gets nothing at all.
        fun wait(seconds: Int) {
            clock += seconds * 1_000
            scope.advanceTimeBy(seconds * 1_000L)
        }

        // A tap of the rider, while they ride on.
        fun ask(what: suspend RideRerouter.() -> String?): Deferred<String?> = scope.async { rerouter.what() }.also { scope.runCurrent() }

        // The app is stopped and started with what it has stored.
        fun restarted() = Rider(scope, shared, PersistedActiveRoute.from("s", 1, route).toNavigationRoute().resumedAt(saved), saved).also {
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

    // Away from the line and over it once more, on a road at [degrees] to it. [stops] at the crossing for some seconds.
    private suspend fun Rider.cross(degrees: Int, speed: Double, stops: Int = 0) {
        ride(0 to 0, 0 to 2_000, 1_000 to 2_000)
        assertTrue(!isOnSharedRoute())
        val north = (400 / tan(Math.toRadians(degrees.toDouble()))).roundToInt()
        ride(1_000 to 2_000, 400 to 3_000 - north)
        ride(400 to 3_000 - north, 0 to 3_000, speed = speed)
        stand(0, 3_000, stops)
        ride(0 to 3_000, -400 to 3_000 + north, speed = speed)
    }

    @Test
    fun crossingTheLineIsNotComingBack() {
        for (degrees in listOf(90, 84, 60, 45)) for (speed in listOf(4.0, 15.0)) for (seconds in listOf(0, 15, 120)) {
            rideTest(straight, 5_000 to "Cafe") {
                cross(degrees, speed, seconds)
                assertTrue("$degrees degrees, $speed m/s, $seconds s", routes.drop(1).none { it.isOn(shared) })
            }
        }
    }

    // At 108 km/h the 100 m are over in 4 seconds.
    @Test
    fun aFastRiderAlsoNeedsTheTenSeconds() = rideTest(straight, 8_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000, 500 to 2_000, 500 to 3_000, 0 to 3_000)
        ride(0 to 3_000, 0 to 3_210, speed = 30.0)
        assertTrue(!isOnSharedRoute())
        ride(0 to 3_210, 0 to 3_600, speed = 30.0)
        assertTrue(isOnSharedRoute())
    }

    // A slow rider needs longer for the 100 m than the phone for its next way, which leads to another road each time.
    @Test
    fun aSlowRiderComesBackWhateverThePhoneFinds() {
        for (speed in listOf(3.0, 5.0, 7.0, 9.0, 15.0)) for (away in listOf(0, 500)) for (seconds in listOf(0, 3, 11)) rideTest(straight, 5_000 to "Cafe") {
            eastward = away
            routingSeconds = seconds
            ride(0 to 0, 0 to 2_000, 500 to 2_000, 500 to 3_000, 0 to 3_000)
            assertTrue(!isOnSharedRoute())
            ride(0 to 3_000, 0 to 3_080, speed = speed)
            assertTrue("$speed m/s, not yet", !isOnSharedRoute())
            ride(0 to 3_080, 0 to 3_220, speed = speed)
            assertTrue("$speed m/s, $away m east, $seconds s", isOnSharedRoute())
            val count = routes.size
            ride(0 to 3_220, 0 to 4_500, speed = speed)
            assertEquals("and it stays", count, routes.size)
        }
    }

    @Test
    fun crossingTheLineWhileThePhoneFindsOtherWaysIsNotComingBack() {
        for (degrees in listOf(84, 45)) for (speed in listOf(4.0, 15.0)) for (stops in listOf(0, 15, 120)) for (seconds in listOf(0, 11)) rideTest(straight, 5_000 to "Cafe") {
            eastward = 500
            routingSeconds = seconds
            cross(degrees, speed, stops)
            assertTrue("$degrees degrees, $speed m/s, $stops s, request $seconds s", routes.drop(1).none { it.isOn(shared) })
        }
    }

    @Test
    fun aRoadBesideTheLineIsNotTheLine() = rideTest(straight, 5_000 to "Cafe") {
        // Beside it for 2 km, and near it only for a moment.
        ride(0 to 0, 0 to 2_000, 300 to 2_000, 38 to 2_300, 38 to 3_000, 20 to 3_030, 20 to 3_080, 38 to 3_110, 38 to 4_000, speed = 5.0)
        assertTrue(routes.drop(1).none { it.isOn(shared) })
    }

    // From one leg to the other it is 130 m along the line, but only 20 m across.
    @Test
    fun crossingBothLegsOfAHairpinIsNotComingBack() = rideTest(road(0 to 0, 0 to 5_000, 20 to 5_000, 20 to 0), 8_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000, -500 to 2_000, -500 to 4_900, -200 to 4_900)
        // No new route begins the count again on the way.
        hasSignal = false
        ride(-200 to 4_900, 5 to 4_945, 240 to 4_900, speed = 4.0)
        assertTrue(routes.drop(1).none { it.isOn(shared) })
    }

    // Too short for the 100 m. The way back already leads through the stop and on along the line.
    @Test
    fun aReturnJustBeforeTheStopGoesThroughTheStop() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000, 500 to 2_000, 500 to 4_940, 0 to 4_940, 0 to 5_000)
        assertTrue(!isOnSharedRoute())
        assertEquals("the cafe is reached", emptyList<RouteStop>(), progress.remainingStops)
        ride(0 to 5_000, 0 to 5_100)
        assertTrue(isOnSharedRoute())
    }

    // The same just before the destination: the directions that are there arrive.
    @Test
    fun aReturnJustBeforeTheEndArrives() {
        for (signal in listOf(true, false)) rideTest(straight, 5_000 to "Cafe") {
            ride(0 to 0, 0 to 9_000)
            hasSignal = signal
            ride(0 to 9_000, 300 to 9_000, 300 to 9_940, 0 to 9_940, 0 to 10_000)
            assertEquals("signal $signal", SessionState.ARRIVED, progress.state)
        }
    }

    // An old look at the line must not make a single fix count as being back.
    @Test
    fun aGapStartsTheTenSecondsAgain() {
        val gaps: Map<String, suspend Rider.() -> Unit> = mapOf(
            "a tunnel" to { wait(20) },
            "a few bad fixes" to { repeat(3) { fix(at(0, 3_140 + it), accuracy = 80.0) } },
        )
        for ((name, gap) in gaps) rideTest(straight, 5_000 to "Cafe") {
            ride(0 to 0, 0 to 2_000, 500 to 2_000, 500 to 3_000, 0 to 3_000, 0 to 3_120)
            assertTrue(!isOnSharedRoute())
            gap()
            ride(0 to 3_290, 0 to 3_350)
            assertTrue("$name: one look at the line is not enough", !isOnSharedRoute())
            ride(0 to 3_350, 0 to 3_600)
            assertTrue(name, isOnSharedRoute())
        }
    }

    // Who rides along the line all the time is still there when the added stop is behind them.
    @Test
    fun aStopBesideTheLineDoesNotStartTheTenSecondsAgain() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000)
        rerouter.addStop(RouteStop(at(0, 2_100), "Pump"))
        ride(0 to 2_000, 0 to 2_060)
        assertTrue("the pump comes first", !isOnSharedRoute())
        ride(0 to 2_060, 0 to 2_130)
        assertTrue(isOnSharedRoute())
        assertEquals(listOf("Cafe"), route.stops.map { it.label })
    }

    // The engine runs on another thread, so a last fix on the old route can come after the change.
    @Test
    fun progressOnTheOldRouteDoesNotCount() {
        val shared = sharedRoute(straight, 5_000 to "Cafe")
        val away = shared.route.copy(routeId = "r1")
        val way = GroupWay(StraightRouter, { GroupPlan(shared, isRiding = true, stops = shared.regroupStops) }, away, SavedGroupWay(shared.route.routeId, 1_000.0)) {}
        fun ride(routeId: String, from: Int) = (1..20).mapNotNull {
            val now = NavigationProgress(state = SessionState.NAVIGATING, riderLocation = at(0, from + 15 * it), routeId = routeId, remainingStops = shared.route.stops)
            way.backOnLine(now, away, (from + it) * 1_000L)
        }
        assertEquals(0, ride("r0", 1_000).size)
        assertTrue(ride("r1", 1_300).isNotEmpty())
    }

    // The engine works on another thread, so its last word on the old route can come after the change.
    @Test
    fun aProgressWithoutAPlaceOnTheRouteDoesNotEndTheCount() {
        val shared = sharedRoute(straight, 5_000 to "Cafe")
        val away = shared.route.copy(routeId = "r2")
        fun backAt(odd: NavigationProgress): Int? {
            val way = GroupWay(StraightRouter, { GroupPlan(shared, isRiding = true, stops = shared.regroupStops) }, away, SavedGroupWay(shared.route.routeId, 1_000.0)) {}
            return (1..30).firstOrNull {
                val now = NavigationProgress(state = SessionState.NAVIGATING, riderLocation = at(0, 1_000 + 15 * it), routeId = "r2", remainingStops = shared.route.stops)
                way.backOnLine(if (it == 8) now.copy(state = odd.state, riderLocation = now.riderLocation.takeIf { odd.riderLocation != null }, routeId = odd.routeId) else now, away, it * 1_000L) != null
            }
        }
        val here = at(0, 0)
        val normal = checkNotNull(backAt(NavigationProgress(state = SessionState.NAVIGATING, riderLocation = here, routeId = "r2")))
        assertEquals("the old route", normal, backAt(NavigationProgress(state = SessionState.OFF_ROUTE, riderLocation = here, routeId = "r1")))
        assertEquals("no position yet", normal, backAt(NavigationProgress(state = SessionState.IDLE)))
        assertTrue("a bad fix ends it, also on the old route", checkNotNull(backAt(NavigationProgress(state = SessionState.GPS_UNAVAILABLE, riderLocation = here, routeId = "r1"))) > normal)
    }

    @Test
    fun skippingAStopTakesNoOldPlace() = rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 2_000, 500 to 2_000, 500 to 3_000, 0 to 3_000, 0 to 3_075)
        assertTrue(!isOnSharedRoute())
        repeat(3) { fix(at(200, 4_000), accuracy = 80.0) }
        val before = requests.size
        assertNull(rerouter.skipStop())
        assertEquals("from where the rider is now, and not along the line", before + 1, requests.size)
        assertTrue(!isOnSharedRoute())
    }

    // Right after a change the progress still counts the metres of the old route.
    @Test
    fun aStopSkippedRightAfterAChangeIsCutFromTheNewRoute() = rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 2_000, 500 to 2_000)
        // The way back stays the first one, and the rider comes to the line elsewhere.
        hasSignal = false
        ride(500 to 2_000, 500 to 3_000, 0 to 3_000)
        while (!isOnSharedRoute()) {
            val north = 3_000 + 15 * (++steps)
            fix(at(0, north), 15.0, 0.0)
        }
        assertTrue("the progress is still the one of the old way", progress.isOffRoute)
        val cut = cutAt()
        assertNull(rerouter.skipStop())
        assertEquals(cut.toDouble(), cutAt().toDouble(), 2.0)
        assertEquals(listOf("Lake"), route.stops.map { it.label })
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
        ride(3_700 to 1_000, 3_700 to 0, 0 to 0)
        assertEquals(SessionState.ARRIVED, progress.state)
    }

    @Test
    fun anAddedStopDoesNotDropTheMiddleOfARoundTrip() = rideTest(block) {
        ride(0 to 0, 0 to 1_000)
        // Beside the way home, so the loop comes first.
        rerouter.addStop(RouteStop(at(2_000, -200), "Pump"))
        assertEquals("End" to listOf("", "Pump"), requests.single().let { it.to to it.stops })
        assertEquals("the middle is no stop", listOf("Pump"), route.stops.map { it.label })
        assertEquals(listOf("Pump", "End"), route.maneuvers.filter { it.maneuverType == ManeuverType.ARRIVE }.map { it.roadName })
        assertTrue("through the middle", RouteLine(route.geometry).offsetOf(at(4_000, 4_000)).offMeters < 1)
        // The pump is not enough for an arrival.
        ride(0 to 1_000, 200 to 1_000, 200 to -200, 2_000 to -200, 0 to 0)
        assertNotEquals(SessionState.ARRIVED, progress.state)
    }

    @Test
    fun anAddedStopBeforeTheMiddleOfARoundTripKeepsTheLoop() = rideTest(block, 1_500 to "Cafe") {
        ride(0 to 0, 0 to 1_000)
        rerouter.addStop(RouteStop(at(300, 3_000), "Pump"))
        assertEquals("" to listOf("Cafe", "Pump"), requests.single().let { it.to to it.stops })
        assertEquals(listOf("Cafe", "Pump"), route.stops.map { it.label })
        assertEquals("nothing after the cafe counts before it", listOf(0), route.holdsAtStops)
        assertEquals("on along the line", shared.route.geometry.takeLast(2), route.geometry.takeLast(2))
        assertEquals("nothing changes while nothing happens", 1, requests.size)
        ride(route.geometry.between(0, 600))
        assertEquals(1, requests.size)
    }

    // The way back can turn out shorter than it was planned, and then its metres never add up.
    @Test
    fun whoeverHasRiddenHalfOfARoundTripArrivesAfterAShortCut() {
        for (restarts in listOf(false, true)) rideTest(block, 15_900 to "Cafe") {
            ride(block.between(0, 14_000))
            detour = 6_000
            ride(2_000 to 0, 2_000 to -300)
            assertEquals("Cafe", requests.last().to)
            with(if (restarts) restarted() else this) {
                detour = 6_000
                ride(2_000 to -300, 100 to -300, 100 to 0, 0 to 0)
                assertTrue("too short a piece of the line to be back on it", !isOnSharedRoute())
                assertEquals("restarts $restarts", SessionState.ARRIVED, progress.state)
            }
        }
    }

    @Test
    fun crossingTheWayHomeIsNotHalfOfTheRide() = rideTest(outAndBack) {
        ride(0 to 0, 0 to 4_000, 500 to 4_000, 500 to 1_300, -300 to 700, -300 to 0, 0 to 0)
        assertFalse(saved.hasRiddenHalf)
        assertNotEquals(SessionState.ARRIVED, progress.state)
    }

    // Off the line on both sides of the middle, as the way to an added stop can be.
    @Test
    fun whoeverHasBeenInTheMiddleIsNotLedThereAgain() = rideTest(block) {
        ride(0 to 0, 0 to 3_000, 300 to 3_000, 3_700 to 3_700, 4_000 to 4_000, 4_300 to 3_700, 4_600 to 3_700)
        assertEquals("End", requests.last().to)
        assertTrue(saved.hasRiddenHalf)
    }

    @Test
    fun aPlaceVisitedTwiceIsTwoStops() = rideTest(road(0 to 0, 0 to 3_000, 0 to 5_000, 0 to 3_000, 0 to 0), 3_000 to "Cafe", 7_000 to "Cafe") {
        assertEquals("the same place", shared.regroupStops[0].place, shared.regroupStops[1].place)
        ride(0 to 0, 0 to 1_000, 300 to 1_000)
        assertEquals(listOf("Cafe", "Cafe"), route.stops.map { it.label })
        assertEquals("the first visit, with the end of the road behind it", 9_000.0, route.totalDistanceMeters.toDouble(), 400.0)
        ride(300 to 1_000, 300 to 3_000, 0 to 3_000)
        assertEquals("one visit is over", 1, progress.remainingStops.size)
        ride(0 to 3_000, 300 to 3_000, 300 to 3_300)
        assertEquals("and the next one is on the way home", listOf("Cafe"), route.stops.map { it.label })
        ride(300 to 3_300, 0 to 3_300, 0 to 5_000, 0 to 4_000)
        assertTrue(isOnSharedRoute())
        assertNull(rerouter.skipStop())
        assertEquals("the second visit is skipped", emptyList<RouteStop>(), route.stops)
        assertEquals(setOf(300_000, 700_000), saved.passed)
    }

    // On the line nothing is noted at a stop, so only the rest of the route tells which visit is skipped.
    @Test
    fun theSecondVisitIsSkippedAfterRidingThroughTheFirst() = rideTest(road(0 to 0, 0 to 3_000, 0 to 5_000, 0 to 3_000, 0 to 0), 3_000 to "Cafe", 7_000 to "Cafe") {
        ride(0 to 0, 0 to 5_000, 0 to 4_000)
        assertNull(rerouter.skipStop())
        assertEquals(emptyList<RouteStop>(), route.stops)
        assertEquals(setOf(700_000), saved.passed)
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
        assertEquals("that is the shared route itself", shared.route.routeId, route.routeId)
        with(restarted()) {
            ride(0 to 3_000, 0 to 2_500, 300 to 2_500)
            assertEquals("End", requests.last().to)
        }
    }

    @Test
    fun aRestartOnTheWayHomeArrives() {
        for (line in listOf(outAndBack, lollipop)) for (left in listOf(3_000, 2_000, 1_000, 500, 100)) for (speed in listOf(4.0, 25.0)) {
            val length = RouteLine(line).lengthMeters.roundToInt()
            rideTest(line, 4_900 to "Cafe") {
                ride(line.between(0, length - left))
                with(restarted()) {
                    val home = line.between(length - left, length)
                    val name = "$left m before the end of $length at $speed m/s"
                    fix(home.first())
                    assertEquals("$name, from the first fix on", left.toDouble(), checkNotNull(progress.remainingDistanceMeters).toDouble(), 25.0)
                    assertEquals(name, emptyList<RouteStop>(), progress.remainingStops)
                    ride(home, speed)
                    fix(home.last())
                    assertEquals(name, SessionState.ARRIVED, progress.state)
                }
            }
        }
    }

    @Test
    fun aRestartOnAPartOfTheSharedRouteArrives() = rideTest(outAndBack, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 1_000, 300 to 1_000, 300 to 1_500, 0 to 1_500, 0 to 5_000, 0 to 1_000)
        assertTrue(cutAt() > 1_500)
        with(restarted()) {
            fix(at(0, 1_000))
            assertEquals(1_000.0, checkNotNull(progress.remainingDistanceMeters).toDouble(), 25.0)
            ride(0 to 1_000, 0 to 0)
            assertEquals(SessionState.ARRIVED, progress.state)
        }
    }

    // The stored distance counts from the start of the ride, and the saved part begins behind it.
    @Test
    fun aRestartOnAPartOfTheSharedRouteKnowsTheWayOut() = rideTest(outAndBack, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 1_000, 300 to 1_000, 300 to 1_500, 0 to 1_500, 0 to 4_000)
        with(restarted()) {
            fix(at(0, 4_000))
            assertEquals(6_000.0, checkNotNull(progress.remainingDistanceMeters).toDouble(), 25.0)
            assertEquals(listOf("Cafe"), progress.remainingStops.map { it.label })
        }
    }

    // A real road has a point every few metres, and the stored distance is some hundred metres old.
    @Test
    fun theFirstDistanceAfterARestartIsExact() = rideTest(road(*((0..5_000 step 20) + (4_980 downTo 0 step 20)).map { 0 to it }.toTypedArray()), 5_000 to "Cafe") {
        for ((from, to, left) in listOf(Triple(0 to 0, 0 to 2_400, 7_600), Triple(0 to 2_400, 0 to 5_000, 5_000), Triple(0 to 5_000, 0 to 2_600, 2_600))) {
            ride(from, to)
            with(restarted()) {
                fix(at(3, to.second))
                assertEquals(left.toDouble(), checkNotNull(progress.remainingDistanceMeters).toDouble(), 2.0)
            }
        }
    }

    // The stored place is up to 500 m old, in both directions.
    @Test
    fun aRestartNeverSkipsAStopThatIsStillAhead() {
        for (north in listOf(2_600, 2_900)) rideTest(outAndBack, 3_000 to "Cafe") {
            ride(0 to 0, 0 to 2_950, 0 to north)
            with(restarted()) {
                fix(at(0, north))
                assertEquals("$north", listOf("Cafe"), progress.remainingStops.map { it.label })
                assertEquals(10_000.0 - north, checkNotNull(progress.remainingDistanceMeters).toDouble(), 25.0)
            }
        }
    }

    // Home for something forgotten while the app was stopped. The destination is there, but the ride has only begun.
    @Test
    fun aRestartAtHomeBeforeTheMiddleIsNoArrival() = rideTest(outAndBack, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 4_000)
        with(restarted()) {
            repeat(5) { fix(at(0, 0)) }
            assertEquals(SessionState.NAVIGATING, progress.state)
            assertEquals(listOf("Cafe"), progress.remainingStops.map { it.label })
        }
    }

    // Without what was stored only the direction tells the way home from the way out.
    @Test
    fun aRestartWithoutTheStoredDistanceStillArrives() = rideTest(outAndBack, 5_000 to "Cafe") {
        ride(outAndBack.between(0, 9_000))
        saved = SavedGroupWay(shared.route.routeId)
        with(restarted()) {
            ride(0 to 1_000, 0 to 0)
            assertEquals(SessionState.ARRIVED, progress.state)
        }
    }

    @Test
    fun aRestartAfterTheMiddleIsNotLedBackToIt() = rideTest(block) {
        ride(block.between(0, 9_000))
        with(restarted()) {
            ride(4_000 to 3_000, 4_300 to 3_000)
            assertEquals("End", requests.first().to)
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

    // What the leader can still choose, as the pages ask it.
    @Test
    fun aWayBackKnowsWhereTheRiderLeftTheLine() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 4_000, 300 to 4_000)
        assertTrue(!isOnSharedRoute())
        assertMeters(4_000, checkNotNull(shared.placeOf(route, progress.remainingDistanceMeters)?.reachedMeters))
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
        ride(0 to 2_800, 0 to 3_000)
        assertNull(rerouter.skipStop())
        assertTrue("without it the shared route is back", isOnSharedRoute())
    }

    // The road home from the lake is also the road to the cafe, and the lake lies on it.
    @Test
    fun everyRegroupStopBeforeTheLineHoldsTheWay() = rideTest(outAndBack, 5_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 1_000, 300 to 1_000)
        rerouter.addStop(RouteStop(at(-300, 3_500), "Pump"))
        val all = listOf("Cafe", "Pump", "Lake")
        assertEquals(all, route.stops.map { it.label })
        hasSignal = false
        ride(300 to 1_000, 300 to 1_200, 0 to 1_200, 0 to 2_600)
        assertEquals("the lake comes after the cafe", all, progress.remainingStops.map { it.label })
        ride(0 to 2_600, 0 to 5_000)
        assertEquals(all.drop(1), progress.remainingStops.map { it.label })
    }

    // The road from the cafe to the lake is also the way on from there.
    private val spur = road(0 to 0, 0 to 5_000, 0 to 3_200, -5_000 to 3_200)

    private suspend fun Rider.leaveTheCafe() {
        ride(0 to 0, 0 to 1_000, 300 to 1_000)
        rerouter.addStop(RouteStop(at(1_000, 4_000), "Pump"))
        assertEquals(listOf("Cafe", "Pump", "Lake"), route.stops.map { it.label })
        hasSignal = false
        ride(300 to 1_000, 0 to 3_000, 200 to 3_200)
    }

    private suspend fun Rider.assertHeldAtTheLake() {
        assertEquals(SessionState.NAVIGATING, progress.state)
        assertEquals(listOf("Pump", "Lake"), progress.remainingStops.map { it.label })
        ride(200 to 3_200, 0 to 3_400, 0 to 4_500)
        assertEquals("not behind the lake yet", listOf("Pump", "Lake"), progress.remainingStops.map { it.label })
        assertEquals(SessionState.OFF_ROUTE, progress.state)
    }

    @Test
    fun behindTheFirstRegroupStopTheNextOneHolds() = rideTest(spur, 3_000 to "Cafe", 5_000 to "Lake") {
        leaveTheCafe()
        assertHeldAtTheLake()
    }

    @Test
    fun aRestartBetweenTwoRegroupStopsHoldsAtTheNextOne() = rideTest(spur, 3_000 to "Cafe", 5_000 to "Lake") {
        leaveTheCafe()
        with(restarted()) {
            hasSignal = false
            fix(at(200, 3_200))
            assertHeldAtTheLake()
        }
    }

    // Outside the group nobody counts the stops any more, and the file still has the number from before.
    @Test
    fun aRestartOnAnOrdinaryRouteKeepsTheStopsAhead() = rideTest(straight, 3_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 4_000)
        assertEquals(1, saved.stopsBehind)
        isInGroup = false
        ride(0 to 4_000, 300 to 4_000)
        assertEquals(listOf("Lake"), route.stops.map { it.label })
        with(restarted()) {
            fix(at(300, 4_000))
            assertEquals(listOf("Lake"), progress.remainingStops.map { it.label })
        }
    }

    // The way to the cafe and the way on from there are one road.
    @Test
    fun aRestartJustBehindTheStopKnowsThatItIsBehind() = rideTest(outAndBack, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 4_700, 110 to 4_700, 0 to 5_000, 0 to 4_930)
        assertTrue(!isOnSharedRoute())
        with(restarted()) {
            fix(at(0, 4_920))
            assertEquals(emptyList<RouteStop>(), progress.remainingStops)
            assertEquals(4_920.0, checkNotNull(progress.remainingDistanceMeters).toDouble(), 5.0)
        }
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

    // On a weak signal a request takes longer than the time until the next one.
    @Test
    fun aRequestThatHangsDoesNotKeepARiderOffTheLine() {
        for (seconds in listOf(4, 11, 60, 600)) for (isFound in listOf(false, true)) rideTest(straight, 5_000 to "Cafe") {
            ride(0 to 0, 0 to 2_000, 500 to 2_000)
            val way = routes.size
            hasSignal = isFound
            routingSeconds = seconds
            ride(500 to 2_000, 500 to 3_000, 0 to 3_000)
            ride(0 to 3_000, 0 to 3_600)
            assertTrue("$seconds s, found: $isFound", isOnSharedRoute())
            assertTrue("back at ${cutAt()}", cutAt() in 3_100.0..3_200.0)
            val count = routes.size
            assertTrue(isFound || count == way + 1)
            // The answer is late, and the rider has the shared route by now.
            ride(0 to 3_600, 0 to 4_800)
            assertEquals("$seconds s, found: $isFound", count, routes.size)
            assertEquals(1, mostAtOnce)
            assertNull(notes.last())
        }
    }

    @Test
    fun aRequestForANewStopDoesNotKeepARiderOffTheLineEither() {
        for (isFound in listOf(false, true)) rideTest(straight, 9_000 to "Cafe") {
            ride(0 to 0, 0 to 2_000, 150 to 2_000)
            val way = route.geometry
            ride(way.between(0, 3_000))
            hasSignal = isFound
            routingSeconds = if (isFound) 600 else 11
            stops = listOf(RegroupStop(RouteStop(at(0, 8_500), "Lookout"), 8_500.0)) + stops
            // It comes nearer to the line all the time, and is never off this way.
            ride(way.between(3_000, 6_300))
            assertEquals("Lookout", requests.last().to)
            assertEquals(SessionState.NAVIGATING, progress.state)
            assertTrue("found: $isFound", isOnSharedRoute())
            assertEquals(1, mostAtOnce)
        }
    }

    @Test
    fun crossingTheLineDuringARequestIsNotComingBack() {
        for (degrees in listOf(84, 45)) for (seconds in listOf(0, 15)) rideTest(straight, 5_000 to "Cafe") {
            ride(0 to 0, 0 to 2_000, 1_000 to 2_000)
            hasSignal = false
            routingSeconds = 11
            val north = (400 / tan(Math.toRadians(degrees.toDouble()))).roundToInt()
            // Over it and back again, further along.
            ride(1_000 to 2_000, 400 to 3_000 - north, 0 to 3_000)
            stand(0, 3_000, seconds)
            ride(0 to 3_000, -400 to 3_000 + north, -100 to 3_600, 0 to 3_600)
            stand(0, 3_600, seconds)
            ride(0 to 3_600, 400 to 3_600)
            assertTrue("$degrees degrees, $seconds s", routes.drop(1).none { it.isOn(shared) })
        }
    }

    @Test
    fun aSkipIsAnsweredAlsoWhenTheRiderComesBackMeanwhile() {
        for (isFound in listOf(false, true)) rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
            ride(0 to 0, 0 to 2_000, 500 to 2_000)
            routingSeconds = 90
            hasSignal = isFound
            val answer = ask { skipStop() }
            ride(500 to 2_000, 500 to 2_300, 0 to 2_300, 0 to 2_600)
            assertTrue("found: $isFound", isOnSharedRoute() && !answer.isCompleted)
            assertEquals(listOf("Cafe", "Lake"), route.stops.map { it.label })
            ride(0 to 2_600, 0 to 3_200)
            assertNull(answer.await())
            assertTrue("on the line it needs no new route", isOnSharedRoute())
            assertTrue(cutAt() > 2_700)
            assertEquals(listOf("Lake"), route.stops.map { it.label })
            assertEquals(1, mostAtOnce)
        }
    }

    @Test
    fun anAddedStopIsAnsweredAlsoWhenTheRiderComesBackMeanwhile() {
        for (isFound in listOf(false, true)) rideTest(straight, 5_000 to "Cafe") {
            ride(0 to 0, 0 to 2_000, 500 to 2_000)
            routingSeconds = 90
            hasSignal = isFound
            val answer = ask { addStop(RouteStop(at(500, 4_500), "Pump")) }
            ride(500 to 2_000, 500 to 2_300, 0 to 2_300, 0 to 2_600)
            assertTrue("found: $isFound", isOnSharedRoute() && !answer.isCompleted)
            ride(0 to 2_600, 0 to 3_100)
            assertTrue(answer.await().orEmpty().startsWith(if (isFound) "Added as stop" else "Could not add Pump"))
            assertEquals(if (isFound) listOf("Pump", "Cafe") else listOf("Cafe"), route.stops.map { it.label })
            assertEquals(1, mostAtOnce)
        }
    }

    @Test
    fun aStopReachedDuringASkipStaysReached() = rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 4_000, 500 to 4_000)
        rerouter.addStop(RouteStop(at(700, 4_500), "Pump"))
        assertEquals(listOf("Pump", "Cafe", "Lake"), route.stops.map { it.label })
        stand(500, 4_000, 1)
        routingSeconds = 120
        val answer = ask { skipStop() }
        val count = routes.size
        ride(500 to 4_000, 500 to 5_000, 0 to 5_000, -100 to 5_000)
        assertEquals(setOf(500_000), saved.passed)
        assertTrue(!answer.isCompleted)
        routingSeconds = 0
        ride(-100 to 5_000, -500 to 5_000)
        assertTrue("never back to the cafe", routes.drop(count).none { way -> way.stops.any { it.label == "Cafe" } })
        assertTrue(answer.isCompleted)
        assertNull(answer.await())
        assertEquals(setOf(500_000), saved.passed)
        assertEquals(listOf("Lake"), route.stops.map { it.label })
    }

    // The answer was asked for before, and would lead back there.
    @Test
    fun anAddedStopDoesNotLeadBackToWhatWasReachedMeanwhile() {
        for (onTheLine in listOf(false, true)) for (alsoAdded in listOf(false, true)) rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
            ride(0 to 0, 0 to 4_500)
            if (!onTheLine) ride(0 to 4_500, 500 to 4_500)
            if (alsoAdded) rerouter.addStop(RouteStop(at(0, 4_900), "Water"))
            routingSeconds = 60
            val answer = ask { addStop(RouteStop(at(500, 7_000), "Pump")) }
            ride(if (onTheLine) 0 to 4_500 else 500 to 4_500, 0 to 4_900, 0 to 5_100)
            val count = routes.size
            assertEquals("the cafe is behind", listOf("Lake"), progress.remainingStops.map { it.label })
            ride(0 to 5_100, 0 to 6_600)
            assertTrue(answer.await().orEmpty().startsWith("Added as stop"))
            assertEquals("Pump", route.stops.first().label)
            assertTrue("on the line $onTheLine", routes.drop(count).none { way -> way.stops.any { it.label == "Cafe" || it.label == "Water" } })
            assertTrue(500_000 in saved.passed || saved.alongMeters?.let { it > 5_000 } == true)
            assertEquals(1, mostAtOnce)
            routingSeconds = 0
            ride(0 to 6_600, 500 to 7_000, 0 to 7_100, 0 to 7_300)
            assertEquals("and after it the shared route", listOf("Lake"), route.stops.map { it.label }.also { assertTrue(isOnSharedRoute()) })
        }
    }

    @Test
    fun anAddedStopIsNotAddedWithoutAWayThatLeadsOn() = rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 4_700)
        routingSeconds = 20
        val answer = ask { addStop(RouteStop(at(500, 7_000), "Pump")) }
        ride(0 to 4_700, 0 to 4_850)
        hasSignal = true
        ride(0 to 4_850, 0 to 5_045)
        hasSignal = false
        ride(0 to 5_045, 0 to 5_600)
        assertTrue(answer.await().orEmpty().startsWith("Could not add Pump"))
        assertTrue(isOnSharedRoute())
    }

    @Test
    fun anAnswerAfterTheArrivalDoesNotStartTheRideAgain() {
        for (inGroup in listOf(true, false)) rideTest(straight) {
            isInGroup = inGroup
            ride(0 to 0, 0 to 9_800)
            routingSeconds = 30
            val answer = ask { addStop(RouteStop(at(500, 9_000), "Pump")) }
            val count = routes.size
            ride(0 to 9_800, 0 to 10_000)
            assertEquals(SessionState.ARRIVED, progress.state)
            stand(0, 10_000, 40)
            assertEquals("This ride has already arrived.", answer.await())
            assertEquals(count, routes.size)
            assertEquals(SessionState.ARRIVED, progress.state)
        }
    }

    // The app can be stopped before the first fix on the new way.
    @Test
    fun theStopsBehindBelongToOneWay() = rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 4_700, 500 to 4_700, 0 to 5_000, 40 to 5_040)
        assertEquals(1, saved.stopsBehind)
        rerouter.addStop(RouteStop(at(500, 7_000), "Pump"))
        assertEquals(listOf("Pump", "Lake"), route.stops.map { it.label })
        assertEquals(listOf("Pump", "Lake"), restarted().apply { fix(at(40, 5_040)) }.progress.remainingStops.map { it.label })
    }

    @Test
    fun aLateAnswerForAStopTheLeaderHasClearedIsNotRidden() = rideTest(straight, 9_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000, 500 to 2_000)
        val way = route.geometry
        ride(way.between(0, 1_000))
        val count = routes.size
        val cafe = stops
        routingSeconds = 30
        stops = listOf(RegroupStop(RouteStop(at(0, 6_000), "Lookout"), 6_000.0)) + stops
        ride(way.between(1_000, 1_200))
        assertEquals("Lookout", requests.last().to)
        stops = cafe
        ride(way.between(1_200, 2_200))
        assertEquals("the way to the cafe is still the right one", count, routes.size)
        assertEquals(listOf("Cafe"), route.stops.map { it.label })
    }

    // The way was asked for before the rider had been there on another road.
    @Test
    fun aLateAnswerDoesNotLeadBackToAStopTheRiderHasBeenTo() = rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 2_000, 500 to 2_000)
        routingSeconds = 250
        val before = requests.size
        ride(500 to 2_000, 500 to 3_000)
        val count = routes.size
        assertEquals("one is on its way", before + 1, requests.size)
        routingSeconds = 0
        ride(500 to 3_000, 500 to 5_000, 0 to 5_000, -500 to 5_000, -500 to 5_600)
        assertTrue("nothing leads to the cafe any more", routes.drop(count).none { way -> way.stops.any { it.label == "Cafe" } })
        ride(-500 to 5_600, -500 to 6_500)
        assertEquals("Lake", requests.last().to)
        assertEquals(listOf("Lake"), route.stops.map { it.label })
    }

    @Test
    fun aNewStopIsPlannedOnlyFromAPlaceThatCanBeTrusted() = rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 2_000, 300 to 2_000)
        val before = requests.size
        stops = stops.drop(1)
        repeat(20) { fix(at(900 + 15 * it, 2_000), accuracy = 80.0) }
        assertEquals("nobody knows where the rider is", before, requests.size)
        fix(at(300, 2_100))
        assertEquals("Lake", requests.last().to)
        assertEquals(before + 1, requests.size)
    }

    @Test
    fun theNoteAboutBeingOffTheRouteEndsWithTheWayToTheNewStop() = rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
        ride(0 to 0, 0 to 2_000, 300 to 2_000)
        hasSignal = false
        ride(300 to 2_000, 900 to 2_000)
        assertEquals("no new route yet: no map here", notes.last())
        hasSignal = true
        stops = stops.drop(1)
        while (requests.last().to != "Lake") fix(at(900, 2_000 + ++steps))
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

    // The request has begun in the group, and its answer leads back to it.
    @Test
    fun aLateWayBackIsNotRiddenByWhoHasLeftTheGroup() = rideTest(straight, 5_000 to "Cafe") {
        ride(0 to 0, 0 to 2_000)
        routingSeconds = 20
        ride(0 to 2_000, 150 to 2_000)
        assertEquals("Cafe", requests.single().to)
        isInGroup = false
        routingSeconds = 0
        ride(150 to 2_000, 1_000 to 2_000)
        assertEquals("End" to listOf("Cafe"), requests[1].let { it.to to it.stops })
        assertEquals("only an ordinary one", "r2", routes[1].routeId)
        assertTrue(routes.drop(1).none { it.leftLineAtMeters != null })
    }

    @Test
    fun aSkipOrAnAddedStopIsAnsweredWithAnOrdinaryRouteAfterLeaving() {
        for (isSkip in listOf(false, true)) rideTest(straight, 5_000 to "Cafe", 8_000 to "Lake") {
            ride(0 to 0, 0 to 2_000, 500 to 2_000)
            routingSeconds = 20
            val answer = ask { if (isSkip) skipStop() else addStop(RouteStop(at(600, 3_000), "Pump")) }
            val count = routes.size
            isInGroup = false
            ride(500 to 2_000, 500 to 2_700)
            assertTrue(answer.await()?.startsWith("Added as stop") ?: isSkip)
            assertEquals(if (isSkip) listOf("Lake") else listOf("Pump", "Cafe", "Lake"), route.stops.map { it.label })
            assertTrue(routes.drop(count).none { it.leftLineAtMeters != null })
        }
    }
}
