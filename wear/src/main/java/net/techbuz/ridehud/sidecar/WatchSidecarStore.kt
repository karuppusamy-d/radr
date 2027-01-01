package net.techbuz.ridehud.sidecar

import net.techbuz.ridehud.core.hud.RadarCorridor
import net.techbuz.ridehud.core.hud.RadarRoute
import net.techbuz.ridehud.core.protocol.CorridorPayload
import net.techbuz.ridehud.core.protocol.FreshnessState
import net.techbuz.ridehud.core.protocol.SidecarConstants
import net.techbuz.ridehud.core.protocol.HapticCueDeduplicator
import net.techbuz.ridehud.core.protocol.HapticCueKey
import net.techbuz.ridehud.core.protocol.HapticCueStage
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.RidersPayload
import net.techbuz.ridehud.core.protocol.RouteMetadataPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SessionStatePayload
import net.techbuz.ridehud.core.protocol.SettingsPayload
import net.techbuz.ridehud.core.protocol.SidecarOrderingGuard
import net.techbuz.ridehud.core.protocol.SyncSnapshotPayload
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.core.protocol.ThemeTokensPayload
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchFreshnessEvaluator
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import net.techbuz.ridehud.core.protocol.WatchRider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

enum class WatchServiceDegradedReason {
    FGS_TIMEOUT,
    BACKGROUND_START_BLOCKED,
}

data class NavTickUpdate(
    val hapticCue: HapticCueStage? = null,
    val accepted: Boolean = false,
    val recoveredFromSignalLoss: Boolean = false,
)

data class WatchHudUiState(
    val activeSessionId: String? = null,
    val routeRevision: Int = 0,
    val sessionState: SessionState = SessionState.IDLE,
    val freshness: FreshnessState = FreshnessState.IDLE,
    val isPhoneReachable: Boolean = true,
    val themeId: ThemeId = ThemeId.PHOSPHOR,
    val unitSystem: UnitSystem = UnitSystem.METRIC,
    val hapticsEnabled: Boolean = true,
    val destinationLabel: String? = null,
    val maneuverType: ManeuverType = ManeuverType.UNKNOWN,
    val maneuverModifier: ManeuverModifier = ManeuverModifier.NONE,
    val maneuverId: String? = null,
    val distanceToManeuverMeters: Int? = null,
    val roadName: String? = null,
    val speedKmh: Int = 0,
    val remainingDistanceMeters: Int? = null,
    val etaEpochSeconds: Long? = null,
    val showReconnectingBanner: Boolean = false,
    val dimGuidance: Boolean = false,
    val clearGuidance: Boolean = false,
    val riderProfile: RiderProfile = RiderProfile.MOTORCYCLE,
    val hudStyle: WatchHudStyle = WatchHudStyle.CHASE_RADAR_3D,
    val mirrorHazards: Boolean = true,
    val showBuildings: Boolean = true,
    val freeRoamMap: Boolean = false,
    val screenMode: WatchScreenMode = WatchScreenMode.ALWAYS_ON,
    val settingsLoaded: Boolean = false,
    val notificationPrompted: Boolean = false,
    val serviceDegradedReason: WatchServiceDegradedReason? = null,
    val themeKey: String = ThemeCatalog.DEFAULT.id,
    val themeTokens: ThemeTokens = ThemeCatalog.DEFAULT,
    val themeChoices: List<ThemeTokens> = ThemeCatalog.BUILT_IN,
    val riderLatitude: Double? = null,
    val riderLongitude: Double? = null,
    val riderHeadingDeg: Int? = null,
    val legDistanceMeters: Int? = null,
    val route: RadarRoute? = null,
    val corridor: RadarCorridor? = null,
    // The others in a group ride. Empty as soon as nobody knows where they are.
    val riders: List<WatchRider> = emptyList(),
    val ridersInColors: Boolean = false,
) {
    val hasRiderPose: Boolean get() = riderLatitude != null && riderLongitude != null

    // Chase Radar needs a pose plus some geometry; otherwise the watch falls back to the Turn-Only HUD.
    val canDrawRadar: Boolean get() = hasRiderPose && (route != null || corridor != null)
}

