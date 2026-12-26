package com.radr.app.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.CompactButton
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.radr.app.R
import com.radr.app.presentation.radar.AmbientLegProgress
import com.radr.core.hud.ChaseRadarCanvas
import com.radr.app.presentation.radar.HudTone
import com.radr.app.presentation.radar.ManeuverPill
import com.radr.app.presentation.radar.NorthPip
import com.radr.app.presentation.radar.PerimeterProgress
import com.radr.core.hud.RadarPose
import com.radr.app.presentation.radar.StatusPill
import com.radr.app.presentation.radar.TelemetryPill
import com.radr.app.presentation.radar.ambientShift
import com.radr.core.hud.AmbientInk
import com.radr.core.hud.AmbientRoute
import com.radr.app.presentation.theme.RadrWearTheme
import com.radr.core.hud.White
import com.radr.core.hud.RadarHudMath
import com.radr.core.hud.ManeuverArrowIcon
import com.radr.core.hud.RadarScene
import com.radr.app.sidecar.WatchHudUiState
import com.radr.core.protocol.FreshnessState
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.ThemeTokens
import com.radr.core.protocol.UnitSystem
import com.radr.core.protocol.WatchHudStyle
import com.radr.core.protocol.withSide
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.delay
import kotlin.math.atan2
import kotlin.math.hypot

internal const val POSE_SNAP_DISTANCE_M = 80f
private const val LOCK_NOTICE_MS = 2_000L

// Snaps large reconnect jumps immediately instead of animating the map across blocks.
internal fun shouldSnapPose(from: RadarPose, to: RadarPose, isAmbient: Boolean): Boolean =
    isAmbient || hypot(to.x - from.x, to.y - from.y) >= POSE_SNAP_DISTANCE_M

class WatchHudActions(
    // Completes with false when the phone does not answer, and then the old theme stays.
    val onUseTheme: (ThemeTokens) -> Deferred<Boolean> = { CompletableDeferred(true) },
    val onCycleHudStyle: () -> Unit = {},
    val onNextScreenMode: () -> Unit = {},
    val onToggleFreeRoam: (Boolean) -> Unit = {},
    val onToggleHaptics: (Boolean) -> Unit = {},
    val onToggleUnits: () -> Unit = {},
    val onToggleMirrorHazards: (Boolean) -> Unit = {},
    val onConfirmStop: (String) -> Unit = {},
    val onEnableNotifications: () -> Unit = {},
    val onResumeService: () -> Unit = {},
)

