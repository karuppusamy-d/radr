package com.radr.app.navigation

import com.radr.app.data.map.corridor.CorridorSource
import com.radr.app.data.navigation.ReplayNavigationEngine
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.NavigationEngine
import com.radr.app.domain.navigation.NavigationProgress
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.sidecar.PhoneSidecarTransport
import com.radr.core.protocol.CommandAckPayload
import com.radr.core.protocol.CommandType
import com.radr.core.protocol.CorridorPayload
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.RouteMetadataPayload
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.SessionStatePayload
import com.radr.core.protocol.SettingsPayload
import com.radr.core.protocol.SidecarPolyline
import com.radr.core.protocol.SyncSnapshotPayload
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.ThemeTokensPayload
import com.radr.core.protocol.WatchCommandPayload
import com.radr.core.protocol.WatchHudStyle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.abs

@OptIn(ExperimentalCoroutinesApi::class)
class CoordinatorHudExtensionsTest {

    private class FakeEngine : NavigationEngine {
        val state = MutableStateFlow(NavigationProgress())
        override val progress: StateFlow<NavigationProgress> = state
        override fun startNavigation(route: NavigationRoute) = Unit
        override fun stopNavigation() {
            state.value = NavigationProgress()
        }
    }

    private class FakeTransport : PhoneSidecarTransport {
        val commandStream = MutableSharedFlow<WatchCommandPayload>(extraBufferCapacity = 16)
        override val incomingCommands: Flow<WatchCommandPayload> = commandStream
        val routes = mutableListOf<RouteMetadataPayload>()
        val ticks = mutableListOf<NavTickPayload>()
        val acks = mutableListOf<CommandAckPayload>()
        val syncs = mutableListOf<SyncSnapshotPayload>()
        val corridors = mutableListOf<CorridorPayload>()

        override suspend fun putRoute(payload: RouteMetadataPayload) { routes.add(payload) }
        override suspend fun putSession(payload: SessionStatePayload) = Unit
        override suspend fun putNavSnapshot(payload: NavTickPayload) = Unit
        override suspend fun putSettings(payload: SettingsPayload) = Unit
        override suspend fun sendNavTick(payload: NavTickPayload) { ticks.add(payload) }
        override suspend fun sendCommandAck(payload: CommandAckPayload) { acks.add(payload) }
        override suspend fun sendSyncSnapshot(payload: SyncSnapshotPayload) { syncs.add(payload) }
        override suspend fun putCorridor(payload: CorridorPayload) { corridors.add(payload) }
    }

    private class CountingCorridorSource : CorridorSource {
        val centers = mutableListOf<GeoPoint>()
        override fun corridorAround(sessionId: String, sequence: Long, center: GeoPoint, nowEpochMs: Long, radiusMeters: Int): CorridorPayload {
            centers += center
            return CorridorPayload(
                sessionId = sessionId,
                corridorSequence = sequence,
                originLatitude = center.latitude,
                originLongitude = center.longitude,
                timestampMs = nowEpochMs,
            )
        }
    }

