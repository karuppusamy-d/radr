package com.radr.app.navigation

import com.radr.app.data.navigation.ReplayLocationProvider
import com.radr.app.data.navigation.ReplayNavigationEngine
import com.radr.app.map.OfflineMapStyleBuilder
import com.radr.app.sidecar.PhoneSidecarTransport
import com.radr.core.protocol.CommandAckPayload
import com.radr.core.protocol.CommandType
import com.radr.core.protocol.HapticCueStage
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.RouteMetadataPayload
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.SessionStatePayload
import com.radr.core.protocol.SettingsPayload
import com.radr.core.protocol.SidecarConstants
import com.radr.core.protocol.SyncSnapshotPayload
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.WatchCommandPayload
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class NavigationSessionCoordinatorTest {

    private class FakePhoneSidecarTransport : PhoneSidecarTransport {
        val commandStream = MutableSharedFlow<WatchCommandPayload>(extraBufferCapacity = 16)
        override val incomingCommands: Flow<WatchCommandPayload> = commandStream

        val routes = mutableListOf<RouteMetadataPayload>()
        val sessions = mutableListOf<SessionStatePayload>()
        val snapshots = mutableListOf<NavTickPayload>()
        val settings = mutableListOf<SettingsPayload>()
        val ticks = mutableListOf<NavTickPayload>()
        val acks = mutableListOf<CommandAckPayload>()
        val syncs = mutableListOf<SyncSnapshotPayload>()

        override suspend fun putRoute(payload: RouteMetadataPayload) { routes.add(payload) }
        override suspend fun putSession(payload: SessionStatePayload) { sessions.add(payload) }
        override suspend fun putNavSnapshot(payload: NavTickPayload) { snapshots.add(payload) }
        override suspend fun putSettings(payload: SettingsPayload) { settings.add(payload) }
        override suspend fun sendNavTick(payload: NavTickPayload) { ticks.add(payload) }
        override suspend fun sendCommandAck(payload: CommandAckPayload) { acks.add(payload) }
        override suspend fun sendSyncSnapshot(payload: SyncSnapshotPayload) { syncs.add(payload) }
    }

    @Test
    fun emitsHeartbeatsAndOnlyWritesNavSnapshotOnManeuverOrStateChanges() = runTest {
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        // Single fix keeps navigation active on maneuver m-01 so we can observe the 2.5s heartbeat.
        val provider = ReplayLocationProvider(
            fixes = listOf(ReplayNavigationEngine.sampleFixes(RiderProfile.MOTORCYCLE).first()),
            emitDelayMs = 0L,
        )
        val engine = ReplayNavigationEngine(locationProvider = provider, scope = this)
        val transport = FakePhoneSidecarTransport()
        val coordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = this,
            nowEpochMs = { 50_000L },
            sessionIdGenerator = { "sid-1" },
        )

        coordinator.startSession(route)
        runCurrent()

        assertEquals(1, transport.routes.size)
        assertEquals(1, transport.snapshots.size)
        assertEquals(1, transport.ticks.size)

        // Advance past two heartbeat intervals; live ticks increase without churning DataClient snapshots.
        advanceTimeBy(SidecarConstants.HEARTBEAT_INTERVAL_MS * 2 + 100L)
        runCurrent()

        assertTrue("Expected heartbeat ticks >= 3, got ${transport.ticks.size}", transport.ticks.size >= 3)
        assertEquals(1, transport.snapshots.size)
        assertEquals(HapticCueStage.NONE, transport.ticks.last().hapticCue)
        assertTrue(transport.ticks.last().sequenceNumber > transport.ticks.first().sequenceNumber)

        coordinator.shutdown()
        runCurrent()
        assertEquals(SessionState.IDLE, transport.sessions.last().state)
    }

    @Test
    fun handlesIdempotentWatchCommandsAndRejectsMismatchedStop() = runTest {
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.BICYCLE)
        val provider = ReplayLocationProvider(
            fixes = listOf(ReplayNavigationEngine.sampleFixes(RiderProfile.BICYCLE).first()),
            emitDelayMs = 0L,
        )
        val engine = ReplayNavigationEngine(locationProvider = provider, scope = this)
        val transport = FakePhoneSidecarTransport()
        val themesApplied = mutableListOf<ThemeId>()
        var stopCalled = 0

        val coordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = this,
            nowEpochMs = { 60_000L },
            sessionIdGenerator = { "sid-active" },
            onThemeChanged = { themesApplied.add(it) },
            onStopRequested = { stopCalled += 1 },
        )
        coordinator.startCommandListener()
        coordinator.startSession(route)
        runCurrent()

        val themeCmd = WatchCommandPayload(
            commandId = "cmd-theme-1",
            type = CommandType.SET_THEME,
            themeId = ThemeId.RACE_TRACK,
            timestampMs = 60_100L,
        )
        transport.commandStream.emit(themeCmd)
        transport.commandStream.emit(themeCmd) // duplicate must be deduplicated
        runCurrent()

        assertEquals(listOf(ThemeId.RACE_TRACK), themesApplied)
        assertEquals(2, transport.acks.size)
        assertEquals("duplicate_ignored", transport.acks[1].reason)

        // Mismatched STOP_NAV must be rejected.
        transport.commandStream.emit(
            WatchCommandPayload(
                commandId = "cmd-stop-wrong",
                type = CommandType.STOP_NAV,
                sessionId = "sid-stale",
                timestampMs = 60_200L,
            )
        )
        runCurrent()
        assertFalse(transport.acks.last().accepted)
        assertEquals(0, stopCalled)

        // REQUEST_SYNC returns authoritative snapshot.
        transport.commandStream.emit(
            WatchCommandPayload(
                commandId = "cmd-sync",
                type = CommandType.REQUEST_SYNC,
                timestampMs = 60_250L,
            )
        )
        runCurrent()
        assertEquals(1, transport.syncs.size)
        assertEquals("sid-active", transport.syncs.first().session.sessionId)

        // Matching STOP_NAV stops active session cleanly.
        transport.commandStream.emit(
            WatchCommandPayload(
                commandId = "cmd-stop-ok",
                type = CommandType.STOP_NAV,
                sessionId = "sid-active",
                timestampMs = 60_300L,
            )
        )
        runCurrent()
        assertTrue(transport.acks.last().accepted)
        assertEquals(1, stopCalled)

        coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun offlineStyleBuilderProducesZeroNetworkUrlsAndProperPmtilesUri() {
        val sampleFile = File("/data/user/0/com.radr.app/files/maps/bengaluru.pmtiles")
        val json = OfflineMapStyleBuilder.buildStyleJson(
            pmtilesFile = sampleFile,
            themeId = ThemeId.VECTOR,
        )
        assertTrue(json.contains("pmtiles://file:///data/user/0/com.radr.app/files/maps/bengaluru.pmtiles"))
        assertTrue(json.contains("#000000"))
        assertTrue(json.contains("#00F0FF"))
        assertTrue(json.contains(OfflineMapStyleBuilder.OSM_ATTRIBUTION))
        assertFalse(json.contains("http://"))
        assertFalse(json.contains("https://"))
    }
}