@Composable
fun WatchHudApp(
    state: WatchHudUiState,
    isAmbient: Boolean,
    isRound: Boolean,
    actions: WatchHudActions,
    notificationsGranted: Boolean = true,
) {
    RadrWearTheme(tokens = state.themeTokens, ambient = isAmbient) {
        AppScaffold {
            var controlsOpen by rememberSaveable { mutableStateOf(false) }
            var prefsOpen by rememberSaveable { mutableStateOf(false) }
            var themesOpen by rememberSaveable { mutableStateOf(false) }
            var themeListOpen by rememberSaveable { mutableStateOf(false) }
            var confirmStop by remember { mutableStateOf(false) }
            val sid = state.activeSessionId
            val motionLocked = rememberMotionLocked(state)
            fun openThemes() {
                themeListOpen = false
                themesOpen = true
            }
            LaunchedEffect(motionLocked, isAmbient) {
                // A dimmed screen may stay that way for the whole ride, so it must not come back to half a choice.
                if (motionLocked || isAmbient) themesOpen = false
                if (motionLocked) {
                    controlsOpen = false
                    prefsOpen = false
                }
            }
            val showThemes = themesOpen && !isAmbient && !motionLocked
            val showPrefs = !showThemes && prefsOpen && !isAmbient && !motionLocked
            val showControls = !showThemes && !showPrefs && controlsOpen && !isAmbient && !motionLocked && sid != null && state.sessionState.isActiveSession()
            BackHandler(enabled = showThemes || showPrefs || showControls) {
                when {
                    showThemes && themeListOpen -> themeListOpen = false
                    showThemes -> themesOpen = false
                    showPrefs -> prefsOpen = false
                    else -> controlsOpen = false
                }
            }

            when {
                showThemes -> ThemeSwitcherScreen(
                    state = state,
                    isRound = isRound,
                    listOpen = themeListOpen,
                    onListOpen = { themeListOpen = it },
                    onUse = actions.onUseTheme,
                    onDone = {
                        themesOpen = false
                        prefsOpen = false
                        controlsOpen = false
                    },
                )

                showPrefs -> WatchPreferencesScreen(
                    state = state,
                    notificationsGranted = notificationsGranted,
                    actions = actions,
                    isRound = isRound,
                    onOpenThemes = ::openThemes,
                    onBack = { prefsOpen = false },
                )

                showControls -> HudControlsScreen(
                    state = state,
                    notificationsGranted = notificationsGranted,
                    isRound = isRound,
                    onOpenThemes = ::openThemes,
                    onCycleHudStyle = actions.onCycleHudStyle,
                    onOpenPreferences = { prefsOpen = true },
                    onNextScreenMode = actions.onNextScreenMode,
                    onEnableNotifications = actions.onEnableNotifications,
                    onStop = { confirmStop = true },
                    onBack = { controlsOpen = false },
                )

                else -> HudScreen(
                    state = state,
                    isAmbient = isAmbient,
                    isRound = isRound,
                    motionLocked = motionLocked,
                    notificationsGranted = notificationsGranted,
                    onOpenControls = { controlsOpen = true },
                    onOpenPreferences = { prefsOpen = true },
                    onEnableNotifications = actions.onEnableNotifications,
                    onResumeService = actions.onResumeService,
                    onOpenThemes = ::openThemes,
                    onStop = { confirmStop = true },
                    onDone = { sid?.let(actions.onConfirmStop) },
                )
            }

            val isFreeRoam = state.sessionState == SessionState.FREE_ROAM
            AlertDialog(
                visible = confirmStop && sid != null && !isAmbient,
                onDismissRequest = { confirmStop = false },
                title = { Text(if (isFreeRoam) "Stop free-roam?" else "End navigation?") },
                text = {
                    Text(
                        if (isFreeRoam) {
                            "Stops streaming the live minimap from your phone."
                        } else {
                            "The phone ends this ride and clears the watch HUD."
                        },
                    )
                },
                confirmButton = {
                    AlertDialogDefaults.ConfirmButton(onClick = {
                        confirmStop = false
                        controlsOpen = false
                        prefsOpen = false
                        if (isFreeRoam) {
                            actions.onToggleFreeRoam(false)
                        } else {
                            sid?.let(actions.onConfirmStop)
                        }
                    })
                },
                dismissButton = { AlertDialogDefaults.DismissButton(onClick = { confirmStop = false }) },
            )
        }
    }
}

