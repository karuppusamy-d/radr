package net.techbuz.ridehud.navigation

import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.MAX_STOPS
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class RideRerouterTest {
    private data class Request(val from: GeoPoint, val heading: Double?, val stops: List<String>, val avoid: RouteAvoid)

    private val here = GeoPoint(13.0590, 80.2600)
    private val stops = listOf(RouteStop(GeoPoint(13.06, 80.25), "Cafe"), RouteStop(GeoPoint(13.07, 80.26), "Fuel"))
    private val planned = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE).copy(routeId = "r0", stops = stops, avoid = RouteAvoid(tolls = true))
    private val progress = MutableStateFlow(NavigationProgress(SessionState.NAVIGATING, riderLocation = here, routeId = "r0", remainingStops = stops))
    private val requests = mutableListOf<Request>()
    private val notes = mutableListOf<String?>()
    private val ridden = mutableListOf<NavigationRoute>()
    private var clock = 100_000L
    private var arrived = false
    private var rideOver = false
    private var answer: Result<Unit> = Result.success(Unit)
    private var pause: CompletableDeferred<Unit>? = null

    private val routing = object : RoutingProvider {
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
            requests += Request(origin, originHeadingDegrees, stops.map { it.label }, avoid)
            val id = "r${requests.size}"
            pause?.await()
            return answer.map { planned.copy(routeId = id, stops = stops) }
        }
    }

    private val rerouter = RideRerouter(
        routing = routing,
        progress = progress,
        route = planned,
        elapsedMs = { clock },
        hasArrived = { arrived },
        onNote = { notes += it },
        replaceRoute = { route -> (!rideOver).also { if (it) ridden += route } },
        routingContext = EmptyCoroutineContext,
    )

    private fun TestScope.fix(afterMs: Long, state: SessionState = SessionState.OFF_ROUTE, speedKmh: Int = 30, remaining: List<RouteStop> = progress.value.remainingStops) {
        clock += afterMs
        progress.value = progress.value.copy(
            state = state,
            speedKmh = speedKmh,
            headingDegrees = 90.0,
            remainingStops = remaining,
            riderLocation = GeoPoint(here.latitude, here.longitude + clock / 1e9),
        )
        runCurrent()
    }

    private fun TestScope.follow() {
        backgroundScope.launch { rerouter.follow() }
        runCurrent()
        notes.clear()
    }

    @Test
    fun aNewRouteIsAskedForAfterFourSecondsOffTheRoute() = runTest {
        follow()
        fix(1_000)
        fix(3_999)
        assertEquals(0, requests.size)
        assertEquals(listOf<String?>("rerouting"), notes)
        fix(1)
        assertEquals(1, requests.size)
        assertEquals(progress.value.riderLocation, requests.single().from)
        assertEquals("what the rider avoids still counts", RouteAvoid(tolls = true), requests.single().avoid)
        assertEquals("r1", ridden.single().routeId)
        assertNull(notes.last())
    }

    @Test
    fun comingBackToTheRouteStartsTheWaitAgain() = runTest {
        follow()
        fix(1_000)
        fix(3_000)
        fix(500, state = SessionState.NAVIGATING)
        assertNull(notes.last())
        fix(1_000)
        fix(3_000)
        assertEquals(0, requests.size)
    }

    @Test
    fun aFailedRequestIsExplainedAndRepeatedOnlyAfterTheCooldown() = runTest {
        follow()
        answer = Result.failure(IOException("no signal"))
        fix(1_000)
        fix(4_000)
        assertEquals("no new route yet: no signal", notes.last())
        fix(11_999)
        assertEquals(1, requests.size)
        answer = Result.success(Unit)
        fix(1)
        assertEquals(2, requests.size)
        assertEquals("r2", ridden.single().routeId)
        assertNull(notes.last())
    }

    @Test
    fun theCourseIsOnlySentAboveWalkingPace() = runTest {
        follow()
        answer = Result.failure(IOException())
        fix(1_000)
        fix(4_000, speedKmh = 7)
        fix(12_000, speedKmh = 8)
        assertEquals(listOf(null, 90.0), requests.map { it.heading })
    }

    @Test
    fun walkingAwayAfterArrivingFindsNoNewRoute() = runTest {
        follow()
        arrived = true
        fix(1_000)
        fix(60_000)
        assertEquals(0, requests.size)
        assertNull(rerouter.skipStop())
        assertEquals(0, requests.size)
    }

    @Test
    fun aRouteThatComesAfterTheRideEndedIsDropped() = runTest {
        follow()
        pause = CompletableDeferred()
        fix(1_000)
        fix(4_000)
        rideOver = true
        pause!!.complete(Unit)
        runCurrent()
        assertEquals(1, requests.size)
        assertTrue(ridden.isEmpty())
    }

    @Test
    fun aRerouteLeavesOutTheStopsAlreadyVisited() = runTest {
        follow()
        fix(1_000, remaining = stops.drop(1))
        fix(4_000)
        assertEquals(listOf("Fuel"), requests.single().stops)
    }

    @Test
    fun skippingDropsOnlyTheNextStop() = runTest {
        follow()
        assertNull(rerouter.skipStop())
        assertEquals(listOf("Fuel"), requests.single().stops)
        // The progress still describes the old route, so the screen still names the stop that was just skipped.
        assertNull(rerouter.skipStop())
        assertEquals(1, requests.size)
        progress.value = progress.value.copy(routeId = "r1", remainingStops = stops.drop(1))
        assertNull(rerouter.skipStop())
        assertEquals(emptyList<String>(), requests.last().stops)
        progress.value = progress.value.copy(routeId = "r2", remainingStops = emptyList())
        assertNull(rerouter.skipStop())
        assertEquals(2, requests.size)
        assertEquals(2, ridden.size)
    }

    @Test
    fun aSecondTapWhileTheNewRouteIsLookedUpSkipsNothingMore() = runTest {
        follow()
        pause = CompletableDeferred()
        repeat(2) { backgroundScope.launch { rerouter.skipStop() } }
        runCurrent()
        pause!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(listOf("Fuel")), requests.map { it.stops })
        assertEquals("r1", ridden.single().routeId)
    }

    @Test
    fun aStopThatCannotBeSkippedStaysOnTheRoute() = runTest {
        follow()
        answer = Result.failure(IOException("No road route found"))
        assertEquals("Could not skip Cafe. No road route found", rerouter.skipStop())
        assertTrue(ridden.isEmpty())
        progress.value = progress.value.copy(riderLocation = null)
        assertEquals("RideHud needs a GPS fix before it can skip a stop.", rerouter.skipStop())
        assertEquals(1, requests.size)
    }

    @Test
    fun skippingDuringARerouteWaitsForItsRoute() = runTest {
        follow()
        pause = CompletableDeferred()
        fix(1_000)
        fix(4_000)
        backgroundScope.launch { rerouter.skipStop() }
        runCurrent()
        assertEquals(1, requests.size)
        pause!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(listOf("Cafe", "Fuel"), listOf("Fuel")), requests.map { it.stops })
        assertEquals(listOf("r1", "r2"), ridden.map { it.routeId })
    }

    @Test
    fun aStopIsAddedWhereItFitsTheRideAndStopsAlreadyPassedStayGone() = runTest {
        progress.value = progress.value.copy(remainingStops = stops.drop(1), remainingDistanceMeters = 0)
        val message = rerouter.addStop(RouteStop(planned.geometry.last().let { it.copy(longitude = it.longitude - 0.002) }, "Lunch"))
        assertTrue(message, message.startsWith("Added as stop B"))
        assertEquals(listOf("Fuel", "Lunch"), requests.single().stops)
        assertEquals("r1", ridden.single().routeId)
    }

    @Test
    fun aSecondTapAddsTheStopOnlyOnce() = runTest {
        val lunch = RouteStop(GeoPoint(13.08, 80.27), "Lunch")
        val said = mutableListOf<String>()
        pause = CompletableDeferred()
        repeat(2) { backgroundScope.launch { said += rerouter.addStop(lunch) } }
        runCurrent()
        pause!!.complete(Unit)
        runCurrent()
        assertEquals(1, requests.size)
        assertEquals("Lunch is already on this trip.", said.last())
        val end = RouteStop(planned.geometry.last(), planned.destinationLabel)
        assertEquals("${end.label} is already on this trip.", rerouter.addStop(end))
    }

    @Test
    fun aStopThatCannotBeAddedLeavesTheRideAloneAndSaysWhy() = runTest {
        val lunch = RouteStop(GeoPoint(13.08, 80.27), "Lunch")
        answer = Result.failure(IOException("no signal"))
        assertEquals("Could not add Lunch. no signal", rerouter.addStop(lunch))
        progress.value = progress.value.copy(remainingStops = List(MAX_STOPS) { stops[0] })
        assertEquals("A trip can have up to 8 stops.", rerouter.addStop(lunch))
        progress.value = progress.value.copy(remainingStops = stops, riderLocation = null)
        assertEquals("RideHud needs a GPS fix before it can add a stop.", rerouter.addStop(lunch))
        arrived = true
        assertEquals("This ride has already arrived.", rerouter.addStop(lunch))
        assertEquals(1, requests.size)
        assertTrue(ridden.isEmpty())
    }
}
