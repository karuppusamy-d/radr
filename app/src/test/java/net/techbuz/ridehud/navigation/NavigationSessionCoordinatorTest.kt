package net.techbuz.ridehud.navigation

import net.techbuz.ridehud.data.navigation.ReplayLocationProvider
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.NavigationEngine
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.map.OfflineMapStyleBuilder
import net.techbuz.ridehud.sidecar.PhoneSidecarTransport
import net.techbuz.ridehud.core.protocol.CommandAckPayload
import net.techbuz.ridehud.core.protocol.CommandType
import net.techbuz.ridehud.core.protocol.HapticCueStage
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.RouteMetadataPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SessionStatePayload
import net.techbuz.ridehud.core.protocol.SettingsPayload
import net.techbuz.ridehud.core.protocol.SidecarConstants
import net.techbuz.ridehud.core.protocol.SyncSnapshotPayload
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchCommandPayload
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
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
            themeId = ThemeId.PIT_LANE,
            timestampMs = 60_100L,
        )
        transport.commandStream.emit(themeCmd)
        transport.commandStream.emit(themeCmd) // duplicate must be deduplicated
        runCurrent()

        assertEquals(listOf(ThemeId.PIT_LANE), themesApplied)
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
    fun offlineStyleBuilderUsesProperPmtilesUriAndNoRemoteHost() {
        val sampleFile = File("/data/user/0/net.techbuz.ridehud/files/maps/bengaluru.pmtiles")
        val json = OfflineMapStyleBuilder.buildStyleJson(
            pmtilesFile = sampleFile,
            themeId = ThemeId.WIREFRAME,
        )
        assertTrue(json.contains("pmtiles://file:///data/user/0/net.techbuz.ridehud/files/maps/bengaluru.pmtiles"))
        assertTrue(json.contains("#000000"))
        assertTrue(json.contains("#00F0FF"))
        assertTrue(json.contains(OfflineMapStyleBuilder.OSM_ATTRIBUTION))
        assertFalse(json.contains("http://"))
        assertFalse(json.replace("https://tiles.ridehud.invalid/", "").contains("https://"))
    }

    @Test
    fun emitsPreFixHeartbeatWithoutOverwritingLatestTickAndNotifiesDispatcher() = runTest {
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        val noFixProvider = object : net.techbuz.ridehud.domain.navigation.LocationProvider {
            override suspend fun lastKnownLocation() = null
            override fun locationUpdates(intervalMs: Long) = emptyFlow<net.techbuz.ridehud.domain.navigation.LocationFix>()
        }
        val engine = ReplayNavigationEngine(locationProvider = noFixProvider, scope = this)
        val transport = FakePhoneSidecarTransport()
        var dispatchedCount = 0
        val coordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = this,
            nowEpochMs = { 70_000L },
            sessionIdGenerator = { "sid-wait" },
            onTickDispatched = { dispatchedCount += 1 },
        )

        coordinator.startSession(route)
        runCurrent()
        assertEquals(0, transport.ticks.size)
        assertEquals(null, coordinator.latestTick.value)

        advanceTimeBy(SidecarConstants.HEARTBEAT_INTERVAL_MS + 100L)
        runCurrent()

        assertEquals(1, transport.ticks.size)
        assertEquals(SessionState.NAVIGATING, transport.ticks.single().state)
        assertEquals(HapticCueStage.NONE, transport.ticks.single().hapticCue)
        assertEquals(null, coordinator.latestTick.value)
        assertEquals(1, dispatchedCount)

        coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun keepsSequenceNumbersStrictlyMonotonicAcrossProgressAndHeartbeats() = runTest {
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        val provider = ReplayLocationProvider(
            fixes = ReplayNavigationEngine.sampleFixes(RiderProfile.MOTORCYCLE).take(4),
            emitDelayMs = SidecarConstants.HEARTBEAT_INTERVAL_MS,
        )
        val engine = ReplayNavigationEngine(locationProvider = provider, scope = this)
        val transport = FakePhoneSidecarTransport()
        var dispatchedCount = 0
        val coordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = this,
            nowEpochMs = { 80_000L },
            sessionIdGenerator = { "sid-mono" },
            onTickDispatched = { dispatchedCount += 1 },
        )

        coordinator.startSession(route)
        advanceTimeBy(SidecarConstants.HEARTBEAT_INTERVAL_MS * 4 + 200L)
        runCurrent()

        val seqs = transport.ticks.map { it.sequenceNumber }
        assertTrue("Expected at least 4 ticks, got ${seqs.size}", seqs.size >= 4)
        assertEquals(seqs.sorted(), seqs)
        assertEquals(seqs.size, seqs.distinct().size)
        assertEquals(seqs.size, dispatchedCount)

        coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun suspendedArrivalOrPreArrivalSendNeverDispatchesActiveWakeLockCallback() = runTest {
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        val fixes = MutableSharedFlow<net.techbuz.ridehud.domain.navigation.LocationFix>(extraBufferCapacity = 4)
        val provider = object : net.techbuz.ridehud.domain.navigation.LocationProvider {
            override suspend fun lastKnownLocation() = null
            override fun locationUpdates(intervalMs: Long) = fixes
        }
        val engine = ReplayNavigationEngine(locationProvider = provider, scope = this)
        val firstGate = CompletableDeferred<Unit>()
        val arrivedGate = CompletableDeferred<Unit>()
        val transport = object : PhoneSidecarTransport {
            override val incomingCommands: Flow<WatchCommandPayload> = emptyFlow()
            override suspend fun putRoute(payload: RouteMetadataPayload) {}
            override suspend fun putSession(payload: SessionStatePayload) {}
            override suspend fun putNavSnapshot(payload: NavTickPayload) {}
            override suspend fun putSettings(payload: SettingsPayload) {}
            override suspend fun sendCommandAck(payload: CommandAckPayload) {}
            override suspend fun sendSyncSnapshot(payload: SyncSnapshotPayload) {}
            override suspend fun sendNavTick(payload: NavTickPayload) {
                if (payload.state == SessionState.ARRIVED) arrivedGate.await() else firstGate.await()
            }
        }
        var dispatched = 0
        val coordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = this,
            nowEpochMs = { 90_000L },
            sessionIdGenerator = { "sid-arrive" },
            onTickDispatched = { dispatched += 1 },
        )
        coordinator.startSession(route)
        runCurrent()

        val allFixes = ReplayNavigationEngine.sampleFixes(RiderProfile.MOTORCYCLE)
        // Suspended ARRIVED send: service sees ARRIVED immediately, and completing send must not re-fire active callback.
        fixes.emit(allFixes.last())
        runCurrent()
        assertEquals(SessionState.ARRIVED, coordinator.latestTick.value?.state)
        arrivedGate.complete(Unit)
        runCurrent()
        assertEquals(0, dispatched)

        // Pre-stop navigating send suspended when stopSession() runs: completing send must not fire active callback.
        coordinator.startSession(route)
        runCurrent()
        fixes.emit(allFixes.first())
        runCurrent()
        assertEquals(SessionState.NAVIGATING, coordinator.latestTick.value?.state)
        coordinator.stopSession()
        assertEquals(SessionState.IDLE, coordinator.latestTick.value?.state)
        firstGate.complete(Unit)
        runCurrent()
        assertEquals(0, dispatched)

        coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun stopUpdatesLatestTickSynchronouslyAndDoesNotClobberImmediateRestart() = runTest {
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        val provider = ReplayLocationProvider(
            fixes = listOf(ReplayNavigationEngine.sampleFixes(RiderProfile.MOTORCYCLE).first()),
            emitDelayMs = 0L,
        )
        val engine = ReplayNavigationEngine(locationProvider = provider, scope = this)
        val transport = FakePhoneSidecarTransport()
        var counter = 0
        val coordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = this,
            nowEpochMs = { 95_000L },
            sessionIdGenerator = { "sid-${++counter}" },
        )

        coordinator.startSession(route)
        runCurrent()
        assertEquals("sid-1", coordinator.latestTick.value?.sessionId)

        // Immediately after stopSession(), latestTick is already IDLE before launched IPC runs.
        coordinator.stopSession()
        assertEquals(SessionState.IDLE, coordinator.latestTick.value?.state)
        assertEquals("sid-1", coordinator.latestTick.value?.sessionId)

        // Immediate restart keeps sid-2 sequence numbering intact.
        coordinator.startSession(route)
        runCurrent()
        val sid2Ticks = transport.ticks.filter { it.sessionId == "sid-2" }
        assertTrue(sid2Ticks.isNotEmpty())
        assertEquals(1L, sid2Ticks.first().sequenceNumber)
        assertEquals("sid-2", coordinator.latestTick.value?.sessionId)

        // Restarting onto a no-fix provider after stop clears the prior IDLE tick and emits a pre-fix heartbeat.
        val noFixProvider = object : net.techbuz.ridehud.domain.navigation.LocationProvider {
            override suspend fun lastKnownLocation() = null
            override fun locationUpdates(intervalMs: Long) = emptyFlow<net.techbuz.ridehud.domain.navigation.LocationFix>()
        }
        val noFixCoordinator = NavigationSessionCoordinator(
            engine = ReplayNavigationEngine(locationProvider = noFixProvider, scope = this),
            transport = transport,
            scope = this,
            nowEpochMs = { 96_000L },
            sessionIdGenerator = { "sid-${++counter}" },
        )
        noFixCoordinator.startSession(route)
        runCurrent()
        assertEquals(null, noFixCoordinator.latestTick.value)
        noFixCoordinator.stopSession()
        assertEquals(SessionState.IDLE, noFixCoordinator.latestTick.value?.state)
        noFixCoordinator.startSession(route)
        assertEquals(null, noFixCoordinator.latestTick.value)
        advanceTimeBy(SidecarConstants.HEARTBEAT_INTERVAL_MS + 100L)
        runCurrent()
        val restartedTicks = transport.ticks.filter { it.sessionId == "sid-4" }
        assertEquals(1, restartedTicks.size)
        assertEquals(SessionState.NAVIGATING, restartedTicks.single().state)
        assertEquals(null, noFixCoordinator.latestTick.value)

        noFixCoordinator.shutdown()
        coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun suspendedHeartbeatCompletingAfterArrivalNeverDispatchesActiveWakeLockCallback() = runTest {
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        val fixes = MutableSharedFlow<net.techbuz.ridehud.domain.navigation.LocationFix>(extraBufferCapacity = 4)
        val provider = object : net.techbuz.ridehud.domain.navigation.LocationProvider {
            override suspend fun lastKnownLocation() = null
            override fun locationUpdates(intervalMs: Long) = fixes
        }
        val engine = ReplayNavigationEngine(locationProvider = provider, scope = this)
        val heartbeatGate = CompletableDeferred<Unit>()
        var heartbeatSuspended = false
        var heartbeatCompleted = false
        val sentTicks = mutableListOf<NavTickPayload>()
        val transport = object : PhoneSidecarTransport {
            override val incomingCommands: Flow<WatchCommandPayload> = emptyFlow()
            override suspend fun putRoute(payload: RouteMetadataPayload) {}
            override suspend fun putSession(payload: SessionStatePayload) {}
            override suspend fun putNavSnapshot(payload: NavTickPayload) {}
            override suspend fun putSettings(payload: SettingsPayload) {}
            override suspend fun sendCommandAck(payload: CommandAckPayload) {}
            override suspend fun sendSyncSnapshot(payload: SyncSnapshotPayload) {}
            override suspend fun sendNavTick(payload: NavTickPayload) {
                sentTicks.add(payload)
                if (payload.state == SessionState.NAVIGATING && payload.hapticCue == HapticCueStage.NONE && sentTicks.size == 2) {
                    heartbeatSuspended = true
                    heartbeatGate.await()
                    heartbeatCompleted = true
                }
            }
        }
        var dispatched = 0
        val coordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = this,
            nowEpochMs = { 97_000L },
            sessionIdGenerator = { "sid-hb-race" },
            onTickDispatched = { dispatched += 1 },
        )
        val allFixes = ReplayNavigationEngine.sampleFixes(RiderProfile.MOTORCYCLE)
        coordinator.startSession(route)
        runCurrent()

        fixes.emit(allFixes.first())
        runCurrent()
        assertEquals(1, dispatched)

        // Advance to trigger the heartbeat and suspend it in transit.
        advanceTimeBy(SidecarConstants.HEARTBEAT_INTERVAL_MS + 100L)
        runCurrent()
        assertTrue(heartbeatSuspended)

        // Arrival completes while the older navigating heartbeat is still in flight.
        fixes.emit(allFixes.last())
        runCurrent()
        assertEquals(SessionState.ARRIVED, coordinator.latestTick.value?.state)

        // Completing the older heartbeat must not re-fire the active wake-lock callback.
        heartbeatGate.complete(Unit)
        runCurrent()
        assertTrue(heartbeatCompleted)
        assertEquals(1, dispatched)

        coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun parkedRiderKeepsSeeingTheArrivalOnPhoneAndWatch() = runTest {
        val progress = MutableStateFlow(NavigationProgress())
        val engine = object : NavigationEngine {
            override val progress = progress
            override fun startNavigation(route: NavigationRoute) = Unit
            override fun stopNavigation() = Unit
        }
        val transport = FakePhoneSidecarTransport()
        val coordinator = NavigationSessionCoordinator(engine = engine, transport = transport, scope = this, sessionIdGenerator = { "sid" })
        coordinator.startSession(ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE))
        for (next in listOf(
            NavigationProgress(state = SessionState.ARRIVED, speedKmh = 20),
            NavigationProgress(state = SessionState.OFF_ROUTE, speedKmh = 4, remainingDistanceMeters = 60),
            NavigationProgress(state = SessionState.GPS_UNAVAILABLE),
        )) {
            progress.value = next
            runCurrent()
            assertEquals(SessionState.ARRIVED, transport.ticks.last().state)
            assertEquals(SessionState.ARRIVED, coordinator.latestTick.value?.state)
            assertEquals(next.speedKmh, coordinator.latestTick.value?.speedKmh)
            assertEquals(next.state == SessionState.ARRIVED, transport.ticks.last().hapticCue == HapticCueStage.ARRIVED)
        }
        progress.value = NavigationProgress(state = SessionState.NAVIGATING, speedKmh = 40, remainingDistanceMeters = 900)
        runCurrent()
        assertEquals(SessionState.NAVIGATING, transport.ticks.last().state)
        // The watch drops active ticks for a revision that has arrived.
        assertEquals(2, transport.ticks.last().routeRevision)
        assertEquals(2, transport.routes.last().routeRevision)
        assertEquals(2, transport.sessions.last().routeRevision)
        coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun positionsArrivingEverySecondAreNeverRepeated() = runTest {
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        val engine = ReplayNavigationEngine(ReplayLocationProvider(ReplayNavigationEngine.fixesAlongRoute(route), emitDelayMs = 1_000L), this)
        val transport = FakePhoneSidecarTransport()
        val coordinator = NavigationSessionCoordinator(engine = engine, transport = transport, scope = this, nowEpochMs = { currentTime })
        coordinator.startSession(route)
        advanceTimeBy(10_500L)
        runCurrent()

        // Sending an old position again makes the watch's distance jump back up.
        assertEquals(11, transport.ticks.size)
        assertEquals(11, transport.ticks.map { it.latitude to it.longitude }.distinct().size)
        coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun heartbeatsDoNotMakeAnOldFixLookNew() = runTest {
        var now = 1_000L
        val progress = MutableStateFlow(NavigationProgress(state = SessionState.NAVIGATING, speedKmh = 12))
        val engine = object : NavigationEngine {
            override val progress = progress
            override fun startNavigation(route: NavigationRoute) = Unit
            override fun stopNavigation() = Unit
        }
        val transport = FakePhoneSidecarTransport()
        val coordinator = NavigationSessionCoordinator(engine = engine, transport = transport, scope = this, nowEpochMs = { now }, sessionIdGenerator = { "sid" })
        coordinator.startSession(ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE))
        runCurrent()
        now = 60_000L
        advanceTimeBy(SidecarConstants.HEARTBEAT_INTERVAL_MS * 2 + 100L)
        assertEquals(60_000L, transport.ticks.last().timestampMs)
        assertEquals(1_000L, coordinator.lastFixEpochMs)
        coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun heartbeatsReportGpsLossOnceNoPositionHasComeForThirtySeconds() = runTest {
        var now = 1_000L
        val progress = MutableStateFlow(NavigationProgress(state = SessionState.NAVIGATING, speedKmh = 40, distanceToManeuverMeters = 100))
        val engine = object : NavigationEngine {
            override val progress = progress
            override fun startNavigation(route: NavigationRoute) = Unit
            override fun stopNavigation() = Unit
        }
        val transport = FakePhoneSidecarTransport()
        val coordinator = NavigationSessionCoordinator(engine = engine, transport = transport, scope = this, nowEpochMs = { now }, sessionIdGenerator = { "sid" })
        coordinator.startSession(ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE))
        runCurrent()
        now = 31_000L
        advanceTimeBy(SidecarConstants.HEARTBEAT_INTERVAL_MS + 100L)
        assertEquals(SessionState.NAVIGATING, transport.ticks.last().state)
        assertEquals(40, transport.ticks.last().speedKmh)
        now = 31_001L
        advanceTimeBy(SidecarConstants.HEARTBEAT_INTERVAL_MS)
        assertEquals(SessionState.GPS_UNAVAILABLE, transport.ticks.last().state)
        assertEquals(0, transport.ticks.last().speedKmh)
        progress.value = progress.value.copy(distanceToManeuverMeters = 90)
        runCurrent()
        assertEquals(SessionState.NAVIGATING, transport.ticks.last().state)
        assertEquals(40, transport.ticks.last().speedKmh)
        coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun freeRoamHeartbeatsDropAnOldSpeedButStayInFreeRoam() = runTest {
        var now = 1_000L
        val transport = FakePhoneSidecarTransport()
        val engine = object : NavigationEngine {
            override val progress = MutableStateFlow(NavigationProgress())
            override fun startNavigation(route: NavigationRoute) = Unit
            override fun stopNavigation() = Unit
        }
        val coordinator = NavigationSessionCoordinator(engine = engine, transport = transport, scope = this, nowEpochMs = { now }, sessionIdGenerator = { "sid" })
        coordinator.startFreeRoamSession(flowOf(LocationFix(GeoPoint(13.0, 80.0), horizontalAccuracyMeters = 5.0, speedMetersPerSecond = 10.0, bearingDegrees = null, timestampEpochMs = now)))
        runCurrent()
        assertEquals(36, transport.ticks.last().speedKmh)
        now = 60_000L
        advanceTimeBy(SidecarConstants.HEARTBEAT_INTERVAL_MS + 100L)
        assertEquals(SessionState.FREE_ROAM, transport.ticks.last().state)
        assertEquals(0, transport.ticks.last().speedKmh)
        coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun unitsChangedMidRideReachTheNextTickEvenWithoutAFix() = runTest {
        val engine = object : NavigationEngine {
            override val progress = MutableStateFlow(NavigationProgress(state = SessionState.NAVIGATING, speedKmh = 12))
            override fun startNavigation(route: NavigationRoute) = Unit
            override fun stopNavigation() = Unit
        }
        val transport = FakePhoneSidecarTransport()
        val coordinator = NavigationSessionCoordinator(engine = engine, transport = transport, scope = this, sessionIdGenerator = { "sid" })
        coordinator.startSession(ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE), unitSystem = UnitSystem.METRIC)
        runCurrent()
        coordinator.syncUnits(UnitSystem.IMPERIAL)
        advanceTimeBy(SidecarConstants.HEARTBEAT_INTERVAL_MS + 100L)
        assertEquals(UnitSystem.IMPERIAL, transport.ticks.last().unitSystem)
        assertEquals(UnitSystem.IMPERIAL, coordinator.latestTick.value?.unitSystem)
        coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun roundaboutsNameTheRoadOnlyAtTheExit() = runTest {
        val progress = MutableStateFlow(NavigationProgress(state = SessionState.NAVIGATING, maneuverType = ManeuverType.ROUNDABOUT, roadName = "Ring Road"))
        val engine = object : NavigationEngine {
            override val progress = progress
            override fun startNavigation(route: NavigationRoute) = Unit
            override fun stopNavigation() = Unit
        }
        val transport = FakePhoneSidecarTransport()
        val coordinator = NavigationSessionCoordinator(engine = engine, transport = transport, scope = this, sessionIdGenerator = { "sid" })
        coordinator.startSession(ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE))
        runCurrent()
        assertEquals(null, transport.ticks.last().roadName)
        progress.value = progress.value.copy(maneuverType = ManeuverType.EXIT_ROUNDABOUT, roadName = "Anna Salai")
        runCurrent()
        assertEquals("Anna Salai", transport.ticks.last().roadName)
        coordinator.shutdown()
        runCurrent()
    }

    @Test
    fun aRerouteThatFinishesAfterTheStopDoesNotRestartTheEngine() = runTest {
        val calls = mutableListOf<String>()
        lateinit var coordinator: NavigationSessionCoordinator
        val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
        var rerouteDuringStop = false
        val engine = object : NavigationEngine {
            override val progress = MutableStateFlow(NavigationProgress())
            override fun startNavigation(route: NavigationRoute) { calls += "start" }
            override fun stopNavigation() {
                if (rerouteDuringStop) {
                    rerouteDuringStop = false
                    coordinator.replaceRoute(route)
                }
                calls += "stop"
            }
        }
        coordinator = NavigationSessionCoordinator(engine = engine, transport = FakePhoneSidecarTransport(), scope = this, sessionIdGenerator = { "sid" })
        coordinator.startSession(route)
        calls.clear()
        rerouteDuringStop = true
        coordinator.stopSession()
        assertEquals(listOf("stop"), calls)
        coordinator.shutdown()
        runCurrent()
    }
}