@Composable
private fun HudScreen(
    state: WatchHudUiState,
    isAmbient: Boolean,
    isRound: Boolean,
    motionLocked: Boolean,
    notificationsGranted: Boolean,
    onOpenControls: () -> Unit,
    onOpenPreferences: () -> Unit,
    onEnableNotifications: () -> Unit,
    onResumeService: () -> Unit,
    onOpenThemes: () -> Unit,
    onStop: () -> Unit,
    onDone: () -> Unit,
) {
    val active = state.sessionState.isActiveSession()
    val radarScene = remember(state.route, state.corridor) { RadarScene.build(state.route, state.corridor) }
    val showsRadar = state.hudStyle != WatchHudStyle.TURN_ONLY && state.canDrawRadar && radarScene != null
    var lockNotices by remember { mutableIntStateOf(0) }
    LaunchedEffect(lockNotices, motionLocked) {
        if (lockNotices == 0) return@LaunchedEffect
        if (motionLocked) delay(LOCK_NOTICE_MS)
        lockNotices = 0
    }
    val showsClock = !active || (isAmbient && !showsRadar)
    // The HUD carries its own ETA/speed, so the clock is hidden while riding to keep the top pill clear.
    ScreenScaffold(timeText = if (showsClock) null else ({})) { _ ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .ambientShift(isAmbient && active)
                .clickable(
                    enabled = active && !isAmbient,
                    onClickLabel = if (motionLocked) "Ride controls open when you stop" else "Show ride controls",
                    onClick = {
                        if (state.serviceDegradedReason != null) onResumeService()
                        if (motionLocked) lockNotices += 1 else onOpenControls()
                    },
                ),
        ) {
            when {
                state.sessionState == SessionState.IDLE -> IdleHud(
                    state = state,
                    isAmbient = isAmbient,
                    notificationsGranted = notificationsGranted,
                    onEnableNotifications = onEnableNotifications,
                    onOpenPreferences = onOpenPreferences,
                )
                state.sessionState == SessionState.ARRIVED -> ArrivedHud(state, isAmbient, onDone)
                state.clearGuidance -> SignalLostHud(isAmbient)
                showsRadar && radarScene != null -> RadarHud(state, radarScene, isAmbient, isRound)
                state.sessionState == SessionState.FREE_ROAM ->
                    FreeRoamFallbackHud(state, isAmbient, motionLocked, onOpenPreferences)
                else -> TurnOnlyHud(state, isAmbient, motionLocked, onOpenThemes, onStop)
            }
            if (lockNotices > 0 && !isAmbient) {
                StatusPill("Stop to open the menu", HudTone.WARN, modifier = Modifier.align(Alignment.Center))
            }
        }
    }
}

internal fun statusFor(state: WatchHudUiState): Pair<String, HudTone>? = when {
    state.freshness == FreshnessState.GPS_UNAVAILABLE || state.sessionState == SessionState.GPS_UNAVAILABLE -> "GPS lost" to HudTone.DANGER
    state.showReconnectingBanner || state.freshness == FreshnessState.DISCONNECTED -> "Reconnecting..." to HudTone.DANGER
    state.serviceDegradedReason != null -> "HUD paused - tap to resume" to HudTone.WARN
    state.sessionState == SessionState.OFF_ROUTE -> "Off route - waiting for signal" to HudTone.WARN
    state.sessionState == SessionState.REROUTING -> "Rerouting..." to HudTone.WARN
    state.freshness == FreshnessState.DELAYED -> "Delayed" to HudTone.WARN
    else -> null
}

// Short enough for the always-on screen, where frozen guidance would pass for live.
internal fun ambientNotice(state: WatchHudUiState): String? = when {
    state.freshness == FreshnessState.GPS_UNAVAILABLE || state.sessionState == SessionState.GPS_UNAVAILABLE -> "GPS lost"
    state.showReconnectingBanner || state.freshness == FreshnessState.DISCONNECTED -> "Reconnecting"
    state.serviceDegradedReason != null -> "HUD paused"
    state.sessionState == SessionState.OFF_ROUTE -> "Off route"
    state.sessionState == SessionState.REROUTING -> "Rerouting"
    else -> null
}

private fun isDimmed(state: WatchHudUiState): Boolean =
    state.dimGuidance || state.freshness == FreshnessState.GPS_UNAVAILABLE || state.sessionState == SessionState.OFF_ROUTE

private fun distanceText(state: WatchHudUiState): String =
    state.distanceToManeuverMeters?.let { HudFormatters.distance(it, state.unitSystem) }
        ?: HudFormatters.maneuverLabel(state.maneuverType, state.maneuverModifier, state.sessionState)

