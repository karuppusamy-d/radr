package com.radr.app.presentation

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
                title = { Text(stringResource(if (isFreeRoam) R.string.dialog_stop_free_roam_title else R.string.dialog_end_nav_title)) },
                text = {
                    Text(
                        stringResource(
                            if (isFreeRoam) R.string.dialog_stop_free_roam_body else R.string.dialog_end_nav_body,
                        ),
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
                    onClickLabel = stringResource(
                        if (motionLocked) R.string.cd_ride_controls_locked else R.string.cd_show_ride_controls,
                    ),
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
                StatusPill(stringResource(R.string.status_stop_for_menu), HudTone.WARN, modifier = Modifier.align(Alignment.Center))
            }
        }
    }
}

internal fun statusForRes(state: WatchHudUiState): Pair<Int, HudTone>? = when {
    state.freshness == FreshnessState.GPS_UNAVAILABLE || state.sessionState == SessionState.GPS_UNAVAILABLE ->
        R.string.status_gps_lost to HudTone.DANGER
    state.showReconnectingBanner || state.freshness == FreshnessState.DISCONNECTED ->
        R.string.status_reconnecting to HudTone.DANGER
    state.serviceDegradedReason != null ->
        R.string.status_hud_paused_tap to HudTone.WARN
    state.sessionState == SessionState.OFF_ROUTE ->
        R.string.status_off_route_waiting to HudTone.WARN
    state.sessionState == SessionState.REROUTING ->
        R.string.status_rerouting to HudTone.WARN
    state.freshness == FreshnessState.DELAYED ->
        R.string.status_delayed to HudTone.WARN
    else -> null
}

// Short enough for the always-on screen, where frozen guidance would pass for live.
@StringRes
internal fun ambientNoticeRes(state: WatchHudUiState): Int? = when {
    state.freshness == FreshnessState.GPS_UNAVAILABLE || state.sessionState == SessionState.GPS_UNAVAILABLE ->
        R.string.status_gps_lost
    state.showReconnectingBanner || state.freshness == FreshnessState.DISCONNECTED ->
        R.string.ambient_reconnecting
    state.serviceDegradedReason != null ->
        R.string.ambient_hud_paused
    state.sessionState == SessionState.OFF_ROUTE ->
        R.string.ambient_off_route
    state.sessionState == SessionState.REROUTING ->
        R.string.ambient_rerouting
    else -> null
}

@Composable
private fun resolvedStatus(state: WatchHudUiState): Pair<String, HudTone>? =
    statusForRes(state)?.let { (res, tone) -> stringResource(res) to tone }

private fun isDimmed(state: WatchHudUiState): Boolean =
    state.dimGuidance || state.freshness == FreshnessState.GPS_UNAVAILABLE || state.sessionState == SessionState.OFF_ROUTE

