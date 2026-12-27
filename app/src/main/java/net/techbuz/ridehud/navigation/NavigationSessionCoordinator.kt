package net.techbuz.ridehud.navigation

import net.techbuz.ridehud.data.map.corridor.CorridorSource
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.NavigationEngine
import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RiderSafetyPolicy
import kotlinx.coroutines.flow.Flow
import net.techbuz.ridehud.sidecar.PhoneSidecarTransport
import net.techbuz.ridehud.core.protocol.CommandAckPayload
import net.techbuz.ridehud.core.protocol.CommandType
import net.techbuz.ridehud.core.protocol.CorridorPayload
import net.techbuz.ridehud.core.protocol.HapticCueStage
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.RouteMetadataPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SessionStatePayload
import net.techbuz.ridehud.core.protocol.SettingsPayload
import net.techbuz.ridehud.core.protocol.LocalMetricProjection
import net.techbuz.ridehud.core.protocol.SidecarConstants
import net.techbuz.ridehud.core.protocol.SidecarGeoPoint
import net.techbuz.ridehud.core.protocol.SidecarGeometry
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.core.protocol.SpeedAwareHapticPolicy
import net.techbuz.ridehud.core.protocol.SyncSnapshotPayload
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.ThemeTokensPayload
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchCommandPayload
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.math.hypot
import kotlin.math.roundToInt

data class WatchPrefsUpdate(
    val unitSystem: UnitSystem? = null,
    val hapticsEnabled: Boolean? = null,
    val mirrorHazards: Boolean? = null,
    val freeRoamMap: Boolean? = null,
)

