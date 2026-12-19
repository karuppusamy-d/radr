package com.radr.app.data.navigation

import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.LocationFix
import com.radr.app.domain.navigation.NavigationProgress
import com.radr.core.protocol.RiderProfile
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
        val corner = route.geometry[1]
        val cornerIndex = fixes.indexOfFirst { it.point == corner }
        // The sample route runs north to the corner, then east.
        assertTrue(cornerIndex > 1)
        fixes.take(cornerIndex).forEach { assertEquals(0.0, it.bearingDegrees!!, 0.5) }
        fixes.drop(cornerIndex).forEach { assertEquals(90.0, it.bearingDegrees!!, 0.5) }
        assertEquals(route.geometry.last(), fixes.last().point)
        // One replay step at 15 m/s is 30 m; no jump between consecutive fixes may exceed it.
        fixes.zipWithNext().forEach { (a, b) -> assertTrue(ReplayNavigationEngine.haversineMeters(a.point, b.point) <= 30.5) }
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
