package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteManeuver
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

class RouteTrackerTest {

    private fun fix(lat: Double, lon: Double) = LocationFix(GeoPoint(lat, lon), 5.0, 10.0, null, 0L)

    // Metres east (x) and north (y) of 13.0, 80.2.
    private fun at(x: Double, y: Double) = GeoPoint(13.0 + y / 111_320.0, 80.2 + x / (111_320.0 * cos(Math.toRadians(13.0))))

    private fun pointsAlong(line: List<GeoPoint>, stepMeters: Double): List<GeoPoint> {
        val out = mutableListOf<GeoPoint>()
        var carry = 0.0
        for ((a, b) in line.zipWithNext()) {
            val length = ReplayNavigationEngine.haversineMeters(a, b)
            var pos = carry
            while (pos < length) {
                val t = pos / length
                out += GeoPoint(a.latitude + (b.latitude - a.latitude) * t, a.longitude + (b.longitude - a.longitude) * t)
                pos += stepMeters
            }
            carry = pos - length
        }
        return out + line.last()
    }

    @Test
    fun aLoopThatCrossesItsOwnRouteStaysOnRoute() {
        // Like a cloverleaf ramp: east through the crossing, three right turns round a 100 m block, then north back through the same crossing.
        val route = listOf(at(-300.0, 0.0), at(0.0, 0.0), at(100.0, 0.0), at(100.0, -100.0), at(0.0, -100.0), at(0.0, 300.0))
        val tracker = RouteTracker(route, offRouteMeters = 45.0)
        // At the crossing, GPS noise puts the fix 3 m off the first pass and 1 m off the second, 400 m further on.
        val fixes = pointsAlong(route, 10.0).map { p -> if (ReplayNavigationEngine.haversineMeters(p, at(0.0, 0.0)) < 1.0) at(1.0, 3.0) else p }
        var previous = 0.0
        for (p in fixes) {
            val match = tracker.locate(p)
            assertTrue("off route at ${match.alongMeters}", match.onRoute)
            assertTrue("jumped from $previous to ${tracker.alongMeters}", tracker.alongMeters - previous <= 15.0)
            previous = tracker.alongMeters
        }
        assertEquals(tracker.totalMeters, tracker.furthestMeters, 1.0)
    }

    @Test
    fun aRoundTripOnADualCarriagewayDoesNotArriveWhenTheFirstFixIsNearerTheWayBack() = runTest {
        // North 1 km on one carriageway, across, and back south on the other 15 m away, ending 15 m from the start.
        val geometry = listOf(at(0.0, 0.0), at(0.0, 1000.0), at(15.0, 1000.0), at(15.0, 0.0))
        val maneuvers = listOf(
            RouteManeuver("d-1", ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "North", geometry[0], 0),
            RouteManeuver("d-2", ManeuverType.TURN_RIGHT, ManeuverModifier.RIGHT, "Across", geometry[1], 1000),
            RouteManeuver("d-3", ManeuverType.TURN_RIGHT, ManeuverModifier.RIGHT, "South", geometry[2], 1015),
            RouteManeuver("d-4", ManeuverType.ARRIVE, ManeuverModifier.NONE, "Home", geometry[3], 2015),
        )
        val route = NavigationRoute("dual", "Home", RiderProfile.MOTORCYCLE, 2015, geometry, maneuvers)
        // 9 m from the outbound carriageway and 6 m from the return one.
        val start = at(9.0, 5.0)
        val engine = ReplayNavigationEngine(ReplayLocationProvider(listOf(fix(start.latitude, start.longitude)), emitDelayMs = 0L), this)
        engine.startNavigation(route)
        advanceUntilIdle()
        assertEquals(SessionState.NAVIGATING, engine.progress.value.state)
        assertEquals("d-2", engine.progress.value.maneuverId)
        engine.stopNavigation()
    }

    @Test
    fun wideJunctionAdvancesWithoutPassingWithinTwentyMetresOfTheTurnPoint() = runTest {
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        // The rider cuts the corner about 30 m wide of the turn point, as on a big junction or with GPS drift.
        val fixes = listOf(fix(13.0590, 80.25423), fix(13.0603, 80.25428))
        val engine = ReplayNavigationEngine(ReplayLocationProvider(fixes, emitDelayMs = 0L), this)
        engine.startNavigation(route)
        advanceUntilIdle()
        val progress = engine.progress.value
        assertEquals(SessionState.NAVIGATING, progress.state)
        assertEquals("m-02", progress.maneuverId)
        engine.stopNavigation()
    }

