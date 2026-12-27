package net.techbuz.ridehud.navigation

import net.techbuz.ridehud.data.map.corridor.CorridorSource
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.NavigationEngine
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.data.settings.ThemeStudioReducer
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.sidecar.PhoneSidecarTransport
import net.techbuz.ridehud.sidecar.SidecarStatePublisher
import net.techbuz.ridehud.core.protocol.CommandAckPayload
import net.techbuz.ridehud.core.protocol.CommandType
import net.techbuz.ridehud.core.protocol.CorridorPayload
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.RouteMetadataPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SessionStatePayload
import net.techbuz.ridehud.core.protocol.SettingsPayload
import net.techbuz.ridehud.core.protocol.SidecarPolyline
import net.techbuz.ridehud.core.protocol.SyncSnapshotPayload
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.ThemeTokensPayload
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchCommandPayload
import net.techbuz.ridehud.core.protocol.WatchHudStyle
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

        val settingsPuts = mutableListOf<SettingsPayload>()

        override suspend fun putRoute(payload: RouteMetadataPayload) { routes.add(payload) }
        override suspend fun putSession(payload: SessionStatePayload) = Unit
        override suspend fun putNavSnapshot(payload: NavTickPayload) = Unit
        override suspend fun putSettings(payload: SettingsPayload) { settingsPuts.add(payload) }
        val themePuts = mutableListOf<ThemeTokensPayload>()
        var losesThemes = false
        override suspend fun putThemeTokens(payload: ThemeTokensPayload) { if (losesThemes) error("not sent") else themePuts.add(payload) }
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
        val prefsUpdates = mutableListOf<WatchPrefsUpdate>()
        val tokens = ThemeCatalog.DEFAULT.let { ThemeTokensPayload(activeThemeKey = it.id, activeTokens = it, themes = ThemeCatalog.BUILT_IN, timestampMs = 1L) }
        val coordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = scope,
            nowEpochMs = { 70_000L },
            sessionIdGenerator = { "sid-hud" },
            onThemeKeyRequested = { themeKeys += it },
            onHudStyleChanged = { hudStyles += it; true },
            onPrefsChanged = { prefsUpdates += it; true },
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

    @Test
    fun setPrefsCommandAndFreeRoamSessionStreamPoseAndCorridor() = runTest {
        val h = Harness(this)
        val fixes = MutableSharedFlow<LocationFix>(extraBufferCapacity = 4)
        h.coordinator.startCommandListener()
        h.coordinator.startFreeRoamSession(locationFixes = fixes, riderProfile = RiderProfile.MOTORCYCLE)
        runCurrent()
        fixes.emit(
            LocationFix(
                point = GeoPoint(13.0580, 80.2540),
                horizontalAccuracyMeters = 5.0,
                speedMetersPerSecond = 10.0,
                bearingDegrees = 180.0,
                timestampEpochMs = 70_000L,
            ),
        )
        runCurrent()

        val tick = h.transport.ticks.last()
        assertEquals(SessionState.FREE_ROAM, tick.state)
        assertEquals(36, tick.speedKmh)
        assertEquals(180, tick.headingDeg)
        assertEquals(1, h.transport.corridors.size)

        h.transport.commandStream.emit(
            WatchCommandPayload(
                commandId = "prefs-ok",
                type = CommandType.SET_PREFS,
                unitSystem = UnitSystem.IMPERIAL,
                hapticsEnabled = false,
                freeRoamMap = false,
                timestampMs = 5L,
            ),
        )
        h.transport.commandStream.emit(
            WatchCommandPayload(
                commandId = "prefs-empty",
                type = CommandType.SET_PREFS,
                timestampMs = 6L,
            ),
        )
        runCurrent()

        assertEquals(1, h.prefsUpdates.size)
        assertEquals(UnitSystem.IMPERIAL, h.prefsUpdates.single().unitSystem)
        assertEquals(false, h.prefsUpdates.single().hapticsEnabled)
        assertEquals(false, h.prefsUpdates.single().freeRoamMap)
        val byId = h.transport.acks.associateBy { it.commandId }
        assertTrue(byId.getValue("prefs-ok").accepted)
        assertFalse(byId.getValue("prefs-empty").accepted)
        assertEquals("empty_prefs", byId.getValue("prefs-empty").reason)
        h.coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun failedPersistenceRejectsActiveAndIdleWatchCommandsAndReconcilesSettings() = runTest {
        val engine = FakeEngine()
        val transport = FakeTransport()
        val coordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = this,
            nowEpochMs = { 70_000L },
            sessionIdGenerator = { "sid-fail" },
            onHudStyleChanged = { throw IllegalStateException("disk full") },
            onPrefsChanged = { false },
            corridorContext = EmptyCoroutineContext,
        )
        coordinator.startCommandListener()
        coordinator.startSession(ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE))
        runCurrent()

        transport.commandStream.emit(WatchCommandPayload(commandId = "hud-fail", type = CommandType.SET_HUD_STYLE, hudStyle = WatchHudStyle.TURN_ONLY, timestampMs = 1L))
        transport.commandStream.emit(WatchCommandPayload(commandId = "prefs-fail", type = CommandType.SET_PREFS, unitSystem = UnitSystem.IMPERIAL, hapticsEnabled = false, timestampMs = 2L))
        runCurrent()

        val activeAcks = transport.acks.associateBy { it.commandId }
        assertFalse(activeAcks.getValue("hud-fail").accepted)
        assertEquals("persist_failed", activeAcks.getValue("hud-fail").reason)
        assertFalse(activeAcks.getValue("prefs-fail").accepted)
        assertEquals("persist_failed", activeAcks.getValue("prefs-fail").reason)
        coordinator.shutdown()
        runCurrent()

        val idleTransport = FakeTransport()
        val settingsFlow = MutableStateFlow(RideHudSettings(watchFreeRoamMap = false))
        val studioFlow = MutableStateFlow(ThemeStudioState())
        val publisher = SidecarStatePublisher(
            settings = settingsFlow,
            themeStudio = studioFlow,
            transport = { idleTransport },
            scope = this,
            now = { 80_000L },
            debounceMs = 0L,
            isActiveSessionRunning = { false },
            onWatchHudStyleSelected = { throw IllegalStateException("write error") },
            onWatchPrefsUpdated = { "open_phone_for_free_roam" },
        )
        publisher.start()
        runCurrent()
        val beforePuts = idleTransport.settingsPuts.size

        idleTransport.commandStream.emit(WatchCommandPayload(commandId = "idle-hud", type = CommandType.SET_HUD_STYLE, hudStyle = WatchHudStyle.CHASE_RADAR_2D, timestampMs = 3L))
        idleTransport.commandStream.emit(WatchCommandPayload(commandId = "idle-roam", type = CommandType.SET_PREFS, freeRoamMap = true, timestampMs = 4L))
        runCurrent()

        val idleAcks = idleTransport.acks.associateBy { it.commandId }
        assertFalse(idleAcks.getValue("idle-hud").accepted)
        assertEquals("persist_failed", idleAcks.getValue("idle-hud").reason)
        assertFalse(idleAcks.getValue("idle-roam").accepted)
        assertEquals("open_phone_for_free_roam", idleAcks.getValue("idle-roam").reason)
        assertTrue("Authoritative settings should be republished on rejection", idleTransport.settingsPuts.size > beforePuts)
        assertFalse(idleTransport.settingsPuts.last().freeRoamMap)
        publisher.stop()
        runCurrent()
    }

    @Test
    fun freeRoamDisableSendsAckBeforeShutdownAndIdleRejectReconcilesBeforeDebounce() = runTest {
        val engine = FakeEngine()
        var ackDelivered = false
        val transport = object : PhoneSidecarTransport {
            val commandStream = MutableSharedFlow<WatchCommandPayload>(extraBufferCapacity = 8)
            override val incomingCommands: Flow<WatchCommandPayload> = commandStream
            val acks = mutableListOf<CommandAckPayload>()
            val settingsPuts = mutableListOf<SettingsPayload>()
            override suspend fun putRoute(payload: RouteMetadataPayload) = Unit
            override suspend fun putSession(payload: SessionStatePayload) = Unit
            override suspend fun putNavSnapshot(payload: NavTickPayload) = Unit
            override suspend fun putSettings(payload: SettingsPayload) { settingsPuts += payload }
            override suspend fun sendNavTick(payload: NavTickPayload) = Unit
            override suspend fun sendCommandAck(payload: CommandAckPayload) {
                kotlinx.coroutines.yield()
                ackDelivered = true
                acks += payload
            }
            override suspend fun sendSyncSnapshot(payload: SyncSnapshotPayload) = Unit
        }
        lateinit var coordinator: NavigationSessionCoordinator
        coordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = this,
            nowEpochMs = { 90_000L },
            sessionIdGenerator = { "sid-roam-stop" },
            onPrefsChanged = { true },
            onPrefsApplied = { update ->
                if (update.freeRoamMap == false) coordinator.shutdown()
            },
            corridorContext = EmptyCoroutineContext,
        )
        coordinator.startCommandListener()
        coordinator.startFreeRoamSession(locationFixes = MutableSharedFlow(), riderProfile = RiderProfile.MOTORCYCLE)
        runCurrent()

        transport.commandStream.emit(WatchCommandPayload(commandId = "stop-roam", type = CommandType.SET_PREFS, freeRoamMap = false, timestampMs = 1L))
        runCurrent()

        assertTrue("CommandAck must complete before coordinator shutdown cancels commandJob", ackDelivered)
        assertEquals(true, transport.acks.single().accepted)

        // Idle rejection before the debounce window elapses must still publish live settings directly.
        val idleTransport = FakeTransport()
        val settingsFlow = MutableStateFlow(RideHudSettings(unitSystem = UnitSystem.IMPERIAL, watchFreeRoamMap = false))
        val studioFlow = MutableStateFlow(ThemeStudioState())
        val publisher = SidecarStatePublisher(
            settings = settingsFlow,
            themeStudio = studioFlow,
            transport = { idleTransport },
            scope = this,
            now = { 95_000L },
            debounceMs = 5_000L,
            isActiveSessionRunning = { false },
            onWatchPrefsUpdated = { "open_phone_for_free_roam" },
        )
        publisher.start()
        runCurrent()
        // Do not advance past debounceMs; latestSettings is still null here.
        idleTransport.commandStream.emit(WatchCommandPayload(commandId = "pre-debounce", type = CommandType.SET_PREFS, freeRoamMap = true, timestampMs = 2L))
        runCurrent()

        assertEquals(1, idleTransport.settingsPuts.size)
        assertEquals(UnitSystem.IMPERIAL, idleTransport.settingsPuts.single().unitSystem)
        assertFalse(idleTransport.settingsPuts.single().freeRoamMap)
        publisher.stop()
        runCurrent()
    }

    @Test
    fun aWatchThatAsksAgainGetsAThemeThatWasNotDelivered() = runTest {
        val transport = FakeTransport()
        val studio = MutableStateFlow(ThemeStudioState())
        val publisher = SidecarStatePublisher(
            settings = MutableStateFlow(RideHudSettings()),
            themeStudio = studio,
            transport = { transport },
            scope = this,
            debounceMs = 0L,
            onWatchThemeSelected = { key ->
                studio.value = ThemeStudioReducer.select(studio.value, key)!!
                true
            },
        )
        publisher.start()
        runCurrent()
        transport.losesThemes = true
        transport.commandStream.emit(WatchCommandPayload(commandId = "one", type = CommandType.SET_THEME, themeKey = ThemeId.VOLTAGE.name, timestampMs = 1L))
        runCurrent()
        transport.losesThemes = false
        transport.commandStream.emit(WatchCommandPayload(commandId = "two", type = CommandType.SET_THEME, themeKey = ThemeId.VOLTAGE.name, timestampMs = 2L))
        runCurrent()
        assertEquals(ThemeId.VOLTAGE.name, transport.themePuts.last().activeThemeKey)
        publisher.stop()
    }
}
