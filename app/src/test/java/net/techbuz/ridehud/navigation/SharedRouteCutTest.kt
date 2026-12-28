package net.techbuz.ridehud.navigation

import net.techbuz.ridehud.data.navigation.PersistedActiveRoute
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.core.protocol.RiderProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The shared route from somewhere along it.
class SharedRouteCutTest {
    private val shared = sharedRoute(road(0 to 0, 0 to 1_000, 1_000 to 1_000, 1_000 to 0, 0 to 0), 1_500 to "Cafe", 2_500 to "Lake")

    @Test
    fun whatIsBehindIsGone() {
        val cut = shared.from(1_200.0)
        assertEquals(road(200 to 1_000, 1_000 to 1_000, 1_000 to 0, 0 to 0).size, cut.geometry.size)
        assertEquals(2_800.0, cut.totalDistanceMeters.toDouble(), 1.0)
        assertEquals(listOf("Cafe", "Corner 2", "Lake", "Corner 3", "End"), cut.maneuvers.map { it.roadName })
        assertEquals(listOf(300, 800, 1_300, 1_800, 2_800), cut.maneuvers.map { (it.distanceFromStartMeters + 5) / 10 * 10 })
        assertEquals(listOf("Cafe", "Lake"), cut.stops.map { it.label })
        assertEquals("half of the ride has to be ridden", 800.0, cut.noArrivalBeforeMeters!!.toDouble(), 1.0)
        assertTrue(cut.isOn(shared) && shared.route.isOn(shared))
        assertFalse(cut.copy(routeId = "r1@${shared.route.routeId}").isOn(shared))
    }

    @Test
    fun stopsThatThisRiderHasPassedLoseTheirArrival() {
        val cut = shared.from(1_200.0, passed = setOf(150_000))
        assertEquals(listOf("Lake"), cut.stops.map { it.label })
        assertEquals(listOf("Corner 2", "Lake", "Corner 3", "End"), cut.maneuvers.map { it.roadName })
    }

    @Test
    fun theVeryEndIsStillARoute() {
        val cut = shared.from(1e9)
        assertEquals(listOf("End"), cut.maneuvers.map { it.roadName })
        assertEquals(2, cut.geometry.size)
        assertNull(cut.noArrivalBeforeMeters)
        assertEquals(shared.route.geometry, shared.from(-5.0).geometry)
    }

    @Test
    fun aRestartKeepsTheRuleAboutArriving() {
        val route = shared.from(1_200.0)
        assertEquals(route.noArrivalBeforeMeters, PersistedActiveRoute.from("s", 1, route).toNavigationRoute().noArrivalBeforeMeters)
        assertNull("ordinary routes have none", ReplayNavigationEngine.sampleRoute(RiderProfile.BICYCLE).noArrivalBeforeMeters)
    }
}