// Authoritative watch-side state reducer enforcing ordering, monotonic freshness, live interpolation, and haptic dedup.
class WatchSidecarStore(
    private val monotonicClockMs: () -> Long,
) {
    private val orderingGuard = SidecarOrderingGuard()
    private val hapticDeduplicator = HapticCueDeduplicator()
    private var lastPacketElapsedRealtimeMs: Long? = null
    private var baseDistanceToManeuverMeters: Int? = null
    private var pendingRoute: RouteMetadataPayload? = null
    private var pendingCorridor: CorridorPayload? = null
    private var themeHoldUntilMs: Long = Long.MIN_VALUE
    private var lastTokensKey: String? = null
    private var screenModeEditedLocally: Boolean = false
    private var lastNavTickElapsedMs: Long? = null
    private var lastNavTickSessionId: String? = null
    internal var lastRiders: RidersPayload? = null
        private set
    private var lastRidersElapsedMs: Long = 0L

    private val _uiState = MutableStateFlow(WatchHudUiState())
    val uiState: StateFlow<WatchHudUiState> = _uiState.asStateFlow()

    @Synchronized
    fun onRouteMetadata(route: RouteMetadataPayload) {
        val currentSid = orderingGuard.currentSessionId()
        if (currentSid != null && route.sessionId != currentSid) {
            // The phone puts /route before /session, so a new session's route lands while the old sid is still current.
            pendingRoute = route
            return
        }
        if (currentSid != null && route.routeRevision < orderingGuard.currentRevision()) return
        val current = _uiState.value
        val existing = current.route
        // Reroute geometry can land before its session state, so the guard revision alone can lag the installed route.
        if (existing != null && existing.sessionId == route.sessionId && route.routeRevision < existing.revision) return
        val geometry = when {
            route.encodedPolyline.isNullOrEmpty() -> existing?.takeIf { it.sessionId == route.sessionId && it.revision == route.routeRevision }
            existing != null && existing.sessionId == route.sessionId && existing.revision == route.routeRevision -> existing
            else -> RadarRoute.decode(route.sessionId, route.routeRevision, route.encodedPolyline)
        }
        _uiState.value = current.copy(destinationLabel = route.destinationLabel, route = geometry)
    }

    @Synchronized
    fun onCorridor(payload: CorridorPayload): Boolean {
        val current = _uiState.value
        val activeSid = current.activeSessionId ?: orderingGuard.currentSessionId()
        if (activeSid != null && payload.sessionId != activeSid) {
            pendingCorridor = payload
            return false
        }
        val existing = current.corridor
        if (existing != null && existing.sessionId == payload.sessionId && payload.corridorSequence <= existing.sequence) return false
        val decoded = runCatching { RadarCorridor.fromPayload(payload) }.getOrNull() ?: return false
        _uiState.value = current.copy(corridor = decoded)
        return true
    }

    @Synchronized
    fun onThemeTokens(payload: ThemeTokensPayload) {
        val active = payload.activeTokens.sanitized()
        val choices = payload.themes.map { it.sanitized() }.distinctBy { it.id }.ifEmpty { ThemeCatalog.BUILT_IN }
        val key = payload.activeThemeKey.ifBlank { active.id }
        // Compared with the last colours, because the settings message may have switched the theme just before.
        if (key != lastTokensKey) themeHoldUntilMs = monotonicClockMs() + THEME_HOLD_MS
        lastTokensKey = key
        _uiState.value = _uiState.value.copy(
            themeKey = key,
            themeTokens = active,
            themeChoices = choices,
            themeId = ThemeCatalog.themeIdFor(key).takeIf { it != ThemeId.UNKNOWN } ?: _uiState.value.themeId,
        )
    }

    @Synchronized
    fun selectHudStyleLocally(style: WatchHudStyle) {
        if (style == WatchHudStyle.UNKNOWN) return
        _uiState.value = _uiState.value.copy(hudStyle = style)
    }

    @Synchronized
    fun setScreenMode(mode: WatchScreenMode) {
        screenModeEditedLocally = true
        _uiState.value = _uiState.value.copy(screenMode = mode)
    }

    @Synchronized
    fun applyLocalPrefs(
        unitSystem: UnitSystem? = null,
        hapticsEnabled: Boolean? = null,
        mirrorHazards: Boolean? = null,
        freeRoamMap: Boolean? = null,
    ) {
        val current = _uiState.value
        _uiState.value = current.copy(
            unitSystem = unitSystem?.takeIf { it != UnitSystem.UNKNOWN } ?: current.unitSystem,
            hapticsEnabled = hapticsEnabled ?: current.hapticsEnabled,
            mirrorHazards = mirrorHazards ?: current.mirrorHazards,
            freeRoamMap = freeRoamMap ?: current.freeRoamMap,
        )
    }

    @Synchronized
    fun applyPersistedSettings(
        settings: SettingsPayload,
        themeTokens: ThemeTokensPayload?,
        screenMode: WatchScreenMode,
        notificationPrompted: Boolean,
    ) {
        onSettings(settings)
        themeTokens?.let { onThemeTokens(it) }
        // Saved colours are not a change the phone just made, so its first message still counts.
        themeHoldUntilMs = Long.MIN_VALUE
        _uiState.value = _uiState.value.copy(
            screenMode = if (screenModeEditedLocally) _uiState.value.screenMode else screenMode,
            notificationPrompted = notificationPrompted,
            settingsLoaded = true,
        )
    }

    @Synchronized
    fun markSettingsLoaded() {
        _uiState.value = _uiState.value.copy(settingsLoaded = true)
    }

    @Synchronized
    fun setNotificationPrompted(prompted: Boolean) {
        _uiState.value = _uiState.value.copy(notificationPrompted = prompted)
    }

    @Synchronized
    fun setServiceDegradedReason(reason: WatchServiceDegradedReason?) {
        _uiState.value = _uiState.value.copy(serviceDegradedReason = reason)
    }

    @Synchronized
    fun onSettings(settings: SettingsPayload) {
        val resolvedTheme = if (settings.themeId == ThemeId.UNKNOWN) _uiState.value.themeId else settings.themeId
        val resolvedUnits = if (settings.unitSystem == UnitSystem.UNKNOWN) _uiState.value.unitSystem else settings.unitSystem
        val current = _uiState.value
        _uiState.value = current.copy(
            unitSystem = resolvedUnits,
            hapticsEnabled = settings.hapticsEnabled,
            riderProfile = settings.riderProfile.takeIf { it != RiderProfile.UNKNOWN } ?: current.riderProfile,
            hudStyle = settings.hudStyle.takeIf { it != WatchHudStyle.UNKNOWN } ?: current.hudStyle,
            mirrorHazards = settings.mirrorHazards,
            showBuildings = settings.showBuildings,
            freeRoamMap = settings.freeRoamMap,
        )
        applyThemeIdLocked(resolvedTheme)
    }

    // Legacy phones only send a ThemeId; switch tokens unless the active key already maps to that id.
    private fun applyThemeIdLocked(themeId: ThemeId) {
        if (themeId == ThemeId.UNKNOWN) return
        // Ticks the phone queued before the theme changed still carry the old id; do not flash back to it.
        if (monotonicClockMs() < themeHoldUntilMs) return
        val current = _uiState.value
        if (themeId == ThemeId.CUSTOM || ThemeCatalog.themeIdFor(current.themeKey) == themeId) {
            _uiState.value = current.copy(themeId = themeId)
            return
        }
        val tokens = ThemeCatalog.forThemeId(themeId)
        _uiState.value = current.copy(themeId = themeId, themeKey = tokens.id, themeTokens = tokens)
    }

    @Synchronized
    fun onSessionState(session: SessionStatePayload) {
        // Same-revision unsequenced active session payloads must never resurrect terminal ARRIVED or IDLE states.
        if (session.state.isActiveSession() && isTerminalLocked(session.sessionId, session.routeRevision)) return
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
                maneuverId = null,
                distanceToManeuverMeters = null,
                roadName = null,
                speedKmh = 0,
                remainingDistanceMeters = null,
                etaEpochSeconds = null,
                destinationLabel = null,
                riderLatitude = null,
                riderLongitude = null,
                riderHeadingDeg = null,
                legDistanceMeters = null,
                route = null,
                corridor = null,
                serviceDegradedReason = null,
            )
        } else {
            val previous = _uiState.value
            val sessionChanged = previous.activeSessionId != null && previous.activeSessionId != session.sessionId
            _uiState.value = previous.copy(
                activeSessionId = session.sessionId,
                routeRevision = session.routeRevision,
                sessionState = session.state,
                route = previous.route?.takeIf { it.sessionId == session.sessionId },
                corridor = previous.corridor?.takeIf { it.sessionId == session.sessionId },
                riderLatitude = previous.riderLatitude.takeUnless { sessionChanged },
                riderLongitude = previous.riderLongitude.takeUnless { sessionChanged },
                riderHeadingDeg = previous.riderHeadingDeg.takeUnless { sessionChanged },
                serviceDegradedReason = if (session.state == SessionState.ARRIVED) null else previous.serviceDegradedReason,
            )
            pendingRoute?.takeIf { it.sessionId == session.sessionId }?.let {
                pendingRoute = null
                onRouteMetadata(it)
            }
            pendingCorridor?.takeIf { it.sessionId == session.sessionId }?.let {
                pendingCorridor = null
                onCorridor(it)
            }
        }
        recomputeFreshnessLocked(now)
    }

    @Synchronized
    fun onNavTick(tick: NavTickPayload, fromLiveMessage: Boolean = false): HapticCueStage? =
        onNavTickDetailed(tick, fromLiveMessage).hapticCue

    @Synchronized
    fun onNavTickDetailed(tick: NavTickPayload, fromLiveMessage: Boolean = false): NavTickUpdate {
        // Terminal ARRIVED/IDLE is final for a session revision, however late an older active tick arrives.
        if (tick.state.isActiveSession() && isTerminalLocked(tick.sessionId, tick.routeRevision)) return NavTickUpdate()
        val now = monotonicClockMs()
        val before = _uiState.value
        // NAV age catches gaps that session DataItems hid by refreshing the packet timestamp without a pose.
        val navGap = lastNavTickSessionId == tick.sessionId &&
            lastNavTickElapsedMs?.let { now - it > SidecarConstants.DELAYED_THRESHOLD_MS } == true
        val wasDegraded = before.sessionState.isActiveSession() && (
            navGap ||
                !before.isPhoneReachable ||
                before.freshness == FreshnessState.STALE ||
                before.freshness == FreshnessState.DISCONNECTED ||
                before.clearGuidance
            )
        if (!orderingGuard.acceptNavTick(tick)) return NavTickUpdate()
        lastPacketElapsedRealtimeMs = now
        lastNavTickElapsedMs = now
        lastNavTickSessionId = tick.sessionId
        baseDistanceToManeuverMeters = if (tick.state == SessionState.IDLE) null else tick.distanceToManeuverMeters

        val resolvedUnits = if (tick.unitSystem == UnitSystem.UNKNOWN) _uiState.value.unitSystem else tick.unitSystem
        val reachable = if (fromLiveMessage) true else _uiState.value.isPhoneReachable
        applyThemeIdLocked(tick.themeId)
        val idle = tick.state == SessionState.IDLE
        val previous = _uiState.value
        val sameSession = previous.activeSessionId == tick.sessionId
        val sameTurn = sameSession && previous.sessionState == tick.state && previous.routeRevision == tick.routeRevision &&
            tick.maneuverId != null && previous.maneuverId == tick.maneuverId
        val shownMeters = previous.distanceToManeuverMeters.takeIf { sameTurn }

        _uiState.value = previous.copy(
            activeSessionId = if (idle) null else tick.sessionId,
            routeRevision = tick.routeRevision,
            sessionState = tick.state,
            isPhoneReachable = reachable,
            unitSystem = resolvedUnits,
            // Keep the last pose when a tick omits it (legacy phone or GPS gap) so the radar does not blink.
            riderLatitude = if (idle) null else tick.latitude ?: previous.riderLatitude.takeIf { sameSession },
            riderLongitude = if (idle) null else tick.longitude ?: previous.riderLongitude.takeIf { sameSession },
            riderHeadingDeg = if (idle) null else tick.headingDeg ?: previous.riderHeadingDeg.takeIf { sameSession },
            legDistanceMeters = if (idle) null else tick.legDistanceMeters,
            route = if (idle) null else previous.route?.takeIf { it.sessionId == tick.sessionId && it.revision >= tick.routeRevision },
            corridor = if (idle) null else previous.corridor?.takeIf { it.sessionId == tick.sessionId },
            maneuverType = if (tick.state == SessionState.IDLE) ManeuverType.UNKNOWN else tick.maneuverType,
            maneuverModifier = if (tick.state == SessionState.IDLE) ManeuverModifier.NONE else tick.maneuverModifier,
            maneuverId = if (idle) null else tick.maneuverId,
            distanceToManeuverMeters = if (tick.state == SessionState.IDLE) null else tick.distanceToManeuverMeters?.let { steadyCountdown(it, shownMeters, tick.speedKmh) },
            roadName = if (idle) null else tick.roadName,
            speedKmh = if (tick.state == SessionState.IDLE) 0 else tick.speedKmh,
            remainingDistanceMeters = if (tick.state == SessionState.IDLE) null else tick.remainingDistanceMeters,
            etaEpochSeconds = if (tick.state == SessionState.IDLE) null else tick.etaEpochSeconds,
            serviceDegradedReason = if (idle || tick.state == SessionState.ARRIVED) null else previous.serviceDegradedReason,
        )

        if (!idle) {
            pendingRoute?.takeIf { it.sessionId == tick.sessionId }?.let {
                pendingRoute = null
                onRouteMetadata(it)
            }
            pendingCorridor?.takeIf { it.sessionId == tick.sessionId }?.let {
                pendingCorridor = null
                onCorridor(it)
            }
        }

        val evaluation = recomputeFreshnessLocked(now)
        val maneuverId = tick.maneuverId
        val cue = if (!_uiState.value.hapticsEnabled || !evaluation.allowHaptics || maneuverId == null) {
            null
        } else {
            val key = HapticCueKey(
                sessionId = tick.sessionId,
                routeRevision = tick.routeRevision,
                maneuverId = maneuverId,
                cueStage = tick.hapticCue,
            )
            if (hapticDeduplicator.shouldFire(key)) tick.hapticCue else null
        }
        return NavTickUpdate(
            hapticCue = cue,
            accepted = true,
            recoveredFromSignalLoss = wasDegraded && tick.state.isActiveSession(),
        )
    }

    // Riders of another session are of no use: the phone sends them again with its next tick.
    @Synchronized
    fun onRiders(payload: RidersPayload) {
        val current = _uiState.value
        if (payload.sessionId != current.activeSessionId || !current.sessionState.isActiveSession()) return
        if (lastRiders?.let { it.sessionId == payload.sessionId && payload.sequenceNumber <= it.sequenceNumber } == true) return
        lastRiders = payload
        lastRidersElapsedMs = monotonicClockMs()
        showRidersLocked(lastRidersElapsedMs)
    }

    // By itself and not with the phone's state, because messages with riders can stop while ticks still come.
    private fun showRidersLocked(nowMs: Long) {
        val current = _uiState.value
        val ageMs = nowMs - lastRidersElapsedMs
        val last = lastRiders?.takeIf { it.sessionId == current.activeSessionId && current.sessionState.isActiveSession() && ageMs <= SidecarConstants.RIDERS_GONE_MS }
        // Only the count is still needed then, and no place is kept.
        if (last == null) lastRiders = lastRiders?.copy(riders = emptyList())
        val riders = last?.riders.orEmpty().let { all -> if (ageMs > SidecarConstants.RIDERS_OLD_MS) all.map { it.copy(isOld = true, headingDeg = null) } else all }
        _uiState.value = current.copy(riders = riders, ridersInColors = last?.inColors == true)
    }

    @Synchronized
    fun onSyncSnapshot(snapshot: SyncSnapshotPayload): HapticCueStage? {
        _uiState.value = _uiState.value.copy(isPhoneReachable = true)
        snapshot.settings?.let { onSettings(it) }
        snapshot.themeTokens?.let { onThemeTokens(it) }
        val sameSessionAndRevision =
            orderingGuard.currentSessionId() == snapshot.session.sessionId &&
                orderingGuard.currentRevision() == snapshot.session.routeRevision
        val nav = snapshot.nav
        val navOlderThanApplied = sameSessionAndRevision &&
            nav != null &&
            nav.sessionId == snapshot.session.sessionId &&
            nav.routeRevision == snapshot.session.routeRevision &&
            nav.sequenceNumber < orderingGuard.lastAppliedSequence()
        if (snapshot.session.state.isActiveSession() && isTerminalLocked(snapshot.session.sessionId, snapshot.session.routeRevision)) {
            return null
        }
        if (navOlderThanApplied && snapshot.session.state != SessionState.IDLE) {
            // A newer live tick overtook this reply: keep its pose and state, but still take the geometry.
            snapshot.route?.let { onRouteMetadata(it) }
            snapshot.corridor?.let { onCorridor(it) }
            return null
        }
        onSessionState(snapshot.session)
        snapshot.route?.let { onRouteMetadata(it) }
        snapshot.corridor?.let { onCorridor(it) }
        // Never let a historical nav snapshot resurrect an IDLE session.
        if (snapshot.session.state == SessionState.IDLE) return null
        return nav?.let { onNavTick(it, fromLiveMessage = true) }
    }

    private fun isTerminalLocked(sessionId: String, routeRevision: Int): Boolean =
        orderingGuard.currentSessionId() == sessionId &&
            orderingGuard.currentRevision() == routeRevision &&
            !_uiState.value.sessionState.isActiveSession()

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
                steadyCountdown((baseDist - traveledMeters).coerceAtLeast(0), current.distanceToManeuverMeters, current.speedKmh)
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
            showRidersLocked(nowElapsedRealtimeMs)
        }

    // The countdown runs ahead when a position arrives late, so wait for the rider to catch up instead of counting up again.
    private fun steadyCountdown(meters: Int, shown: Int?, speedKmh: Int): Int {
        val furthestAhead = (speedKmh.coerceAtLeast(0) / 3.6 * SidecarConstants.LIVE_THRESHOLD_MS / 1000.0).roundToInt()
        return if (shown != null && meters - shown in 1..furthestAhead) shown else meters
    }

    private companion object {
        const val THEME_HOLD_MS = 4_000L
    }
}
