package net.techbuz.ridehud.ui

import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.data.trips.request
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.ui.saved.knownStart
import net.techbuz.ridehud.ui.saved.toTemplate
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.RideStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TripTemplatePlanTest {
    private val home = GeoPoint(13.0, 80.2)
    private val plan = RoutePlanState(
        destination = GeoPoint(12.6, 80.2),
        label = "Beach",
        profile = RiderProfile.MOTORCYCLE,
        requestedStyle = RideStyle.SCENIC,
        stops = listOf(RouteStop(GeoPoint(12.9, 80.2), "Coffee"), RouteStop(GeoPoint(12.8, 80.2), "Fuel")),
        avoid = RouteAvoid(highways = true, ferries = true),
        origin = home,
    )
    private val pro = EntitlementState(RideHudTier.PRO_LIFETIME, DistributionChannel.PLAY, billingAvailable = true)

    @Test
    fun aSavedPlanOpensAsTheSamePlan() {
        val request = plan.toTemplate("Sunday", plan.knownStart("Starting point"))!!.request(pro, RiderProfile.BICYCLE) { "" }

        assertEquals(SharedPoint(plan.destination!!, "Beach"), request.destination)
        assertEquals(SharedPoint(home, "Starting point"), request.start)
        assertEquals(plan.stops, request.stops)
        assertEquals(plan.profile, request.profile)
        assertEquals(plan.requestedStyle, request.style)
        assertEquals(plan.avoid, request.avoid)
    }

    @Test
    fun theStartIsOnlyKeptWhenTheRiderWantsIt() {
        assertNull(plan.toTemplate("Sunday", null)!!.start)
        val shared = SharedPoint(GeoPoint(11.0, 79.0), "Hotel")
        assertEquals(shared, plan.copy(start = shared).knownStart("Starting point"))
        assertNull(plan.copy(origin = null).knownStart("Starting point"))
        assertNull(RoutePlanState().toTemplate("Nothing", null))
    }
}