// Coordinates phone navigation state, Sidecar publishing cadence (including 2.5s heartbeat), and watch command handling.
class NavigationSessionCoordinator(
    private val engine: NavigationEngine,
    private val transport: PhoneSidecarTransport,
    private val scope: CoroutineScope,
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() },
    private val sessionIdGenerator: () -> String = { UUID.randomUUID().toString() },
    private val onThemeChanged: (ThemeId) -> Unit = {},
    private val onStopRequested: () -> Unit = {},
    // Theme keys (built-in or CUSTOM_*) from the watch; the validator decides which saved themes exist.
    private val onThemeKeyRequested: (String) -> Unit = {},
    private val themeKeyValidator: (String) -> Boolean = { ThemeCatalog.builtIn(it) != null },
    private val onHudStyleChanged: suspend (WatchHudStyle) -> Boolean = { true },
    private val onPrefsChanged: suspend (WatchPrefsUpdate) -> Boolean = { true },
    // Invoked only after SET_PREFS persistence and its CommandAck complete (e.g., tearing down free-roam).
    private val onPrefsApplied: (WatchPrefsUpdate) -> Unit = {},
    private val baseSettings: () -> SettingsPayload? = { null },
    private val themeTokens: () -> ThemeTokensPayload? = { null },
    private val corridorSource: CorridorSource? = null,
    private val corridorContext: CoroutineContext = Dispatchers.IO,
    private val onTickDispatched: () -> Unit = {},
) {
    private val _sessionState = MutableStateFlow<SessionStatePayload?>(null)
    val sessionState: StateFlow<SessionStatePayload?> = _sessionState.asStateFlow()

    private val _latestTick = MutableStateFlow<NavTickPayload?>(null)
    val latestTick: StateFlow<NavTickPayload?> = _latestTick.asStateFlow()

    // Heartbeats repeat the last tick, so only this tells how old its position and speed really are.
    @Volatile var lastFixEpochMs: Long = 0L
        private set

    private var activeSessionId: String? = null
    private var activeRoute: RouteMetadataPayload? = null
    private var activeProfile: RiderProfile = RiderProfile.MOTORCYCLE
    private var routeRevision: Int = 0
    private var sequenceNumber: Long = 0L
    private var lastSnapshotManeuverId: String? = null
    private var lastSnapshotState: SessionState? = null
    private var currentTheme: ThemeId = ThemeId.PHOSPHOR
    private var currentUnits: UnitSystem = UnitSystem.METRIC
    private var hapticsEnabled: Boolean = true
    private var corridorSequence: Long = 0L
    private var lastCorridor: CorridorPayload? = null
    private var corridorJob: Job? = null

    private val processedCommandIds = LinkedHashSet<String>()
    private val tickStateLock = Any()
    private var sessionGeneration: Long = 0L
    private val positionsSent = MutableStateFlow(0L)
    private var progressJob: Job? = null
    private var heartbeatJob: Job? = null
    private var commandJob: Job? = null

    fun startCommandListener() {
        if (commandJob != null) return
        commandJob = scope.launch {
            transport.incomingCommands.collect { command ->
                handleWatchCommand(command)
            }
        }
    }

    fun startSession(
        route: NavigationRoute,
        themeId: ThemeId = currentTheme,
        unitSystem: UnitSystem = currentUnits,
        haptics: Boolean = hapticsEnabled,
    ) {
        stopSessionInternal(publishIdle = false)

        val sid = sessionIdGenerator()
        val gen: Long
        val now = nowEpochMs()
        synchronized(tickStateLock) {
            sessionGeneration += 1
            gen = sessionGeneration
            activeSessionId = sid
            activeProfile = route.riderProfile
            currentTheme = themeId
            currentUnits = unitSystem
            hapticsEnabled = haptics
            routeRevision = 1
            sequenceNumber = 0L
            lastSnapshotManeuverId = null
            lastSnapshotState = null
            corridorSequence = 0L
            lastCorridor = null
            _latestTick.value = null
        }

        val routeMeta = RouteMetadataPayload(
            sessionId = sid,
            routeId = route.routeId,
            routeRevision = routeRevision,
            destinationLabel = route.destinationLabel,
            riderProfile = route.riderProfile,
            totalDistanceMeters = route.totalDistanceMeters,
            timestampMs = now,
            encodedPolyline = SidecarGeometry.encodeRoute(
                SidecarGeometry.simplifyRoute(route.geometry.map { SidecarGeoPoint(it.latitude, it.longitude) }),
            ),
        )
        val initialSession = SessionStatePayload(
            sessionId = sid,
            routeRevision = routeRevision,
            state = SessionState.NAVIGATING,
            riderProfile = route.riderProfile,
            timestampMs = now,
        )
        activeRoute = routeMeta
        _sessionState.value = initialSession

        scope.launch {
            transport.putRoute(routeMeta)
            transport.putSession(initialSession)
        }

        engine.startNavigation(route)

        progressJob = scope.launch {
            engine.progress.collect { progress ->
                if (activeSessionId != sid) return@collect
                if (progress.state == SessionState.IDLE) return@collect
                publishProgress(sid, gen, progress)
            }
        }

        heartbeatJob = startHeartbeatJob(sid, gen, SessionState.NAVIGATING)
    }

    // Streams live rider pose and 250 m corridors to the watch without an active route (Watch Free-Roam Minimap).
    fun startFreeRoamSession(
        locationFixes: Flow<LocationFix>,
        riderProfile: RiderProfile = RiderProfile.MOTORCYCLE,
        themeId: ThemeId = currentTheme,
        unitSystem: UnitSystem = currentUnits,
        haptics: Boolean = hapticsEnabled,
    ) {
        stopSessionInternal(publishIdle = false)

        val sid = sessionIdGenerator()
        val gen: Long
        val now = nowEpochMs()
        synchronized(tickStateLock) {
            sessionGeneration += 1
            gen = sessionGeneration
            activeSessionId = sid
            activeProfile = riderProfile
            currentTheme = themeId
            currentUnits = unitSystem
            hapticsEnabled = haptics
            routeRevision = 1
            sequenceNumber = 0L
            lastSnapshotManeuverId = null
            lastSnapshotState = SessionState.FREE_ROAM
            corridorSequence = 0L
            lastCorridor = null
            _latestTick.value = null
        }

        activeRoute = null
        val initialSession = SessionStatePayload(
            sessionId = sid,
            routeRevision = routeRevision,
            state = SessionState.FREE_ROAM,
            riderProfile = riderProfile,
            timestampMs = now,
        )
        _sessionState.value = initialSession

        scope.launch {
            transport.putSession(initialSession)
        }

        progressJob = scope.launch {
            locationFixes.collect { fix ->
                if (activeSessionId != sid) return@collect
                publishFreeRoamFix(sid, gen, fix)
            }
        }

        heartbeatJob = startHeartbeatJob(sid, gen, SessionState.FREE_ROAM)
    }

    private fun startHeartbeatJob(sid: String, gen: Long, initialState: SessionState): Job = scope.launch {
        var seen = positionsSent.value
        while (isActive && activeSessionId == sid) {
            // Only fill silence: repeating an old position between two new ones makes the watch's countdown jump back.
            val fresh = withTimeoutOrNull(SidecarConstants.HEARTBEAT_INTERVAL_MS) { positionsSent.first { it != seen } }
            if (fresh != null) {
                seen = fresh
                continue
            }
            val heartbeatTick = synchronized(tickStateLock) {
                if (sessionGeneration != gen || activeSessionId != sid) return@synchronized null
                val last = _latestTick.value?.takeIf { it.sessionId == sid }
                if (last != null) {
                    if (!last.state.isActiveSession()) return@synchronized null
                    sequenceNumber += 1
                    val now = nowEpochMs()
                    // In a tunnel or a basement no positions come at all, not even inaccurate ones.
                    val positionIsOld = now - lastFixEpochMs > RiderSafetyPolicy.FIX_MAX_AGE_MS
                    last.copy(
                        sequenceNumber = sequenceNumber,
                        timestampMs = now,
                        state = if (positionIsOld && last.state != SessionState.FREE_ROAM) SessionState.GPS_UNAVAILABLE else last.state,
                        speedKmh = if (positionIsOld) 0 else last.speedKmh,
                        unitSystem = currentUnits,
                        hapticCue = HapticCueStage.NONE,
                    ).also { _latestTick.value = it }
                } else {
                    // Emit a pre-fix heartbeat without overwriting _latestTick so phone UI still shows Starting... while the watch stays live.
                    sequenceNumber += 1
                    NavTickPayload(
                        sessionId = sid,
                        routeRevision = routeRevision,
                        sequenceNumber = sequenceNumber,
                        timestampMs = nowEpochMs(),
                        state = initialState,
                        themeId = currentTheme,
                        unitSystem = currentUnits,
                        hapticCue = HapticCueStage.NONE,
                    )
                }
            } ?: continue
            // Send outside tickStateLock so slow Bluetooth IPC never stalls progress ticks or UI state.
            transport.sendNavTick(heartbeatTick)
            val stillActive = synchronized(tickStateLock) {
                sessionGeneration == gen &&
                    activeSessionId == sid &&
                    heartbeatTick.state.isActiveSession() &&
                    (_latestTick.value?.takeIf { it.sessionId == sid }?.state?.isActiveSession() != false)
            }
            if (stillActive) onTickDispatched()
        }
    }

    private suspend fun publishFreeRoamFix(sessionId: String, generation: Long, fix: LocationFix) {
        val now = nowEpochMs()
        lastFixEpochMs = now
        val speedKmh = ((fix.speedMetersPerSecond ?: 0.0) * 3.6).roundToInt().coerceAtLeast(0)
        val tick = synchronized(tickStateLock) {
            if (sessionGeneration != generation || activeSessionId != sessionId) return@synchronized null
            sequenceNumber += 1
            NavTickPayload(
                sessionId = sessionId,
                routeRevision = routeRevision,
                sequenceNumber = sequenceNumber,
                timestampMs = now,
                state = SessionState.FREE_ROAM,
                speedKmh = speedKmh,
                hapticCue = HapticCueStage.NONE,
                themeId = currentTheme,
                unitSystem = currentUnits,
                latitude = SidecarGeometry.quantize(fix.point.latitude),
                longitude = SidecarGeometry.quantize(fix.point.longitude),
                headingDeg = fix.bearingDegrees?.let { SidecarGeometry.normalizeHeading(it).roundToInt() % 360 },
            ).also { _latestTick.value = it }
        } ?: return
        positionsSent.update { it + 1 }

        transport.sendNavTick(tick)
        val stillActive = synchronized(tickStateLock) {
            sessionGeneration == generation && activeSessionId == sessionId
        }
        if (stillActive) onTickDispatched()
        maybeRefreshCorridor(sessionId, fix.point)
    }

    // Swaps in a rerouted line mid-session; the bumped revision tells the watch to drop its old polyline.
    fun replaceRoute(route: NavigationRoute): Int? {
        val polyline = SidecarGeometry.encodeRoute(
            SidecarGeometry.simplifyRoute(route.geometry.map { SidecarGeoPoint(it.latitude, it.longitude) }),
        )
        // Ticks and a stop from the watch run on other threads, and must see either the old route or the whole new one.
        return synchronized(tickStateLock) {
            val sid = activeSessionId ?: return null
            routeRevision += 1
            lastSnapshotManeuverId = null
            val routeMeta = RouteMetadataPayload(
                sessionId = sid,
                routeId = route.routeId,
                routeRevision = routeRevision,
                destinationLabel = route.destinationLabel,
                riderProfile = route.riderProfile,
                totalDistanceMeters = route.totalDistanceMeters,
                timestampMs = nowEpochMs(),
                encodedPolyline = polyline,
            )
            activeRoute = routeMeta
            scope.launch { transport.putRoute(routeMeta) }
            engine.startNavigation(route)
            routeRevision
        }
    }

    fun updateTheme(themeId: ThemeId) = applyTheme(themeId, notify = true)

    // For theme changes that already originate from the phone's own repository, so they are not echoed back.
    fun syncTheme(themeId: ThemeId) = applyTheme(themeId, notify = false)

    // Units changed in the phone's settings mid-ride; the next tick or heartbeat carries them to the notification and the watch.
    fun syncUnits(units: UnitSystem) = synchronized(tickStateLock) { currentUnits = units }

    private fun applyTheme(themeId: ThemeId, notify: Boolean) {
        if (themeId == ThemeId.UNKNOWN || themeId == currentTheme) return
        currentTheme = themeId
        if (notify) onThemeChanged(themeId)
        val settings = currentSettingsPayload()
        scope.launch {
            transport.putSettings(settings)
        }
    }

    fun stopSession() {
        stopSessionInternal(publishIdle = true)
    }

    fun shutdown() {
        stopSessionInternal(publishIdle = true)
        commandJob?.cancel()
        commandJob = null
    }

    private fun stopSessionInternal(publishIdle: Boolean) {
        progressJob?.cancel()
        progressJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        corridorJob?.cancel()
        corridorJob = null

        val previousSid: String?
        val idleSession: SessionStatePayload?
        val idleTick: NavTickPayload?
        synchronized(tickStateLock) {
            sessionGeneration += 1
            previousSid = activeSessionId
            activeSessionId = null
            if (publishIdle && previousSid != null) {
                idleSession = SessionStatePayload(
                    sessionId = previousSid,
                    routeRevision = routeRevision,
                    state = SessionState.IDLE,
                    riderProfile = activeProfile,
                    timestampMs = nowEpochMs(),
                )
                sequenceNumber += 1
                idleTick = NavTickPayload(
                    sessionId = previousSid,
                    routeRevision = routeRevision,
                    sequenceNumber = sequenceNumber,
                    timestampMs = nowEpochMs(),
                    state = SessionState.IDLE,
                    themeId = currentTheme,
                    unitSystem = currentUnits,
                )
                _sessionState.value = idleSession
                _latestTick.value = idleTick
            } else {
                idleSession = null
                idleTick = null
            }
        }
        // After the session is closed, so a reroute that just finished cannot start the engine again.
        engine.stopNavigation()

        if (idleSession != null && idleTick != null) {
            scope.launch {
                transport.putSession(idleSession)
                transport.putNavSnapshot(idleTick)
                transport.sendNavTick(idleTick)
            }
        }
    }

    private suspend fun publishProgress(sessionId: String, generation: Long, latest: NavigationProgress) {
        val now = nowEpochMs()
        lastFixEpochMs = now
        val arrival = _latestTick.value?.takeIf { it.sessionId == sessionId && it.state == SessionState.ARRIVED }
        val leftArrival = arrival != null && latest.state != SessionState.ARRIVED
        val resumes = leftArrival && ArrivalPolicy.rodeOn(latest)
        // Phone and watch keep showing the arrival, instead of buzzing a parked rider for walking off the route.
        val held = arrival.takeIf { leftArrival && !resumes }
        val progress = if (held == null) latest else latest.copy(
            state = SessionState.ARRIVED,
            maneuverId = held.maneuverId,
            maneuverType = held.maneuverType,
            maneuverModifier = held.maneuverModifier,
            distanceToManeuverMeters = held.distanceToManeuverMeters,
            roadName = held.roadName,
            remainingDistanceMeters = held.remainingDistanceMeters,
            etaEpochSeconds = held.etaEpochSeconds,
        )
        val cue = if (held != null) HapticCueStage.NONE else when (progress.state) {
            SessionState.NAVIGATING -> progress.distanceToManeuverMeters?.let { dist ->
                SpeedAwareHapticPolicy.computeCueStage(dist, progress.speedKmh, activeProfile)
            } ?: HapticCueStage.NONE
            SessionState.OFF_ROUTE -> HapticCueStage.OFF_ROUTE
            SessionState.ARRIVED -> HapticCueStage.ARRIVED
            else -> HapticCueStage.NONE
        }

        var resumedRoute: RouteMetadataPayload? = null
        val tick = synchronized(tickStateLock) {
            if (sessionGeneration != generation || activeSessionId != sessionId) return@synchronized null
            if (resumes) {
                // The watch treats an arrival as final for its revision, so riding on needs a new one.
                routeRevision += 1
                resumedRoute = activeRoute?.copy(routeRevision = routeRevision, timestampMs = now)
                activeRoute = resumedRoute ?: activeRoute
            }
            sequenceNumber += 1
            NavTickPayload(
                sessionId = sessionId,
                routeRevision = routeRevision,
                sequenceNumber = sequenceNumber,
                timestampMs = now,
                state = progress.state,
                maneuverId = progress.maneuverId,
                maneuverType = progress.maneuverType,
                maneuverModifier = progress.maneuverModifier,
                distanceToManeuverMeters = progress.distanceToManeuverMeters,
                // The road the rider wants comes at the exit, so no screen names one on the way in.
                roadName = SidecarJson.truncateRoadName(progress.roadName).takeUnless { progress.maneuverType == ManeuverType.ROUNDABOUT },
                speedKmh = progress.speedKmh,
                remainingDistanceMeters = progress.remainingDistanceMeters,
                etaEpochSeconds = progress.etaEpochSeconds,
                hapticCue = cue,
                themeId = currentTheme,
                unitSystem = currentUnits,
                latitude = progress.riderLocation?.latitude?.let { SidecarGeometry.quantize(it) },
                longitude = progress.riderLocation?.longitude?.let { SidecarGeometry.quantize(it) },
                headingDeg = progress.headingDegrees?.let { SidecarGeometry.normalizeHeading(it).roundToInt() % 360 },
                legDistanceMeters = progress.legDistanceMeters,
            ).also { _latestTick.value = it }
        } ?: return
        positionsSent.update { it + 1 }

        resumedRoute?.let { transport.putRoute(it) }
        transport.sendNavTick(tick)
        val stillActive = synchronized(tickStateLock) {
            sessionGeneration == generation &&
                activeSessionId == sessionId &&
                tick.state.isActiveSession() &&
                (_latestTick.value?.state?.isActiveSession() != false)
        }
        if (stillActive) onTickDispatched()
        progress.riderLocation?.let { maybeRefreshCorridor(sessionId, it) }

        val stateChanged = lastSnapshotState != progress.state
        val maneuverChanged = lastSnapshotManeuverId != progress.maneuverId
        if (stateChanged) {
            val sessionPayload = SessionStatePayload(
                sessionId = sessionId,
                routeRevision = routeRevision,
                state = progress.state,
                riderProfile = activeProfile,
                timestampMs = now,
            )
            _sessionState.value = sessionPayload
            transport.putSession(sessionPayload)
        }
        if (stateChanged || maneuverChanged) {
            lastSnapshotState = progress.state
            lastSnapshotManeuverId = progress.maneuverId
            transport.putNavSnapshot(tick)
        }
    }

    // Re-extracts nearby geometry once the rider drifts past the refresh distance so the watch radar never runs dry.
    private fun maybeRefreshCorridor(sessionId: String, location: GeoPoint) {
        val source = corridorSource ?: return
        if (corridorJob?.isActive == true) return
        val last = lastCorridor
        if (last != null && last.sessionId == sessionId) {
            val projection = LocalMetricProjection(last.originLatitude, last.originLongitude)
            val moved = hypot(projection.eastMeters(location.longitude), projection.northMeters(location.latitude))
            if (moved < SidecarConstants.CORRIDOR_REFRESH_DISTANCE_M) return
        }
        val sequence = ++corridorSequence
        corridorJob = scope.launch {
            val payload = runCatching {
                withContext(corridorContext) { source.corridorAround(sessionId, sequence, location, nowEpochMs()) }
            }.getOrNull() ?: return@launch
            if (activeSessionId != sessionId) return@launch
            lastCorridor = payload
            transport.putCorridor(payload)
        }
    }

    private suspend fun ack(commandId: String, accepted: Boolean, reason: String? = null) {
        transport.sendCommandAck(
            CommandAckPayload(commandId = commandId, accepted = accepted, reason = reason, timestampMs = nowEpochMs()),
        )
    }

    private suspend fun handleWatchCommand(command: WatchCommandPayload) {
        if (!recordCommandId(command.commandId)) {
            transport.sendCommandAck(
                CommandAckPayload(
                    commandId = command.commandId,
                    accepted = true,
                    reason = "duplicate_ignored",
                    timestampMs = nowEpochMs(),
                )
            )
            return
        }

        when (command.type) {
            CommandType.SET_THEME -> {
                val key = command.themeKey?.takeIf { it.isNotBlank() }
                val targetTheme = command.themeId
                if (key != null && themeKeyValidator(key)) {
                    applyTheme(ThemeCatalog.themeIdFor(key), notify = false)
                    onThemeKeyRequested(key)
                    ack(command.commandId, accepted = true)
                } else if (targetTheme == null || targetTheme == ThemeId.UNKNOWN || targetTheme == ThemeId.CUSTOM) {
                    transport.sendCommandAck(
                        CommandAckPayload(
                            commandId = command.commandId,
                            accepted = false,
                            reason = "invalid_theme",
                            timestampMs = nowEpochMs(),
                        )
                    )
                } else {
                    updateTheme(targetTheme)
                    transport.sendCommandAck(
                        CommandAckPayload(
                            commandId = command.commandId,
                            accepted = true,
                            timestampMs = nowEpochMs(),
                        )
                    )
                }
            }
            CommandType.STOP_NAV -> {
                val expectedSid = activeSessionId
                if (expectedSid == null || command.sessionId != expectedSid) {
                    transport.sendCommandAck(
                        CommandAckPayload(
                            commandId = command.commandId,
                            accepted = false,
                            reason = "session_mismatch",
                            timestampMs = nowEpochMs(),
                        )
                    )
                } else {
                    stopSession()
                    onStopRequested()
                    transport.sendCommandAck(
                        CommandAckPayload(
                            commandId = command.commandId,
                            accepted = true,
                            timestampMs = nowEpochMs(),
                        )
                    )
                }
            }
            CommandType.REQUEST_SYNC -> {
                val session = _sessionState.value ?: SessionStatePayload(
                    sessionId = activeSessionId ?: "idle",
                    routeRevision = routeRevision,
                    state = SessionState.IDLE,
                    riderProfile = activeProfile,
                    timestampMs = nowEpochMs(),
                )
                transport.sendSyncSnapshot(
                    SyncSnapshotPayload(
                        session = session,
                        route = activeRoute,
                        nav = _latestTick.value,
                        settings = currentSettingsPayload(),
                        timestampMs = nowEpochMs(),
                        themeTokens = themeTokens(),
                        corridor = lastCorridor?.takeIf { it.sessionId == activeSessionId },
                    )
                )
                transport.sendCommandAck(
                    CommandAckPayload(
                        commandId = command.commandId,
                        accepted = true,
                        timestampMs = nowEpochMs(),
                    )
                )
            }
            CommandType.SET_HUD_STYLE -> {
                val style = command.hudStyle
                if (style == null || style == WatchHudStyle.UNKNOWN) {
                    ack(command.commandId, accepted = false, reason = "invalid_hud_style")
                } else {
                    val saved = try {
                        onHudStyleChanged(style)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        false
                    }
                    ack(
                        command.commandId,
                        accepted = saved,
                        reason = if (saved) null else "persist_failed",
                    )
                }
            }
            CommandType.SET_PREFS -> {
                val units = command.unitSystem?.takeIf { it != UnitSystem.UNKNOWN }
                val update = WatchPrefsUpdate(
                    unitSystem = units,
                    hapticsEnabled = command.hapticsEnabled,
                    mirrorHazards = command.mirrorHazards,
                    freeRoamMap = command.freeRoamMap,
                )
                if (update.unitSystem == null && update.hapticsEnabled == null && update.mirrorHazards == null && update.freeRoamMap == null) {
                    ack(command.commandId, accepted = false, reason = "empty_prefs")
                } else {
                    val saved = try {
                        onPrefsChanged(update)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        false
                    }
                    if (saved) {
                        units?.let { currentUnits = it }
                        command.hapticsEnabled?.let { hapticsEnabled = it }
                        ack(command.commandId, accepted = true)
                        onPrefsApplied(update)
                    } else {
                        ack(command.commandId, accepted = false, reason = "persist_failed")
                    }
                }
            }
            CommandType.UNKNOWN -> {
                transport.sendCommandAck(
                    CommandAckPayload(
                        commandId = command.commandId,
                        accepted = false,
                        reason = "unknown_command",
                        timestampMs = nowEpochMs(),
                    )
                )
            }
        }
    }

    private fun currentSettingsPayload(): SettingsPayload {
        val base = baseSettings() ?: SettingsPayload(timestampMs = 0L)
        return base.copy(
            themeId = currentTheme,
            unitSystem = currentUnits,
            hapticsEnabled = hapticsEnabled,
            riderProfile = activeProfile,
            timestampMs = nowEpochMs(),
        )
    }

    private fun recordCommandId(commandId: String): Boolean {
        if (processedCommandIds.contains(commandId)) return false
        processedCommandIds.add(commandId)
        while (processedCommandIds.size > MAX_PROCESSED_COMMANDS) {
            val oldest = processedCommandIds.iterator().next()
            processedCommandIds.remove(oldest)
        }
        return true
    }

    private companion object {
        const val MAX_PROCESSED_COMMANDS = 64
    }
}
