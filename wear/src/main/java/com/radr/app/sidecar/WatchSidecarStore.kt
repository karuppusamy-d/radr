package com.radr.app.sidecar

import com.radr.core.protocol.FreshnessState
import com.radr.core.protocol.HapticCueDeduplicator
import com.radr.core.protocol.HapticCueKey
import com.radr.core.protocol.HapticCueStage
import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RouteMetadataPayload
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.SessionStatePayload
import com.radr.core.protocol.SettingsPayload
import com.radr.core.protocol.SidecarOrderingGuard
import com.radr.core.protocol.SyncSnapshotPayload
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.UnitSystem
import com.radr.core.protocol.WatchFreshnessEvaluator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

data class WatchHudUiState(
    val activeSessionId: String? = null,
    val routeRevision: Int = 0,
    val sessionState: SessionState = SessionState.IDLE,
    val freshness: FreshnessState = FreshnessState.IDLE,
    val isPhoneReachable: Boolean = true,
    val themeId: ThemeId = ThemeId.GREEN_CRT,
    val unitSystem: UnitSystem = UnitSystem.METRIC,
    val hapticsEnabled: Boolean = true,
    val destinationLabel: String? = null,
    val maneuverType: ManeuverType = ManeuverType.UNKNOWN,
    val maneuverModifier: ManeuverModifier = ManeuverModifier.NONE,
    val distanceToManeuverMeters: Int? = null,
    val roadName: String? = null,
    val speedKmh: Int = 0,
    val remainingDistanceMeters: Int? = null,
    val etaEpochSeconds: Long? = null,
    val showReconnectingBanner: Boolean = false,
    val dimGuidance: Boolean = false,
    val clearGuidance: Boolean = false,
)