@Composable
private fun distanceText(state: WatchHudUiState): String {
    val context = LocalContext.current
    return state.distanceToManeuverMeters?.let { HudFormatters.distance(context, it, state.unitSystem) }
        ?: stringResource(HudFormatters.maneuverLabelRes(state.maneuverType, state.maneuverModifier, state.sessionState))
}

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

    val context = LocalContext.current
    val isFreeRoam = state.sessionState == SessionState.FREE_ROAM
    val accent = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.primary
    val status = resolvedStatus(state)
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
                    Text(
                        stringResource(R.string.hud_free_roam_badge),
                        color = AmbientInk,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                isFreeRoam -> {
                    StatusPill(text = status?.first ?: stringResource(R.string.hud_free_roam_badge), tone = status?.second ?: HudTone.NORMAL)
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
            val notice = ambientNoticeRes(state)?.let { stringResource(it) }
            if (progress != null && notice == null) AmbientLegProgress(progress)
            Box(
                modifier = Modifier.align(Alignment.TopCenter).padding(top = maxHeight * 0.64f),
                contentAlignment = Alignment.TopCenter,
            ) {
                when {
                    notice != null -> Text(notice, color = AmbientRoute, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    !isFreeRoam -> AmbientManeuver(state)
                }
            }
        } else {
            TelemetryPill(
                text = HudFormatters.telemetry(context, state.speedKmh, state.unitSystem, if (isFreeRoam) null else state.etaEpochSeconds),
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
    val context = LocalContext.current
    val accent = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.primary
    val status = resolvedStatus(state)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 22.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (!isAmbient) status?.let { (text, tone) -> StatusPill(text, tone) }
        Text(
            stringResource(R.string.hud_free_roam_badge),
            color = accent,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = HudFormatters.speed(context, state.speedKmh, state.unitSystem),
            color = if (isAmbient) AmbientInk else White,
            style = MaterialTheme.typography.numeralSmall,
            maxLines = 1,
        )
        if (!isAmbient) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(
                    if (state.hudStyle == WatchHudStyle.TURN_ONLY) {
                        R.string.free_roam_switch_radar
                    } else {
                        R.string.free_roam_waiting_map
                    },
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyExtraSmall,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (state.hudStyle == WatchHudStyle.TURN_ONLY && !motionLocked) {
                Spacer(Modifier.height(6.dp))
                CompactButton(
                    onClick = onOpenPreferences,
                    label = { Text(stringResource(R.string.action_prefs), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
    }
}

@Composable
private fun AmbientManeuver(state: WatchHudUiState) {
    val context = LocalContext.current
    val meters = state.distanceToManeuverMeters
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ManeuverArrowIcon(state.maneuverType.withSide(state.maneuverModifier), color = AmbientRoute, isAmbient = false, modifier = Modifier.size(36.dp))
        if (meters == null) {
            Text(
                stringResource(HudFormatters.maneuverLabelRes(state.maneuverType, state.maneuverModifier, state.sessionState)),
                color = AmbientRoute,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            val parts = HudFormatters.distanceParts(context, meters, state.unitSystem)
            val spoken = HudFormatters.distance(context, meters, state.unitSystem)
            Column(modifier = Modifier.clearAndSetSemantics { contentDescription = spoken }) {
                Text(parts.value, color = AmbientRoute, style = MaterialTheme.typography.numeralExtraSmall, maxLines = 1)
                Text(parts.unit, color = AmbientRoute, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
    }
}

@Composable
private fun TurnOnlyHud(state: WatchHudUiState, isAmbient: Boolean, motionLocked: Boolean, onOpenThemes: () -> Unit, onStop: () -> Unit) {
    val context = LocalContext.current
    val accent = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.primary
    val alpha = if (isDimmed(state) && !isAmbient) 0.45f else 1f
    val status = resolvedStatus(state)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 22.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (!isAmbient) status?.let { (text, tone) -> StatusPill(text, tone) }
        val notice = if (isAmbient) ambientNoticeRes(state)?.let { stringResource(it) } else null
        if (notice != null) {
            Text(notice, color = AmbientInk, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                text = HudFormatters.telemetry(context, state.speedKmh, state.unitSystem, state.etaEpochSeconds),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!motionLocked) {
                    CompactButton(
                        onClick = onOpenThemes,
                        label = { Text(stringResource(R.string.action_theme), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
                CompactButton(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                    label = { Text(stringResource(R.string.action_stop), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
        Text(
            stringResource(R.string.idle_ready),
            color = accent,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            stringResource(R.string.idle_start_on_phone),
            color = if (isAmbient) AmbientInk else White,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (!isAmbient) {
            Spacer(Modifier.height(2.dp))
            Text(
                stringResource(
                    R.string.idle_mode_profile,
                    stringResource(HudFormatters.hudStyleRes(state.hudStyle)),
                    stringResource(HudFormatters.profileRes(state.riderProfile)),
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!notificationsGranted) {
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.idle_notifications_off_aod),
                    color = MaterialTheme.colorScheme.tertiary,
                    style = MaterialTheme.typography.bodyExtraSmall,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CompactButton(
                        onClick = onEnableNotifications,
                        label = { Text(stringResource(R.string.action_enable), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                    CompactButton(
                        onClick = onOpenPreferences,
                        colors = ButtonDefaults.filledTonalButtonColors(),
                        label = { Text(stringResource(R.string.action_prefs), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            } else {
                Spacer(Modifier.height(6.dp))
                CompactButton(
                    onClick = onOpenPreferences,
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    label = { Text(stringResource(R.string.action_prefs), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
        Text(
            stringResource(R.string.maneuver_arrived),
            color = accent,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
            CompactButton(
                onClick = onDone,
                label = { Text(stringResource(R.string.action_done), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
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
            stringResource(R.string.status_reconnecting),
            color = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.tertiary,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            stringResource(R.string.signal_lost_title),
            color = ink,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!isAmbient) {
            Text(
                stringResource(R.string.signal_lost_body),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyExtraSmall,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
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
                Text(stringResource(R.string.action_map), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
    ) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(
                    modifier = Modifier.transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) {
                    Text(stringResource(R.string.controls_title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            item {
                Button(
                    onClick = onOpenThemes,
                    icon = { ThemeIcon(state.themeTokens, state, isRound) },
                    label = { Text(stringResource(R.string.pref_watch_theme), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                    label = { Text(stringResource(R.string.pref_hud_style), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(stringResource(HudFormatters.hudStyleRes(state.hudStyle)), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                    label = { Text(stringResource(R.string.pref_title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(stringResource(R.string.pref_synced_with_phone), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                    label = { Text(stringResource(R.string.pref_screen_on_rides), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(stringResource(state.screenMode.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                        label = { Text(stringResource(R.string.pref_notifications_off), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = { Text(stringResource(R.string.pref_needed_for_aod), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                    label = {
                        Text(
                            stringResource(if (isFreeRoam) R.string.action_stop_free_roam else R.string.action_end_ride),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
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
                Text(stringResource(R.string.action_back), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
    ) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(
                    modifier = Modifier.transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) {
                    Text(stringResource(R.string.pref_title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            item {
                SwitchButton(
                    checked = state.freeRoamMap,
                    onCheckedChange = actions.onToggleFreeRoam,
                    label = { Text(stringResource(R.string.pref_free_roam_map), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = {
                        Text(
                            stringResource(if (state.freeRoamMap) R.string.pref_free_roam_on else R.string.pref_free_roam_off),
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
                    label = { Text(stringResource(R.string.pref_watch_theme), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                    label = { Text(stringResource(R.string.pref_hud_style), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(stringResource(HudFormatters.hudStyleRes(state.hudStyle)), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                    label = { Text(stringResource(R.string.pref_wrist_haptics), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = {
                        Text(
                            stringResource(if (state.hapticsEnabled) R.string.pref_wrist_haptics_on else R.string.pref_wrist_haptics_off),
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
                    onClick = actions.onToggleUnits,
                    label = { Text(stringResource(R.string.pref_units), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = {
                        Text(
                            stringResource(if (state.unitSystem == UnitSystem.IMPERIAL) R.string.pref_units_imperial else R.string.pref_units_metric),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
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
                    label = { Text(stringResource(R.string.pref_mirror_hazards), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = {
                        Text(
                            stringResource(if (state.mirrorHazards) R.string.pref_mirror_hazards_on else R.string.pref_mirror_hazards_off),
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
                    onClick = actions.onNextScreenMode,
                    label = { Text(stringResource(R.string.pref_screen_on_rides), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(stringResource(state.screenMode.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                        label = { Text(stringResource(R.string.pref_notifications_off), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = { Text(stringResource(R.string.pref_needed_for_aod), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