    private class Harness(scope: TestScope) {
        val engine = FakeEngine()
        val transport = FakeTransport()
        val corridor = CountingCorridorSource()
        val themeKeys = mutableListOf<String>()
        val hudStyles = mutableListOf<WatchHudStyle>()
        val tokens = ThemeCatalog.DEFAULT.let { ThemeTokensPayload(activeThemeKey = it.id, activeTokens = it, themes = ThemeCatalog.BUILT_IN, timestampMs = 1L) }
        val coordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = scope,
            nowEpochMs = { 70_000L },
            sessionIdGenerator = { "sid-hud" },
            onThemeKeyRequested = { themeKeys += it },
            onHudStyleChanged = { hudStyles += it },
            themeTokens = { tokens },
            corridorSource = corridor,
            corridorContext = EmptyCoroutineContext,
        )
    }

    private fun navigatingAt(point: GeoPoint, heading: Double = 90.4) = NavigationProgress(
        state = SessionState.NAVIGATING,
        maneuverId = "m-01",
        distanceToManeuverMeters = 120,
        riderLocation = point,
        headingDegrees = heading,
        legDistanceMeters = 270,
    )

    @Test
    fun reroutePublishesTheNextRevisionForTheSameSession() = runTest {
        val h = Harness(this)
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        h.coordinator.startSession(route)
        runCurrent()
        val detour = route.copy(routeId = "detour", geometry = route.geometry.reversed())
        assertEquals(2, h.coordinator.replaceRoute(detour))
        h.engine.state.value = navigatingAt(GeoPoint(13.0590, 80.2540))
        runCurrent()

        assertEquals(listOf(1, 2), h.transport.routes.map { it.routeRevision })
        assertEquals(listOf("sid-hud", "sid-hud"), h.transport.routes.map { it.sessionId })
        assertEquals("detour", h.transport.routes.last().routeId)
        assertEquals(2, h.transport.ticks.last().routeRevision)
        h.coordinator.shutdown()
    }

    @Test
    fun routeAndTicksCarryPolylineAndQuantizedPose() = runTest {
        val h = Harness(this)
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        h.coordinator.startSession(route)
        h.engine.state.value = navigatingAt(GeoPoint(13.058012345678, 80.254098765432), heading = 359.7)
        runCurrent()

        val encoded = h.transport.routes.single().encodedPolyline
        assertNotNull(encoded)
        val decoded = SidecarPolyline.decodeCoordinates(encoded!!)
        assertEquals(route.geometry.size, decoded.size)
        decoded.zip(route.geometry).forEach { (d, g) ->
            assertTrue(abs(d.latitude - g.latitude) < 1e-5 && abs(d.longitude - g.longitude) < 1e-5)
        }

        val tick = h.transport.ticks.last()
        assertEquals(13.058012, tick.latitude!!, 1e-9)
        assertEquals(80.254099, tick.longitude!!, 1e-9)
        assertEquals(0, tick.headingDeg)
        assertEquals(270, tick.legDistanceMeters)
        h.coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun corridorRefreshesOnlyAfterRiderMovesPastRefreshDistance() = runTest {
        val h = Harness(this)
        h.coordinator.startCommandListener()
        h.coordinator.startSession(ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE))
        val origin = GeoPoint(13.0580, 80.2540)
        h.engine.state.value = navigatingAt(origin)
        runCurrent()
        assertEquals(1, h.transport.corridors.size)

        // About 110 m north: still inside the current corridor.
        h.engine.state.value = navigatingAt(GeoPoint(13.0590, 80.2540))
        runCurrent()
        assertEquals(1, h.transport.corridors.size)

        // About 330 m north: past the 250 m refresh distance.
        h.engine.state.value = navigatingAt(GeoPoint(13.0610, 80.2540))
        runCurrent()
        assertEquals(2, h.transport.corridors.size)
        assertEquals(2L, h.transport.corridors.last().corridorSequence)

        h.transport.commandStream.emit(WatchCommandPayload(commandId = "sync-1", type = CommandType.REQUEST_SYNC, timestampMs = 2L))
        runCurrent()
        val sync = h.transport.syncs.last()
        assertEquals(2L, sync.corridor?.corridorSequence)
        assertEquals(ThemeCatalog.DEFAULT.id, sync.themeTokens?.activeThemeKey)
        h.coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun hudStyleAndThemeKeyCommandsValidateInput() = runTest {
        val h = Harness(this)
        h.coordinator.startCommandListener()
        h.coordinator.startSession(ReplayNavigationEngine.sampleRoute(RiderProfile.BICYCLE))
        runCurrent()

        h.transport.commandStream.emit(WatchCommandPayload(commandId = "hud-ok", type = CommandType.SET_HUD_STYLE, hudStyle = WatchHudStyle.TURN_ONLY, timestampMs = 1L))
        h.transport.commandStream.emit(WatchCommandPayload(commandId = "hud-missing", type = CommandType.SET_HUD_STYLE, timestampMs = 2L))
        val builtInKey = ThemeCatalog.BUILT_IN.last().id
        h.transport.commandStream.emit(WatchCommandPayload(commandId = "theme-key", type = CommandType.SET_THEME, themeKey = builtInKey, timestampMs = 3L))
        h.transport.commandStream.emit(WatchCommandPayload(commandId = "theme-bad", type = CommandType.SET_THEME, themeKey = "CUSTOM_ghost", themeId = ThemeId.CUSTOM, timestampMs = 4L))
        runCurrent()

        assertEquals(listOf(WatchHudStyle.TURN_ONLY), h.hudStyles)
        assertEquals(listOf(builtInKey), h.themeKeys)
        val byId = h.transport.acks.associateBy { it.commandId }
        assertTrue(byId.getValue("hud-ok").accepted)
        assertFalse(byId.getValue("hud-missing").accepted)
        assertEquals("invalid_hud_style", byId.getValue("hud-missing").reason)
        assertTrue(byId.getValue("theme-key").accepted)
        assertFalse(byId.getValue("theme-bad").accepted)
        assertEquals("invalid_theme", byId.getValue("theme-bad").reason)
        h.coordinator.shutdown()
        runCurrent()
    }
}
