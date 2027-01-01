package net.techbuz.ridehud.data.navigation

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.ferrostar.ManeuverModifier as FsManeuverModifier
import uniffi.ferrostar.ManeuverType as FsManeuverType

@OptIn(ExperimentalCoroutinesApi::class)
class NavigationEngineTest {

    @Test
    fun mapsValhallaCostingProfilesAndManeuvers() {
        assertEquals("motorcycle", FerrostarMappers.toValhallaCostingProfile(RiderProfile.MOTORCYCLE))
        assertEquals("bicycle", FerrostarMappers.toValhallaCostingProfile(RiderProfile.BICYCLE))
        assertEquals("motorcycle", FerrostarMappers.toValhallaCostingProfile(RiderProfile.UNKNOWN))

        assertEquals(
            ManeuverType.TURN_RIGHT,
            FerrostarMappers.mapManeuverType(FsManeuverType.TURN, FsManeuverModifier.RIGHT)
        )
        assertEquals(
            ManeuverType.SHARP_LEFT,
            FerrostarMappers.mapManeuverType(FsManeuverType.TURN, FsManeuverModifier.SHARP_LEFT)
        )
        assertEquals(
            ManeuverType.UTURN,
            FerrostarMappers.mapManeuverType(FsManeuverType.TURN, FsManeuverModifier.U_TURN)
        )
        assertEquals(
            ManeuverType.ROUNDABOUT,
            FerrostarMappers.mapManeuverType(FsManeuverType.ROUNDABOUT, FsManeuverModifier.RIGHT)
        )
        assertEquals(
            ManeuverModifier.SLIGHT_LEFT,
            FerrostarMappers.mapManeuverModifier(FsManeuverModifier.SLIGHT_LEFT)
        )
    }

    @Test
    fun replayEngineProgressesThroughMotorcycleAndBicycleFixturesOffline() = runTest {
        for (profile in listOf(RiderProfile.MOTORCYCLE, RiderProfile.BICYCLE)) {
            val route = ReplayNavigationEngine.sampleRoute(profile)
            val provider = ReplayLocationProvider(
                fixes = ReplayNavigationEngine.sampleFixes(profile),
                emitDelayMs = 0L,
            )
            val engine = ReplayNavigationEngine(
                locationProvider = provider,
                scope = this,
                epochSecondsProvider = { 10_000L },
            )

            engine.startNavigation(route)
            advanceUntilIdle()

            assertEquals(SessionState.ARRIVED, engine.progress.value.state)
            assertEquals(ManeuverType.ARRIVE, engine.progress.value.maneuverType)
            assertEquals(0, engine.progress.value.remainingDistanceMeters)
            engine.stopNavigation()
            assertEquals(SessionState.IDLE, engine.progress.value.state)
        }
    }

    @Test
    fun midSegmentPointRemainsOnRouteNotOffRoute() = runTest {
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        val midSegmentFix = ReplayNavigationEngine.sampleFixes(RiderProfile.MOTORCYCLE)[1]
        assertTrue(ReplayNavigationEngine.distanceToPolylineMeters(midSegmentFix.point, route.geometry) < 1.0)

        val engine = ReplayNavigationEngine(
            locationProvider = ReplayLocationProvider(listOf(midSegmentFix), emitDelayMs = 0L),
            scope = this,
        )
        engine.startNavigation(route)
        advanceUntilIdle()
        assertEquals(SessionState.NAVIGATING, engine.progress.value.state)
        assertEquals("Anna Salai", engine.progress.value.roadName)
        engine.stopNavigation()
    }

    @Test
    fun replayEngineFlagsOffRouteAndGpsUnavailable() = runTest {
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        val offRouteFix = LocationFix(
            point = GeoPoint(13.0650, 80.2650),
            horizontalAccuracyMeters = 8.0,
            speedMetersPerSecond = 10.0,
            bearingDegrees = 45.0,
            timestampEpochMs = 1_000L,
        )
        val engine = ReplayNavigationEngine(
            locationProvider = ReplayLocationProvider(listOf(offRouteFix), emitDelayMs = 0L),
            scope = this,
        )
        engine.startNavigation(route)
        advanceUntilIdle()
        assertEquals(SessionState.OFF_ROUTE, engine.progress.value.state)
        assertTrue(engine.progress.value.isOffRoute)
        engine.stopNavigation()

        val poorGpsFix = LocationFix(
            point = GeoPoint(13.0580, 80.2540),
            horizontalAccuracyMeters = 120.0,
            speedMetersPerSecond = 0.0,
            bearingDegrees = null,
            timestampEpochMs = 2_000L,
        )
        val gpsEngine = ReplayNavigationEngine(
            locationProvider = ReplayLocationProvider(listOf(poorGpsFix), emitDelayMs = 0L),
            scope = this,
        )
        gpsEngine.startNavigation(route)
        advanceUntilIdle()
        assertEquals(SessionState.GPS_UNAVAILABLE, gpsEngine.progress.value.state)
        gpsEngine.stopNavigation()
    }
}
