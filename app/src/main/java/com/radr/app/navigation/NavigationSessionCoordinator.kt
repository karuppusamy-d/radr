package com.radr.app.navigation

import com.radr.app.data.map.corridor.CorridorSource
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.NavigationEngine
import com.radr.app.domain.navigation.NavigationProgress
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.sidecar.PhoneSidecarTransport
import com.radr.core.protocol.CommandAckPayload
import com.radr.core.protocol.CommandType
import com.radr.core.protocol.CorridorPayload
import com.radr.core.protocol.HapticCueStage
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.RouteMetadataPayload
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.SessionStatePayload
import com.radr.core.protocol.SettingsPayload
import com.radr.core.protocol.LocalMetricProjection
import com.radr.core.protocol.SidecarConstants
import com.radr.core.protocol.SidecarGeoPoint
import com.radr.core.protocol.SidecarGeometry
import com.radr.core.protocol.SidecarJson
import com.radr.core.protocol.SpeedAwareHapticPolicy
import com.radr.core.protocol.SyncSnapshotPayload
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.ThemeTokensPayload
import com.radr.core.protocol.UnitSystem
import com.radr.core.protocol.WatchCommandPayload
import com.radr.core.protocol.WatchHudStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.math.hypot
import kotlin.math.roundToInt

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
    private val onHudStyleChanged: (WatchHudStyle) -> Unit = {},
    private val baseSettings: () -> SettingsPayload? = { null },
    private val themeTokens: () -> ThemeTokensPayload? = { null },
    private val corridorSource: CorridorSource? = null,
    private val corridorContext: CoroutineContext = Dispatchers.IO,
) {
    private val _sessionState = MutableStateFlow<SessionStatePayload?>(null)
    val sessionState: StateFlow<SessionStatePayload?> = _sessionState.asStateFlow()

    private val _latestTick = MutableStateFlow<NavTickPayload?>(null)
    val latestTick: StateFlow<NavTickPayload?> = _latestTick.asStateFlow()

    private var activeSessionId: String? = null
    private var activeRoute: RouteMetadataPayload? = null
    private var activeProfile: RiderProfile = RiderProfile.MOTORCYCLE
    private var routeRevision: Int = 0
    private var sequenceNumber: Long = 0L
    private var lastSnapshotManeuverId: String? = null
    private var lastSnapshotState: SessionState? = null
    private var currentTheme: ThemeId = ThemeId.GREEN_CRT
    private var currentUnits: UnitSystem = UnitSystem.METRIC
    private var hapticsEnabled: Boolean = true
    private var corridorSequence: Long = 0L
    private var lastCorridor: CorridorPayload? = null
    private var corridorJob: Job? = null

    private val processedCommandIds = LinkedHashSet<String>()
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
        val now = nowEpochMs()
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
                publishProgress(sid, progress)
            }
        }

        heartbeatJob = scope.launch {
            while (isActive && activeSessionId == sid) {
                delay(SidecarConstants.HEARTBEAT_INTERVAL_MS)
                val last = _latestTick.value ?: continue
                if (last.sessionId == sid && last.state.isActiveSession()) {
                    sequenceNumber += 1
                    val heartbeatTick = last.copy(
                        sequenceNumber = sequenceNumber,
                        timestampMs = nowEpochMs(),
                        hapticCue = HapticCueStage.NONE,
                    )
                    _latestTick.value = heartbeatTick
                    transport.sendNavTick(heartbeatTick)
                }
            }
        }
    }

    // Swaps in a rerouted line mid-session; the bumped revision tells the watch to drop its old polyline.
    fun replaceRoute(route: NavigationRoute): Int? {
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
            encodedPolyline = SidecarGeometry.encodeRoute(
                SidecarGeometry.simplifyRoute(route.geometry.map { SidecarGeoPoint(it.latitude, it.longitude) }),
            ),
        )
        activeRoute = routeMeta
        scope.launch { transport.putRoute(routeMeta) }
        engine.startNavigation(route)
        return routeRevision
    }

    fun updateTheme(themeId: ThemeId) = applyTheme(themeId, notify = true)

    // For theme changes that already originate from the phone's own repository, so they are not echoed back.
    fun syncTheme(themeId: ThemeId) = applyTheme(themeId, notify = false)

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
        engine.stopNavigation()

        val previousSid = activeSessionId
        activeSessionId = null

        if (publishIdle && previousSid != null) {
            val idleSession = SessionStatePayload(
                sessionId = previousSid,
                routeRevision = routeRevision,
                state = SessionState.IDLE,
                riderProfile = activeProfile,
                timestampMs = nowEpochMs(),
            )
            _sessionState.value = idleSession
            sequenceNumber += 1
            val idleTick = NavTickPayload(
                sessionId = previousSid,
                routeRevision = routeRevision,
                sequenceNumber = sequenceNumber,
                timestampMs = nowEpochMs(),
                state = SessionState.IDLE,
                themeId = currentTheme,
                unitSystem = currentUnits,
            )
            _latestTick.value = idleTick
            scope.launch {
                transport.putSession(idleSession)
                transport.putNavSnapshot(idleTick)
                transport.sendNavTick(idleTick)
            }
        }
    }

    private suspend fun publishProgress(sessionId: String, progress: NavigationProgress) {
        val now = nowEpochMs()
        sequenceNumber += 1
        val cue = when (progress.state) {
            SessionState.NAVIGATING -> progress.distanceToManeuverMeters?.let { dist ->
                SpeedAwareHapticPolicy.computeCueStage(dist, progress.speedKmh, activeProfile)
            } ?: HapticCueStage.NONE
            SessionState.OFF_ROUTE -> HapticCueStage.OFF_ROUTE
            SessionState.ARRIVED -> HapticCueStage.ARRIVED
            else -> HapticCueStage.NONE
        }

        val tick = NavTickPayload(
            sessionId = sessionId,
            routeRevision = routeRevision,
            sequenceNumber = sequenceNumber,
            timestampMs = now,
            state = progress.state,
            maneuverId = progress.maneuverId,
            maneuverType = progress.maneuverType,
            maneuverModifier = progress.maneuverModifier,
            distanceToManeuverMeters = progress.distanceToManeuverMeters,
            roadName = SidecarJson.truncateRoadName(progress.roadName),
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
        )
        _latestTick.value = tick
        transport.sendNavTick(tick)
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
                    onHudStyleChanged(style)
                    ack(command.commandId, accepted = true)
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