    @Test
    fun outAndBackRouteKeepsTheReturnLegInsteadOfJumpingBack() {
        val a = GeoPoint(13.0000, 80.2000)
        val b = GeoPoint(13.0045, 80.2000)
        val c = GeoPoint(13.0045, 80.20014)
        val d = GeoPoint(13.0000, 80.20014)
        val maneuvers = listOf(
            RouteManeuver("t-1", ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Out", a, 0),
            RouteManeuver("t-2", ManeuverType.TURN_RIGHT, ManeuverModifier.RIGHT, "Link", b, 500),
            RouteManeuver("t-3", ManeuverType.TURN_RIGHT, ManeuverModifier.RIGHT, "Back", c, 515),
            RouteManeuver("t-4", ManeuverType.ARRIVE, ManeuverModifier.NONE, "Home", d, 1015),
        )
        val route = NavigationRoute("loop", "Home", RiderProfile.MOTORCYCLE, 1015, listOf(a, b, c, d), maneuvers)
        val tracker = RouteTracker(route.geometry, offRouteMeters = 45.0)
        val positions = tracker.maneuverPositions(route.maneuvers)
        assertTrue(positions.toList().zipWithNext().all { (x, y) -> x <= y })
        tracker.locate(GeoPoint(13.0020, 80.2000))
        tracker.locate(GeoPoint(13.0044, 80.2000))
        tracker.locate(GeoPoint(13.0044, 80.20014))
        // Between the two carriageways and slightly nearer the outbound one.
        val back = tracker.locate(GeoPoint(13.0025, 80.20006))
        assertTrue(back.onRoute)
        assertEquals(tracker.totalMeters - 278.0, back.alongMeters, 10.0)
    }

    @Test
    fun ridingBackAlongTheRouteGoesOffRouteInsteadOfRewindingProgress() {
        // North 1 km, then east 1 km; the rider turns round after 300 m and rides back down the same road.
        val route = listOf(GeoPoint(13.0000, 80.2000), GeoPoint(13.0090, 80.2000), GeoPoint(13.0090, 80.2092))
        val tracker = RouteTracker(route, offRouteMeters = 45.0)
        val stepDeg = 0.00009
        for (i in 0..30) tracker.locate(GeoPoint(13.0000 + i * stepDeg, 80.2000))
        val peak = tracker.furthestMeters
        assertEquals(300.0, peak, 5.0)
        var firstOff = -1
        for (i in 1..30) {
            val match = tracker.locate(GeoPoint(13.0000 + (30 - i) * stepDeg, 80.2000))
            if (!match.onRoute && firstOff < 0) firstOff = i
            assertTrue(tracker.alongMeters >= peak - 60.0 - 1e-6)
        }
        // About 60 m of slack behind the furthest point plus the 45 m corridor, at 10 m per fix.
        assertTrue("first off-route fix $firstOff", firstOff in 10..12)
    }

    @Test
    fun reachingTheDestinationArrivesEvenWhenTheRouteLoopsPastIt() = runTest {
        // One-way streets send the route past the destination, round a block and back; the rider passes 22 m from it on the way out.
        val start = GeoPoint(13.0000, 80.2000)
        val goal = GeoPoint(13.0040, 80.2002)
        val geometry = listOf(start, GeoPoint(13.0060, 80.2000), GeoPoint(13.0060, 80.2020), GeoPoint(13.0040, 80.2020), goal)
        val maneuvers = listOf(
            RouteManeuver("a-1", ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "Main", start, 0),
            RouteManeuver("a-2", ManeuverType.TURN_RIGHT, ManeuverModifier.RIGHT, "Loop", geometry[1], 668),
            RouteManeuver("a-3", ManeuverType.TURN_RIGHT, ManeuverModifier.RIGHT, "Loop", geometry[2], 885),
            RouteManeuver("a-4", ManeuverType.TURN_RIGHT, ManeuverModifier.RIGHT, "Back", geometry[3], 1107),
            RouteManeuver("a-5", ManeuverType.ARRIVE, ManeuverModifier.NONE, "Goal", goal, 1302),
        )
        val route = NavigationRoute("loop-past", "Goal", RiderProfile.MOTORCYCLE, 1302, geometry, maneuvers)
        val fixes = (0..4).map { fix(13.0000 + it * 0.001, 80.2000) }
        val engine = ReplayNavigationEngine(ReplayLocationProvider(fixes, emitDelayMs = 0L), this)
        engine.startNavigation(route)
        advanceUntilIdle()
        assertEquals(SessionState.ARRIVED, engine.progress.value.state)
        engine.stopNavigation()
    }

    @Test
    fun aRouteThatEndsWhereItStartsDoesNotArriveAtTheStart() = runTest {
        // Round the block: north, east, south and back west to the start.
        val home = GeoPoint(13.0000, 80.2000)
        val geometry = listOf(home, GeoPoint(13.0040, 80.2000), GeoPoint(13.0040, 80.2040), GeoPoint(13.0000, 80.2040), home)
        val maneuvers = listOf(
            RouteManeuver("r-1", ManeuverType.DEPART, ManeuverModifier.STRAIGHT, "North", home, 0),
            RouteManeuver("r-2", ManeuverType.TURN_RIGHT, ManeuverModifier.RIGHT, "East", geometry[1], 445),
            RouteManeuver("r-3", ManeuverType.TURN_RIGHT, ManeuverModifier.RIGHT, "South", geometry[2], 879),
            RouteManeuver("r-4", ManeuverType.TURN_RIGHT, ManeuverModifier.RIGHT, "West", geometry[3], 1324),
            RouteManeuver("r-5", ManeuverType.ARRIVE, ManeuverModifier.NONE, "Home", home, 1758),
        )
        val route = NavigationRoute("round", "Home", RiderProfile.MOTORCYCLE, 1758, geometry, maneuvers)
        val engine = ReplayNavigationEngine(ReplayLocationProvider(listOf(fix(13.0001, 80.2000)), emitDelayMs = 0L), this)
        engine.startNavigation(route)
        advanceUntilIdle()
        assertEquals(SessionState.NAVIGATING, engine.progress.value.state)
        engine.stopNavigation()
    }
}