@Composable
private fun RadarHud(state: WatchHudUiState, scene: RadarScene, isAmbient: Boolean, isRound: Boolean) {
    val lat = state.riderLatitude ?: return
    val lon = state.riderLongitude ?: return
    val riderX = scene.riderX(lon)
    val riderY = scene.riderY(lat)
    // Without a GPS bearing (stopped or legacy phone) face along the route so the next turn stays ahead.
    val heading = state.riderHeadingDeg?.toFloat() ?: scene.remainingRoute(riderX, riderY).let { slice ->
        if (slice.isEmpty) 0f else Math.toDegrees(atan2((slice.xs[1] - slice.xs[0]).toDouble(), (slice.ys[1] - slice.ys[0]).toDouble())).toFloat()
    }
    val animator = rememberPoseAnimator(scene, RiderPosition(lat, lon, heading), isAmbient)

    val isFreeRoam = state.sessionState == SessionState.FREE_ROAM
    val accent = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.primary
    val status = statusFor(state)
    val progress = if (isFreeRoam) null else RadarHudMath.legProgress(state.distanceToManeuverMeters, state.legDistanceMeters)
    // The M3 indicator observes its lambda as snapshot state; a captured plain Float would freeze the arc at its first value.
    val progressState = rememberUpdatedState(progress ?: 0f)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        ChaseRadarCanvas(
            scene = scene,
            pose = { animator.current.inScene(scene) },
            speedKmh = state.speedKmh,
            style = state.hudStyle,
            tokens = state.themeTokens,
            showBuildings = state.showBuildings,
            showHazards = state.mirrorHazards,
            ambient = isAmbient,
            dimmed = isDimmed(state),
            isRound = isRound,
            modifier = Modifier.fillMaxSize(),
        )
        if (!isAmbient) {
            if (progress != null && state.freshness == FreshnessState.LIVE) {
                PerimeterProgress(progress = { progressState.value }, isRound = isRound, color = accent)
            }
            NorthPip(headingDeg = { animator.current.headingDeg }, isRound = isRound)
        }
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = maxHeight * 0.12f)
                .fillMaxWidth(0.74f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            when {
                isFreeRoam && isAmbient -> {
                    Text("FREE ROAM", color = AmbientInk, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
                isFreeRoam -> {
                    StatusPill(text = status?.first ?: "FREE ROAM", tone = status?.second ?: HudTone.NORMAL)
                }
                // Always-on writes the next turn below the map instead.
                isAmbient -> Unit
                else -> {
                    ManeuverPill(
                        maneuverType = state.maneuverType.withSide(state.maneuverModifier),
                        distanceText = distanceText(state),
                        roadName = state.roadName,
                        accent = accent,
                        tone = status?.second ?: HudTone.NORMAL,
                    )
                    status?.let { (text, tone) -> StatusPill(text, tone) }
                }
            }
        }
        if (isAmbient) {
            val notice = ambientNotice(state)
            if (progress != null && notice == null) AmbientLegProgress(progress)
            Box(
                modifier = Modifier.align(Alignment.TopCenter).padding(top = maxHeight * 0.64f),
                contentAlignment = Alignment.TopCenter,
            ) {
                when {
                    notice != null -> Text(notice, color = AmbientRoute, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    !isFreeRoam -> AmbientManeuver(state)
                }
            }
        } else {
            TelemetryPill(
                text = HudFormatters.telemetry(state.speedKmh, state.unitSystem, if (isFreeRoam) null else state.etaEpochSeconds),
                accent = accent,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = maxHeight * 0.1f),
            )
        }
    }
}

@Composable
private fun FreeRoamFallbackHud(
    state: WatchHudUiState,
    isAmbient: Boolean,
    motionLocked: Boolean,
    onOpenPreferences: () -> Unit,
) {
    val accent = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.primary
    val status = statusFor(state)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 22.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (!isAmbient) status?.let { (text, tone) -> StatusPill(text, tone) }
        Text("FREE ROAM", color = accent, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text(
            text = HudFormatters.speed(state.speedKmh, state.unitSystem),
            color = if (isAmbient) AmbientInk else White,
            style = MaterialTheme.typography.numeralSmall,
            maxLines = 1,
        )
        if (!isAmbient) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (state.hudStyle == WatchHudStyle.TURN_ONLY) {
                    "Switch to Chase Radar in Prefs to show roads"
                } else {
                    "Waiting for phone GPS & offline map corridor..."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyExtraSmall,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
            if (state.hudStyle == WatchHudStyle.TURN_ONLY && !motionLocked) {
                Spacer(Modifier.height(6.dp))
                CompactButton(onClick = onOpenPreferences, label = { Text("PREFS") })
            }
        }
    }
}

