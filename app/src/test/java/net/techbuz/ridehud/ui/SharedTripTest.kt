package net.techbuz.ridehud.ui

import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.group.PackedRoute
import net.techbuz.ridehud.data.group.RoutePackage
import net.techbuz.ridehud.data.group.SharedRoutePlan
import net.techbuz.ridehud.data.group.SharedRoutePlanner
import net.techbuz.ridehud.data.navigation.FallbackRoutingProvider
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.data.trips.request
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.domain.navigation.RouteSource
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.offline.valhalla.RideStyle
import net.techbuz.ridehud.ui.saved.knownStart
import net.techbuz.ridehud.ui.saved.toTemplate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// How the trip on the screen becomes one for a group, and that the leader's position stays out of it.
@OptIn(ExperimentalCoroutinesApi::class)
class SharedTripTest {
    private val home = GeoPoint(13.0123, 80.2345)
    private val hotel = SharedPoint(GeoPoint(13.1, 80.1), "Hotel")
    private val cafe = RouteStop(GeoPoint(13.2, 80.0), "Cafe")
    private val hills = GeoPoint(14.0, 79.5)
    private val access = MutableStateFlow(EntitlementState(RideHudTier.PRO_SUBSCRIPTION, DistributionChannel.PLAY, true))
    private val straight = object : RoutingProvider {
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
            val places = stops + RouteStop(destination, destinationLabel)
            val turns = places.map { RouteManeuver(it.label, ManeuverType.ARRIVE, ManeuverModifier.NONE, it.label, it.point, 0) }
            return Result.success(NavigationRoute("r", destinationLabel, profile, 1, listOf(origin) + places.map { it.point }, turns, stops = stops, source = RouteSource.PHONE))
        }
    }

    private fun TestScope.planner() = RoutePreviewPlanner(backgroundScope, straight, access) { home }

    private fun RoutePreviewPlanner.shared() = checkNotNull(plan.value.toSharedTrip())

    private fun sharedPlan(planner: RoutePreviewPlanner): SharedRoutePlan = runBlocking {
        SharedRoutePlanner(FallbackRoutingProvider(null, straight, straight) { access.value }) { true }.plan(planner.shared())
    }

    @Test
    fun aPlannedTripKeepsItsChoices() = runTest {
        val planner = planner()
        assertNull(planner.plan.value.toSharedTrip())
        planner.planRoute(hills, "Hills", RiderProfile.MOTORCYCLE, RideStyle.SCENIC, hotel, listOf(cafe), RouteAvoid(tolls = true))
        runCurrent()
        val trip = planner.shared()
        assertEquals(RouteStop(hills, "Hills") to listOf(cafe), trip.destination to trip.stops)
        assertEquals(RouteStop(hotel.point, "Hotel"), trip.defaultMeetingPoint)
        assertEquals(Triple(RiderProfile.MOTORCYCLE, RideStyle.SCENIC, RouteAvoid(tolls = true)), Triple(trip.profile, trip.style, trip.avoid))
        assertEquals(emptySet<GeoPoint>(), trip.ownPositions)
    }

    @Test
    fun theLeadersPositionIsNowhereInThePackage() = runTest {
        val planner = planner()
        planner.planRoute(hills, "Hills", RiderProfile.MOTORCYCLE, stops = listOf(cafe))
        runCurrent()
        assertEquals("the screen itself plans from here", home, planner.plan.value.route!!.geometry.first())
        val packed = RoutePackage.encode(sharedPlan(planner) as SharedRoutePlan.Planned) as PackedRoute.Ready
        val points = packed.shared.route.geometry + packed.shared.route.maneuvers.map { it.location } + packed.shared.meetingPoint.point
        assertTrue(points.all { ReplayNavigationEngine.haversineMeters(it, home) > 20_000 })
        assertEquals(cafe, packed.shared.meetingPoint)
        assertEquals(listOf(cafe.point, hills), packed.shared.route.geometry)
        val labels = packed.shared.route.maneuvers.map { it.roadName } + packed.shared.meetingPoint.label
        assertFalse(labels.any { "13.01" in it || "80.23" in it })
    }

    @Test
    fun aReversedTripStillKnowsWhichEndIsThePosition() = runTest {
        val planner = planner()
        planner.planRoute(hills, "Hills", RiderProfile.MOTORCYCLE)
        runCurrent()
        planner.reverse("Starting point")
        runCurrent()
        assertEquals("the group would ride to the leader's home", SharedRoutePlan.UsesOwnPosition, sharedPlan(planner))
        planner.reverse("Starting point")
        runCurrent()
        assertEquals("the trip has a start by now", home, planner.plan.value.start?.point)
        assertEquals(SharedRoutePlan.NeedsMeetingPoint, sharedPlan(planner))
        planner.editTrip(listOf(RouteStop(home, "Starting point"), cafe))
        runCurrent()
        assertEquals(SharedRoutePlan.NeedsMeetingPoint, sharedPlan(planner))
        planner.clear()
        assertEquals(emptySet<GeoPoint>(), planner.plan.value.ownPositions)
    }

    @Test
    fun aTemplateSavedWhereTheRiderStoodDoesNotOfferThatAsTheMeetingPoint() = runTest {
        val first = planner()
        first.planRoute(hills, "Hills", RiderProfile.MOTORCYCLE)
        runCurrent()
        val template = first.plan.value.let { it.toTemplate("Sunday", it.knownStart("Starting point")) }!!

        // Opened again later, by an app that knows nothing of the first trip.
        val trip = template.request(access.value, RiderProfile.MOTORCYCLE) { "" }
        val planner = planner()
        planner.planRoute(trip.destination.point, trip.destination.label, trip.profile, trip.style, trip.start, trip.stops, trip.avoid, ownPositions = trip.ownPositions)
        runCurrent()
        assertEquals("the template itself still starts there", home, planner.plan.value.start?.point)
        assertEquals(SharedRoutePlan.NeedsMeetingPoint, sharedPlan(planner))

        first.planRoute(hills, "Hills", RiderProfile.MOTORCYCLE, start = hotel)
        runCurrent()
        val chosen = first.plan.value.let { it.toTemplate("Monday", it.knownStart("Starting point")) }!!
        assertFalse(chosen.start!!.wasPosition)
    }
}
