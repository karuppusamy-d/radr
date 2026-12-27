package com.radr.app.ui

import com.radr.app.data.entitlement.DistributionChannel
import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.RadrTier
import com.radr.app.data.share.SharedPoint
import com.radr.app.data.trips.request
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.RouteAvoid
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.ui.saved.knownStart
import com.radr.app.ui.saved.toTemplate
import com.radr.core.protocol.RiderProfile
import com.radr.offline.valhalla.RideStyle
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
    private val pro = EntitlementState(RadrTier.PRO_LIFETIME, DistributionChannel.PLAY, billingAvailable = true)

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