@Composable
private fun AmbientManeuver(state: WatchHudUiState) {
    val distance = state.distanceToManeuverMeters?.let { HudFormatters.distance(it, state.unitSystem) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ManeuverArrowIcon(state.maneuverType.withSide(state.maneuverModifier), color = AmbientRoute, isAmbient = false, modifier = Modifier.size(36.dp))
        if (distance == null) {
            Text(distanceText(state), color = AmbientRoute, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        } else {
            Column(modifier = Modifier.clearAndSetSemantics { contentDescription = distance }) {
                Text(distance.substringBeforeLast(' '), color = AmbientRoute, style = MaterialTheme.typography.numeralExtraSmall, maxLines = 1)
                Text(distance.substringAfterLast(' '), color = AmbientRoute, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
    }
}

@Composable
private fun TurnOnlyHud(state: WatchHudUiState, isAmbient: Boolean, motionLocked: Boolean, onOpenThemes: () -> Unit, onStop: () -> Unit) {
    val accent = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.primary
    val alpha = if (isDimmed(state) && !isAmbient) 0.45f else 1f
    val status = statusFor(state)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 22.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (!isAmbient) status?.let { (text, tone) -> StatusPill(text, tone) }
        val notice = if (isAmbient) ambientNotice(state) else null
        if (notice != null) {
            Text(notice, color = AmbientInk, style = MaterialTheme.typography.titleLarge, maxLines = 1)
            return@Column
        }
        ManeuverArrowIcon(
            maneuverType = state.maneuverType.withSide(state.maneuverModifier),
            color = (if (isAmbient) AmbientRoute else accent).copy(alpha = alpha),
            isAmbient = isAmbient,
            modifier = Modifier.size(if (isAmbient) 40.dp else 52.dp),
        )
        Text(
            text = distanceText(state),
            color = (if (isAmbient) AmbientRoute else White).copy(alpha = alpha),
            style = MaterialTheme.typography.numeralSmall,
            maxLines = 1,
        )
        state.roadName?.let { road ->
            Text(
                text = road,
                color = accent.copy(alpha = alpha),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!isAmbient) {
            Text(
                text = HudFormatters.telemetry(state.speedKmh, state.unitSystem, state.etaEpochSeconds),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!motionLocked) CompactButton(onClick = onOpenThemes, label = { Text("THEME") })
                CompactButton(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                    label = { Text("STOP") },
                )
            }
        }
    }
}

@Composable
private fun IdleHud(
    state: WatchHudUiState,
    isAmbient: Boolean,
    notificationsGranted: Boolean,
    onEnableNotifications: () -> Unit,
    onOpenPreferences: () -> Unit,
) {
    val accent = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.primary
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (!isAmbient && notificationsGranted) {
            Image(
                painter = painterResource(R.drawable.ic_radr_apex),
                contentDescription = null,
                modifier = Modifier.size(32.dp),
            )
        }
        Text("RADR READY", color = accent, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1)
        Spacer(Modifier.height(2.dp))
        Text(
            "Start route on phone",
            color = if (isAmbient) AmbientInk else White,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
        )
        if (!isAmbient) {
            Spacer(Modifier.height(2.dp))
            Text(
                "${HudFormatters.hudStyle(state.hudStyle)} | ${HudFormatters.profile(state.riderProfile)}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!notificationsGranted) {
                Spacer(Modifier.height(4.dp))
                Text(
                    "Notifications off - AOD may close HUD",
                    color = MaterialTheme.colorScheme.tertiary,
                    style = MaterialTheme.typography.bodyExtraSmall,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CompactButton(onClick = onEnableNotifications, label = { Text("ENABLE") })
                    CompactButton(
                        onClick = onOpenPreferences,
                        colors = ButtonDefaults.filledTonalButtonColors(),
                        label = { Text("PREFS") },
                    )
                }
            } else {
                Spacer(Modifier.height(6.dp))
                CompactButton(
                    onClick = onOpenPreferences,
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    label = { Text("PREFS") },
                )
            }
        }
    }
}

@Composable
private fun ArrivedHud(state: WatchHudUiState, isAmbient: Boolean, onDone: () -> Unit) {
    val accent = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.primary
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        ManeuverArrowIcon(ManeuverType.ARRIVE, color = accent, isAmbient = isAmbient, modifier = Modifier.size(40.dp))
        Text("ARRIVED", color = accent, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        state.destinationLabel?.let {
            Text(
                it,
                color = if (isAmbient) AmbientInk else White,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
        if (!isAmbient && state.activeSessionId != null) {
            Spacer(Modifier.height(6.dp))
            CompactButton(onClick = onDone, label = { Text("DONE") })
        }
    }
}

@Composable
private fun SignalLostHud(isAmbient: Boolean) {
    val ink = if (isAmbient) AmbientInk else White
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            "Reconnecting...",
            color = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.tertiary,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
        )
        Text("SIGNAL LOST", color = ink, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (!isAmbient) {
            Text(
                "Obsolete turn cleared. Haptics suppressed.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyExtraSmall,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun HudControlsScreen(
    state: WatchHudUiState,
    notificationsGranted: Boolean,
    isRound: Boolean,
    onOpenThemes: () -> Unit,
    onCycleHudStyle: () -> Unit,
    onOpenPreferences: () -> Unit,
    onNextScreenMode: () -> Unit,
    onEnableNotifications: () -> Unit,
    onStop: () -> Unit,
    onBack: () -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val isFreeRoam = state.sessionState == SessionState.FREE_ROAM
    ScreenScaffold(
        scrollState = listState,
        edgeButton = {
            EdgeButton(
                onClick = onBack,
                modifier = Modifier.scrollable(
                    listState,
                    orientation = Orientation.Vertical,
                    reverseDirection = true,
                    overscrollEffect = rememberOverscrollEffect(),
                ),
            ) {
                Text("Map")
            }
        },
    ) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(
                    modifier = Modifier.transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) {
                    Text("Ride controls", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            item {
                Button(
                    onClick = onOpenThemes,
                    icon = { ThemeIcon(state.themeTokens, state, isRound) },
                    label = { Text("Watch theme", maxLines = 1) },
                    secondaryLabel = { Text(state.themeTokens.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier
                        .transformedHeight(this, spec)
                        .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                        .fillMaxWidth(),
                )
            }
            item {
                Button(
                    onClick = onCycleHudStyle,
                    label = { Text("HUD style", maxLines = 1) },
                    secondaryLabel = { Text(HudFormatters.hudStyle(state.hudStyle), maxLines = 1) },
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier
                        .transformedHeight(this, spec)
                        .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                        .fillMaxWidth(),
                )
            }
            item {
                Button(
                    onClick = onOpenPreferences,
                    label = { Text("Preferences", maxLines = 1) },
                    secondaryLabel = { Text("Synced with phone", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier
                        .transformedHeight(this, spec)
                        .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                        .fillMaxWidth(),
                )
            }
            item {
                Button(
                    onClick = onNextScreenMode,
                    label = { Text("Screen on rides", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(state.screenMode.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier
                        .transformedHeight(this, spec)
                        .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                        .fillMaxWidth(),
                )
            }
            if (!notificationsGranted) {
                item {
                    Button(
                        onClick = onEnableNotifications,
                        label = { Text("Notifications off", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = { Text("Needed for AOD", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        colors = ButtonDefaults.filledTonalButtonColors(),
                        transformation = SurfaceTransformation(spec),
                        modifier = Modifier
                            .transformedHeight(this, spec)
                            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                            .fillMaxWidth(),
                    )
                }
            }
            item {
                Button(
                    onClick = onStop,
                    label = { Text(if (isFreeRoam) "Stop free-roam" else "End ride", maxLines = 1) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier
                        .transformedHeight(this, spec)
                        .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                        .fillMaxWidth(),
                )
            }
        }
    }
}

// Bidirectional watch preferences screen synced with the phone over Sidecar v1 (/radr/v1/cmd & /radr/v1/settings).
@Composable
private fun WatchPreferencesScreen(
    state: WatchHudUiState,
    notificationsGranted: Boolean,
    actions: WatchHudActions,
    isRound: Boolean,
    onOpenThemes: () -> Unit,
    onBack: () -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(
        scrollState = listState,
        edgeButton = {
            EdgeButton(
                onClick = onBack,
                modifier = Modifier.scrollable(
                    listState,
                    orientation = Orientation.Vertical,
                    reverseDirection = true,
                    overscrollEffect = rememberOverscrollEffect(),
                ),
            ) {
                Text("Back")
            }
        },
    ) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(
                    modifier = Modifier.transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) {
                    Text("Preferences", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            item {
                SwitchButton(
                    checked = state.freeRoamMap,
                    onCheckedChange = actions.onToggleFreeRoam,
                    label = { Text("Free-roam map", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = {
                        Text(
                            if (state.freeRoamMap) "Map without nav" else "Nav only",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier
                        .transformedHeight(this, spec)
                        .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                        .fillMaxWidth(),
                )
            }
            item {
                Button(
                    onClick = onOpenThemes,
                    icon = { ThemeIcon(state.themeTokens, state, isRound) },
                    label = { Text("Watch theme", maxLines = 1) },
                    secondaryLabel = { Text(state.themeTokens.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier
                        .transformedHeight(this, spec)
                        .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                        .fillMaxWidth(),
                )
            }
            item {
                Button(
                    onClick = actions.onCycleHudStyle,
                    label = { Text("HUD style", maxLines = 1) },
                    secondaryLabel = { Text(HudFormatters.hudStyle(state.hudStyle), maxLines = 1) },
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier
                        .transformedHeight(this, spec)
                        .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                        .fillMaxWidth(),
                )
            }
            item {
                SwitchButton(
                    checked = state.hapticsEnabled,
                    onCheckedChange = actions.onToggleHaptics,
                    label = { Text("Wrist haptics", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(if (state.hapticsEnabled) "Turn pulses on" else "Muted", maxLines = 1) },
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier
                        .transformedHeight(this, spec)
                        .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                        .fillMaxWidth(),
                )
            }
            item {
                Button(
                    onClick = actions.onToggleUnits,
                    label = { Text("Units", maxLines = 1) },
                    secondaryLabel = {
                        Text(
                            if (state.unitSystem == UnitSystem.IMPERIAL) "Imperial (mi)" else "Metric (km)",
                            maxLines = 1,
                        )
                    },
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier
                        .transformedHeight(this, spec)
                        .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                        .fillMaxWidth(),
                )
            }
            item {
                SwitchButton(
                    checked = state.mirrorHazards,
                    onCheckedChange = actions.onToggleMirrorHazards,
                    label = { Text("Mirror hazards", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(if (state.mirrorHazards) "Show on radar" else "Hidden", maxLines = 1) },
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier
                        .transformedHeight(this, spec)
                        .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                        .fillMaxWidth(),
                )
            }
            item {
                Button(
                    onClick = actions.onNextScreenMode,
                    label = { Text("Screen on rides", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(state.screenMode.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    transformation = SurfaceTransformation(spec),
                    modifier = Modifier
                        .transformedHeight(this, spec)
                        .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                        .fillMaxWidth(),
                )
            }
            if (!notificationsGranted) {
                item {
                    Button(
                        onClick = actions.onEnableNotifications,
                        label = { Text("Notifications off", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = { Text("Needed for AOD", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        colors = ButtonDefaults.filledTonalButtonColors(),
                        transformation = SurfaceTransformation(spec),
                        modifier = Modifier
                            .transformedHeight(this, spec)
                            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                            .fillMaxWidth(),
                    )
                }
            }
        }
    }
}
