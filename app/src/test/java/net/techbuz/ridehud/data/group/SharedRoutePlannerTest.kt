package net.techbuz.ridehud.data.group

import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.map.catalog.RegionBbox
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.navigation.FallbackRoutingProvider
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.domain.navigation.RouteSource
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SharedRoutePlannerTest {
    // Draws straight lines between the places, or fails.
    private class Router(private val source: RouteSource, private val works: Boolean = true) : RoutingProvider {
        val asked = mutableListOf<List<GeoPoint>>()
        var style: RideStyle? = null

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
            val places = listOf(origin) + stops.map { it.point } + destination
            asked += places
            style = rideStyle
            if (!works) return Result.failure(IOException("no tiles"))
            var along = 0
            val arrivals = places.zipWithNext().mapIndexed { i, (from, to) ->
                along += ReplayNavigationEngine.haversineMeters(from, to).toInt()
                RouteManeuver("a$i", ManeuverType.ARRIVE, ManeuverModifier.NONE, stops.getOrNull(i)?.label ?: destinationLabel, to, along)
            }
            return Result.success(NavigationRoute("r", destinationLabel, profile, along, places, arrivals, rideStyle = rideStyle, stops = stops, avoid = avoid, source = source))
        }
    }

    private val forbidden = object : RoutingProvider {
        override suspend fun computeRoute(
            origin: GeoPoint,
            destination: GeoPoint,
            destinationLabel: String,
            profile: RiderProfile,
            originHeadingDegrees: Double?,
            rideStyle: RideStyle,
            stops: List<RouteStop>,
            avoid: RouteAvoid,
        ): Result<NavigationRoute> = throw AssertionError("a shared route must not be asked for online")
    }

    private val home = GeoPoint(13.0, 80.2)
    private val hotel = RouteStop(GeoPoint(13.1, 80.1), "Hotel")
    private val cafe = RouteStop(GeoPoint(13.2, 80.0), "Cafe")
    private val fuel = RouteStop(GeoPoint(13.5, 79.8), "Fuel")
    private val hills = RouteStop(GeoPoint(14.0, 79.5), "Hills")
    private val trip = SharedTrip(hills, hotel, listOf(cafe, fuel), RiderProfile.MOTORCYCLE, RideStyle.BALANCED, RouteAvoid(), setOf(home))
    private val native = Router(RouteSource.PHONE)
    private val basic = Router(RouteSource.PHONE_BASIC)
    private var access = EntitlementState(RideHudTier.PRO_SUBSCRIPTION, DistributionChannel.PLAY, true)

    private fun planner(native: RoutingProvider = this.native, isCovered: (GeoPoint) -> Boolean = { true }) =
        SharedRoutePlanner(FallbackRoutingProvider(forbidden, native, basic) { access }, isCovered = isCovered)

    @Test
    fun aSubscriberWithASignalStillPlansOnThePhone() = runBlocking {
        val plan = planner().plan(trip) as SharedRoutePlan.Planned
        assertEquals(RouteSource.PHONE, plan.route.source)
        assertEquals(hotel, plan.meetingPoint)
        assertEquals(listOf(listOf(hotel, cafe, fuel, hills).map { it.point }), native.asked)
        assertEquals(0, basic.asked.size)
    }

    @Test
    fun theBasicRouterAnswersWhenTheNativeOneCannotAndIsNamed() = runBlocking {
        val plan = planner(native = Router(RouteSource.PHONE, works = false)).plan(trip) as SharedRoutePlan.Planned
        assertEquals(RouteSource.PHONE_BASIC, plan.route.source)
        assertTrue(plan.route.source.isOnPhone)
    }

    @Test
    fun scenicNeedsThePlanThatHasIt() = runBlocking {
        planner().plan(trip.copy(style = RideStyle.SCENIC))
        assertEquals(RideStyle.SCENIC, native.style)
        access = EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, true)
        planner().plan(trip.copy(style = RideStyle.SCENIC))
        assertEquals(RideStyle.BALANCED, native.style)
    }

    @Test
    fun theMeetingPointIsTheSavedStartThenTheFirstStop() = runBlocking {
        assertEquals(hotel, trip.defaultMeetingPoint)
        val withoutStart = trip.copy(start = null)
        assertEquals(cafe, withoutStart.defaultMeetingPoint)
        val plan = planner().plan(withoutStart) as SharedRoutePlan.Planned
        // The cafe is where the ride starts, so it is no longer a stop on the way.
        assertEquals(listOf(cafe, fuel, hills).map { it.point }, native.asked.single())
        assertEquals(listOf(fuel), plan.route.stops)

        val picked = RouteStop(GeoPoint(13.3, 80.3), "Temple")
        assertEquals(picked, (planner().plan(withoutStart, picked) as SharedRoutePlan.Planned).meetingPoint)
        assertEquals(listOf(picked, cafe, fuel, hills).map { it.point }, native.asked.last())
    }

    @Test
    fun meetingAtAStopLeavesOutTheWayToIt() = runBlocking {
        val lake = RouteStop(GeoPoint(13.7, 79.7), "Lake")
        val longer = trip.copy(stops = listOf(cafe, fuel, lake))
        val plan = planner().plan(longer, fuel) as SharedRoutePlan.Planned
        assertEquals(listOf(fuel, lake, hills).map { it.point }, native.asked.last())
        assertEquals(listOf(lake), plan.route.stops)
        planner().plan(longer, lake)
        assertEquals(listOf(lake, hills).map { it.point }, native.asked.last())

        // What comes before it is not shared, so it may be the leader's position.
        val here = RouteStop(home, "Starting point")
        assertTrue(planner().plan(longer.copy(stops = listOf(here, fuel, lake)), fuel) is SharedRoutePlan.Planned)
    }

    @Test
    fun aRoundTripKeepsTheStopsBeforeItComesBackToItsStart() = runBlocking {
        planner().plan(trip.copy(stops = listOf(cafe, hotel, fuel)))
        assertEquals(listOf(hotel, cafe, hotel, fuel, hills).map { it.point }, native.asked.last())
    }

    @Test
    fun withoutAStartOrAStopTheLeaderHasToPick() = runBlocking {
        val direct = trip.copy(start = null, stops = emptyList())
        assertNull(direct.defaultMeetingPoint)
        assertEquals(SharedRoutePlan.NeedsMeetingPoint, planner().plan(direct))
        assertEquals(0, native.asked.size)
    }

    @Test
    fun placesThatAreTheLeadersPositionAreNeverUsed() = runBlocking {
        val here = RouteStop(home, "Starting point")
        assertEquals(cafe, trip.copy(start = here).defaultMeetingPoint)
        assertNull(trip.copy(start = here, stops = emptyList()).defaultMeetingPoint)
        for (attempt in listOf(trip.copy(destination = here), trip.copy(stops = listOf(cafe, here)))) {
            assertEquals(SharedRoutePlan.UsesOwnPosition, planner().plan(attempt))
        }
        assertEquals(SharedRoutePlan.UsesOwnPosition, planner().plan(trip, here))
        assertEquals(0, native.asked.size)
    }

    @Test
    fun aTripToTheLeadersPositionSaysSoBeforeItAsksForAMeetingPoint() = runBlocking {
        val here = RouteStop(home, "Starting point")
        for (attempt in listOf(trip.copy(start = null, stops = emptyList(), destination = here), trip.copy(start = null, stops = listOf(here)))) {
            assertNull(attempt.defaultMeetingPoint)
            assertEquals(SharedRoutePlan.UsesOwnPosition, planner().plan(attempt))
        }
        assertEquals(0, native.asked.size)
    }

    @Test
    fun missingMapsInTheMiddleAreNamed() = runBlocking {
        val gapped = planner { it.latitude !in 13.6..13.8 }.plan(trip) as SharedRoutePlan.MissingMaps
        assertFalse(gapped.isEstimate)
        val gap = gapped.gaps.gaps.single()
        assertTrue(gap.fromMeters > 40_000 && gap.toMeters - gap.fromMeters in 20_000.0..32_000.0)
        assertTrue(gap.samples.all { it.latitude in 13.6..13.8 })
    }

    @Test
    fun withoutARouteTheGapsAreEstimatedFromThePlaces() = runBlocking {
        val broken = Router(RouteSource.PHONE, works = false)
        val nowhere = SharedRoutePlanner(FallbackRoutingProvider(forbidden, broken, broken) { access }) { it.latitude < 13.4 }
        assertTrue((nowhere.plan(trip) as SharedRoutePlan.MissingMaps).isEstimate)
        val covered = SharedRoutePlanner(FallbackRoutingProvider(forbidden, broken, broken) { access }) { true }
        assertEquals("no tiles", (covered.plan(trip) as SharedRoutePlan.NoRoute).error.message)
    }

    @Test
    fun aPlaceWithoutAMapIsNamedWhenThereIsNoRoute() = runBlocking {
        val broken = Router(RouteSource.PHONE, works = false)
        for (place in listOf(hotel, cafe, fuel, hills)) {
            // Only about 1 km around the place, far less than what counts as a gap on the way.
            val isCovered = { point: GeoPoint -> ReplayNavigationEngine.haversineMeters(point, place.point) > 1_000 }
            val plan = SharedRoutePlanner(FallbackRoutingProvider(forbidden, broken, broken) { access }, isCovered = isCovered).plan(trip)
            assertTrue("$place", plan is SharedRoutePlan.MissingMaps && plan.isEstimate)
            val gaps = (plan as SharedRoutePlan.MissingMaps).gaps
            assertEquals(listOf(place.point), gaps.gaps.single().samples)
            val before = listOf(hotel, cafe, fuel, hills).takeWhile { it != place } + place
            assertEquals(before.zipWithNext { a, b -> ReplayNavigationEngine.haversineMeters(a.point, b.point) }.sum(), gaps.gaps.single().fromMeters, 0.01)
            val box = RegionBbox(place.point.longitude - 0.05, place.point.latitude - 0.05, place.point.longitude + 0.05, place.point.latitude + 0.05)
            val region = RegionCatalogEntry("around", "around", "IN", box, buildDate = "2026-12-20", osmTimestamp = "2026-12-20", downloadBytes = 1)
            assertEquals(listOf(region), gaps.regionsFor(listOf(region)).needed)
            // With a route, the same hole is only the edge of a map.
            assertTrue(planner(isCovered = isCovered).plan(trip) is SharedRoutePlan.Planned)
        }
    }

    @Test
    fun aCancelledPlanStopsWhereItIs() = runTest {
        val waiting = object : RoutingProvider {
            var isAsked = false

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
                isAsked = true
                awaitCancellation()
            }
        }
        var checks = 0
        val routing = launch { planner(native = waiting) { ++checks > 0 }.plan(trip) }
        runCurrent()
        assertTrue(waiting.isAsked)
        routing.cancelAndJoin()
        assertEquals(0, checks)
        assertEquals("the next router must not start", 0, basic.asked.size)

        var ended: SharedRoutePlan? = null
        lateinit var checking: Job
        checking = launch(start = CoroutineStart.LAZY) {
            ended = planner {
                checks++
                checking.cancel()
                true
            }.plan(trip)
        }
        checking.join()
        assertEquals(1, checks)
        assertNull(ended)
    }

    @Test
    fun mapFilesAreNotReadOnTheThreadThatAsks() = runBlocking {
        val threads = HashSet<Thread>()
        planner { threads.add(Thread.currentThread()) || true }.plan(trip)
        assertFalse(Thread.currentThread() in threads)
        assertTrue(threads.isNotEmpty())
    }

    @Test
    fun aTripDoesNotPrintItsPlaces() = assertEquals("SharedTrip(2 stops)", trip.toString())
}