// Authoritative watch-side state reducer enforcing ordering, monotonic freshness, live interpolation, and haptic dedup.
class WatchSidecarStore(
    private val monotonicClockMs: () -> Long,
) {
    private val orderingGuard = SidecarOrderingGuard()
    private val hapticDeduplicator = HapticCueDeduplicator()
    private var lastPacketElapsedRealtimeMs: Long? = null
    private var baseDistanceToManeuverMeters: Int? = null

    private val _uiState = MutableStateFlow(WatchHudUiState())
    val uiState: StateFlow<WatchHudUiState> = _uiState.asStateFlow()

    @Synchronized
    fun onRouteMetadata(route: RouteMetadataPayload) {
        val currentSid = orderingGuard.currentSessionId()
        if (currentSid != null && route.sessionId != currentSid) return
        if (route.routeRevision < orderingGuard.currentRevision()) return
        _uiState.value = _uiState.value.copy(destinationLabel = route.destinationLabel)
    }

    @Synchronized
    fun onSettings(settings: SettingsPayload) {
        val resolvedTheme = if (settings.themeId == ThemeId.UNKNOWN) _uiState.value.themeId else settings.themeId
        val resolvedUnits = if (settings.unitSystem == UnitSystem.UNKNOWN) _uiState.value.unitSystem else settings.unitSystem
        _uiState.value = _uiState.value.copy(
            themeId = resolvedTheme,
            unitSystem = resolvedUnits,
            hapticsEnabled = settings.hapticsEnabled,
        )
    }

    @Synchronized
    fun onSessionState(session: SessionStatePayload) {
        if (!orderingGuard.acceptAuthoritativeSession(session)) return
        val now = monotonicClockMs()
        lastPacketElapsedRealtimeMs = now
        if (session.state == SessionState.IDLE) {
            hapticDeduplicator.clear()
            baseDistanceToManeuverMeters = null
            _uiState.value = _uiState.value.copy(
                activeSessionId = null,
                routeRevision = session.routeRevision,
                sessionState = SessionState.IDLE,
                maneuverType = ManeuverType.UNKNOWN,
                maneuverModifier = ManeuverModifier.NONE,
                distanceToManeuverMeters = null,
                roadName = null,
                speedKmh = 0,
                remainingDistanceMeters = null,
                etaEpochSeconds = null,
                destinationLabel = null,
            )
        } else {
            _uiState.value = _uiState.value.copy(
                activeSessionId = session.sessionId,
                routeRevision = session.routeRevision,
                sessionState = session.state,
            )
        }
        recomputeFreshnessLocked(now)
    }

    @Synchronized
    fun onNavTick(tick: NavTickPayload, fromLiveMessage: Boolean = false): HapticCueStage? {
        if (!orderingGuard.acceptNavTick(tick)) return null
        val now = monotonicClockMs()
        lastPacketElapsedRealtimeMs = now
        baseDistanceToManeuverMeters = if (tick.state == SessionState.IDLE) null else tick.distanceToManeuverMeters

        val resolvedTheme = if (tick.themeId == ThemeId.UNKNOWN) _uiState.value.themeId else tick.themeId
        val resolvedUnits = if (tick.unitSystem == UnitSystem.UNKNOWN) _uiState.value.unitSystem else tick.unitSystem
        val reachable = if (fromLiveMessage) true else _uiState.value.isPhoneReachable

        _uiState.value = _uiState.value.copy(
            activeSessionId = if (tick.state == SessionState.IDLE) null else tick.sessionId,
            routeRevision = tick.routeRevision,
            sessionState = tick.state,
            isPhoneReachable = reachable,
            themeId = resolvedTheme,
            unitSystem = resolvedUnits,
            maneuverType = if (tick.state == SessionState.IDLE) ManeuverType.UNKNOWN else tick.maneuverType,
            maneuverModifier = if (tick.state == SessionState.IDLE) ManeuverModifier.NONE else tick.maneuverModifier,
            distanceToManeuverMeters = if (tick.state == SessionState.IDLE) null else tick.distanceToManeuverMeters,
            roadName = if (tick.state == SessionState.IDLE) null else tick.roadName,
            speedKmh = if (tick.state == SessionState.IDLE) 0 else tick.speedKmh,
            remainingDistanceMeters = if (tick.state == SessionState.IDLE) null else tick.remainingDistanceMeters,
            etaEpochSeconds = if (tick.state == SessionState.IDLE) null else tick.etaEpochSeconds,
        )

        val evaluation = recomputeFreshnessLocked(now)
        if (!_uiState.value.hapticsEnabled || !evaluation.allowHaptics) return null
        val maneuverId = tick.maneuverId ?: return null
        val key = HapticCueKey(
            sessionId = tick.sessionId,
            routeRevision = tick.routeRevision,
            maneuverId = maneuverId,
            cueStage = tick.hapticCue,
        )
        return if (hapticDeduplicator.shouldFire(key)) tick.hapticCue else null
    }

    @Synchronized
    fun onSyncSnapshot(snapshot: SyncSnapshotPayload): HapticCueStage? {
        _uiState.value = _uiState.value.copy(isPhoneReachable = true)
        snapshot.settings?.let { onSettings(it) }
        onSessionState(snapshot.session)
        snapshot.route?.let { onRouteMetadata(it) }
        // Never let a historical nav snapshot resurrect an IDLE session.
        if (snapshot.session.state == SessionState.IDLE) return null
        return snapshot.nav?.let { onNavTick(it, fromLiveMessage = true) }
    }

    @Synchronized
    fun onPhoneReachabilityChanged(isReachable: Boolean) {
        _uiState.value = _uiState.value.copy(isPhoneReachable = isReachable)
        recomputeFreshnessLocked(monotonicClockMs())
    }

    @Synchronized
    fun evaluateFreshness() {
        recomputeFreshnessLocked(monotonicClockMs())
    }

    private fun recomputeFreshnessLocked(nowElapsedRealtimeMs: Long) =
        WatchFreshnessEvaluator.evaluate(
            sessionState = _uiState.value.sessionState,
            isPhoneReachable = _uiState.value.isPhoneReachable,
            lastPacketElapsedRealtimeMs = lastPacketElapsedRealtimeMs,
            nowElapsedRealtimeMs = nowElapsedRealtimeMs,
        ).also { eval ->
            val current = _uiState.value
            val ageMs = eval.ageMs
            val baseDist = baseDistanceToManeuverMeters
            val interpolatedDistance = if (eval.allowDistanceInterpolation && baseDist != null && ageMs != null) {
                val speedMps = current.speedKmh.coerceAtLeast(0) / 3.6
                val traveledMeters = (speedMps * (ageMs / 1000.0)).roundToInt()
                (baseDist - traveledMeters).coerceAtLeast(0)
            } else {
                // Freeze countdown on DELAYED/STALE/DISCONNECTED rather than advancing blindly.
                current.distanceToManeuverMeters
            }

            _uiState.value = current.copy(
                freshness = eval.freshness,
                distanceToManeuverMeters = interpolatedDistance,
                showReconnectingBanner = eval.showReconnectingBanner,
                dimGuidance = eval.dimGuidance,
                clearGuidance = eval.clearGuidance,
            )
        }
}
