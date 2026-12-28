package net.techbuz.ridehud.data.group

import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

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
    fun aTripDoesNotPrintItsPlaces() = assertEquals("SharedTrip(2 stops)", trip.toString())
}
