package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.core.protocol.RiderProfile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReplayPoseTest {

    @Test
    fun replayFixturesCarryEachSegmentsCourseAtSteadySpacing() {
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        val fixes = ReplayNavigationEngine.fixesAlongRoute(route)
        val cornerMeters = ReplayNavigationEngine.haversineMeters(route.geometry[0], route.geometry[1])
        // The sample route runs north to the corner, then east.
        fixes.forEachIndexed { i, fix -> assertEquals(if (i * 15 < cornerMeters) 0.0 else 90.0, fix.bearingDegrees!!, 0.5) }
        assertEquals(route.geometry.last(), fixes.last().point)
        // One replay step at 15 m/s is 15 m, apart from the last one and the one that cuts the corner.
        val steps = fixes.zipWithNext { a, b -> ReplayNavigationEngine.haversineMeters(a.point, b.point) }.dropLast(1)
        assertTrue(steps.all { it <= 15.1 })
        assertEquals(1, steps.count { it < 14.9 })
    }

    @Test
    fun replayCoversTheDistanceItsSpeedPromisesOnBendyRoads() {
        // Real roads have a point every few metres; the watch counts down with the reported speed, so slower progress makes it jump back.
        val bend = List(200) { GeoPoint(13.0 + it * 0.00004, 80.0 + (it % 2) * 0.00002) }
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE).copy(geometry = bend)
        val length = bend.zipWithNext { a, b -> ReplayNavigationEngine.haversineMeters(a, b) }.sum()
        val fixes = ReplayNavigationEngine.fixesAlongRoute(route)
        val rideSeconds = (fixes.size - 1) * ReplayNavigationEngine.REPLAY_STEP_SECONDS
        assertEquals(length / 15.0, rideSeconds, ReplayNavigationEngine.REPLAY_STEP_SECONDS)
    }

    @Test
    fun engineReportsPoseHeadingAndLegLength() = runTest {
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        val engine = ReplayNavigationEngine(
            locationProvider = ReplayLocationProvider(ReplayNavigationEngine.fixesAlongRoute(route), emitDelayMs = 1_000L),
            scope = this,
        )
        val seen = mutableListOf<NavigationProgress>()
        val collector = launch { engine.progress.collect { seen += it } }
        engine.startNavigation(route)
        advanceUntilIdle()

        val firstLeg = seen.first { it.riderLocation != null }
        assertEquals(route.geometry.first(), firstLeg.riderLocation)
        assertEquals(0.0, firstLeg.headingDegrees!!, 0.5)
        // Legs are measured along the drawn line, the same scale as distance-to-maneuver, so the watch arc ends at the turn.
        assertEquals(ReplayNavigationEngine.haversineMeters(route.geometry[0], route.geometry[1]).roundToInt(), firstLeg.legDistanceMeters)

        val secondLeg = seen.last { it.maneuverId == "m-02" && it.riderLocation != null }
        assertEquals(90.0, secondLeg.headingDegrees!!, 0.5)
        assertEquals(ReplayNavigationEngine.haversineMeters(route.geometry[1], route.geometry[2]).roundToInt(), secondLeg.legDistanceMeters)
        engine.stopNavigation()
        collector.cancel()
    }

    @Test
    fun headingFallsBackToCourseBetweenFixesAndIgnoresJitter() = runTest {
        val a = GeoPoint(13.0600, 80.2500)
        val east = GeoPoint(13.0600, 80.2505)
        val jitter = GeoPoint(13.060005, 80.2505)
        val fixes = listOf(a, east, jitter).mapIndexed { i, p -> LocationFix(p, 5.0, 8.0, null, 1_000L * (i + 1)) }
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.BICYCLE)
        val engine = ReplayNavigationEngine(locationProvider = ReplayLocationProvider(fixes, emitDelayMs = 1_000L), scope = this)
        val seen = mutableListOf<NavigationProgress>()
        val collector = launch { engine.progress.collect { seen += it } }
        engine.startNavigation(route)
        advanceUntilIdle()

        val last = seen.last { it.riderLocation == jitter }
        assertNotNull(last.headingDegrees)
        // The sub-2 m jitter fix keeps the eastward course from the previous real move.
        assertEquals(90.0, last.headingDegrees!!, 0.5)
        engine.stopNavigation()
        collector.cancel()
    }
}
