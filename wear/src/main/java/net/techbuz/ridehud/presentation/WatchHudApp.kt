package net.techbuz.ridehud.presentation

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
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
import net.techbuz.ridehud.R
import net.techbuz.ridehud.presentation.radar.AmbientLegProgress
import net.techbuz.ridehud.core.hud.ChaseRadarCanvas
import net.techbuz.ridehud.presentation.radar.HudTone
import net.techbuz.ridehud.presentation.radar.ManeuverPill
import net.techbuz.ridehud.presentation.radar.NorthPip
import net.techbuz.ridehud.presentation.radar.PerimeterProgress
import net.techbuz.ridehud.core.hud.RadarPose
import net.techbuz.ridehud.presentation.radar.StatusPill
import net.techbuz.ridehud.presentation.radar.TelemetryPill
import net.techbuz.ridehud.presentation.radar.ambientShift
import net.techbuz.ridehud.core.hud.AmbientInk
import net.techbuz.ridehud.core.hud.AmbientRoute
import net.techbuz.ridehud.presentation.theme.RideHudWearTheme
import net.techbuz.ridehud.core.hud.White
import net.techbuz.ridehud.core.hud.RadarHudMath
import net.techbuz.ridehud.core.hud.ManeuverArrowIcon
import net.techbuz.ridehud.core.hud.RadarScene
import net.techbuz.ridehud.sidecar.WatchHudUiState
import net.techbuz.ridehud.core.protocol.FreshnessState
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import net.techbuz.ridehud.core.protocol.withSide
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
    RideHudWearTheme(tokens = state.themeTokens, ambient = isAmbient) {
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
            StopDialog(
                visible = confirmStop && sid != null && !isAmbient,
                isFreeRoam = isFreeRoam,
                onDismiss = { confirmStop = false },
                onStop = {
                    confirmStop = false
                    controlsOpen = false
                    prefsOpen = false
                    if (isFreeRoam) {
                        actions.onToggleFreeRoam(false)
                    } else {
                        sid?.let(actions.onConfirmStop)
                    }
                },
            )
        }
    }
}

@Composable
internal fun StopDialog(visible: Boolean, isFreeRoam: Boolean, onDismiss: () -> Unit, onStop: () -> Unit) {
    AlertDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (isFreeRoam) R.string.dialog_stop_free_roam_title else R.string.dialog_end_nav_title)) },
        text = { Text(stringResource(if (isFreeRoam) R.string.dialog_stop_free_roam_body else R.string.dialog_end_nav_body)) },
        confirmButton = { AlertDialogDefaults.ConfirmButton(onClick = onStop) },
        dismissButton = { AlertDialogDefaults.DismissButton(onClick = onDismiss) },
    )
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
    val riders = rememberRiderGlide(if (isAmbient) emptyList() else state.riders)

    val context = LocalContext.current
    val isFreeRoam = state.sessionState == SessionState.FREE_ROAM
    val accent = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.primary
    val status = resolvedStatus(state)
    val progress = if (isFreeRoam) null else RadarHudMath.legProgress(state.distanceToManeuverMeters, state.legDistanceMeters)
    // The M3 indicator observes its lambda as snapshot state; a captured plain Float would freeze the arc at its first value.
    val progressState = rememberUpdatedState(progress ?: 0f)

    // Measured, because a status can need two lines and the text can be large.
    var wordsEnd by remember { mutableFloatStateOf(0.30f) }
    var wordsStart by remember { mutableFloatStateOf(0.78f) }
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
            riders = { riders.current.map { it.inScene(scene, state.ridersInColors) } },
            betweenWords = { wordsEnd..wordsStart },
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
                .fillMaxWidth(0.74f)
                .onSizeChanged { wordsEnd = 0.12f + it.height.toFloat() / constraints.maxHeight },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            when {
                isFreeRoam && isAmbient -> {
                    GlanceText(
                        stringResource(R.string.hud_free_roam_badge),
                        // Black behind the words, so the route line does not run through them.
                        modifier = Modifier.fillMaxWidth(0.8f).wrapContentWidth().background(Color.Black).padding(horizontal = 4.dp),
                        color = AmbientInk,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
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
                    notice != null -> GlanceText(notice, color = AmbientRoute, style = MaterialTheme.typography.titleMedium)
                    !isFreeRoam -> AmbientManeuver(state)
                }
            }
        } else {
            TelemetryPill(
                text = HudFormatters.telemetry(context, state.speedKmh, state.unitSystem, if (isFreeRoam) null else state.etaEpochSeconds),
                accent = accent,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = maxHeight * 0.12f)
                    .widthIn(max = maxWidth * 0.6f)
                    .onSizeChanged { wordsStart = 0.88f - it.height.toFloat() / constraints.maxHeight },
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
        GlanceText(
            stringResource(R.string.hud_free_roam_badge),
            // The highest line, where a round screen is narrowest.
            modifier = Modifier.padding(horizontal = 12.dp),
            color = accent,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(4.dp))
        GlanceText(
            text = HudFormatters.speed(context, state.speedKmh, state.unitSystem),
            color = if (isAmbient) AmbientInk else White,
            style = MaterialTheme.typography.numeralSmall,
        )
        if (!isAmbient) {
            Spacer(Modifier.height(4.dp))
            // One or the other: a small face has no room for both and the button.
            if (status != null) {
                StatusPill(status.first, status.second)
            } else {
                GlanceText(
                    text = stringResource(
                        if (state.hudStyle == WatchHudStyle.TURN_ONLY) {
                            R.string.free_roam_switch_radar
                        } else {
                            R.string.free_roam_waiting_map
                        },
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyExtraSmall,
                    maxLines = 2,
                )
            }
            if (state.hudStyle == WatchHudStyle.TURN_ONLY && !motionLocked) {
                Spacer(Modifier.height(6.dp))
                CompactButton(
                    onClick = onOpenPreferences,
                    label = { GlanceText(stringResource(R.string.action_prefs)) },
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
            GlanceText(
                stringResource(HudFormatters.maneuverLabelRes(state.maneuverType, state.maneuverModifier, state.sessionState)),
                color = AmbientRoute,
                style = MaterialTheme.typography.titleMedium,
            )
        } else {
            val parts = HudFormatters.distanceParts(context, meters, state.unitSystem)
            val spoken = HudFormatters.distance(context, meters, state.unitSystem)
            Column(modifier = Modifier.clearAndSetSemantics { contentDescription = spoken }) {
                GlanceText(parts.value, color = AmbientRoute, style = MaterialTheme.typography.numeralExtraSmall)
                GlanceText(parts.unit, color = AmbientRoute, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

internal const val TURN_ARROW_TAG = "turn arrow"

@Composable
private fun TurnOnlyHud(state: WatchHudUiState, isAmbient: Boolean, motionLocked: Boolean, onOpenThemes: () -> Unit, onStop: () -> Unit) {
    val context = LocalContext.current
    val accent = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.primary
    val alpha = if (isDimmed(state) && !isAmbient) 0.45f else 1f
    val status = resolvedStatus(state)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 22.dp, vertical = 11.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        val notice = if (isAmbient) ambientNoticeRes(state)?.let { stringResource(it) } else null
        if (notice != null) {
            GlanceText(notice, color = AmbientInk, style = MaterialTheme.typography.titleLarge)
            return@Column
        }
        val arrowSize = if (isAmbient) 40.dp else 52.dp
        ManeuverArrowIcon(
            maneuverType = state.maneuverType.withSide(state.maneuverModifier),
            color = (if (isAmbient) AmbientRoute else accent).copy(alpha = alpha),
            isAmbient = isAmbient,
            // Takes what the words leave over, so the buttons below stay on the screen.
            modifier = Modifier.weight(1f, fill = false).sizeIn(maxWidth = arrowSize, maxHeight = arrowSize).aspectRatio(1f, matchHeightConstraintsFirst = true).testTag(TURN_ARROW_TAG),
        )
        GlanceText(
            text = distanceText(state),
            color = (if (isAmbient) AmbientRoute else White).copy(alpha = alpha),
            style = MaterialTheme.typography.numeralSmall,
        )
        // With large text a status needs the room of the road name, or the arrow would shrink to a dot.
        val roomForRoad = isAmbient || status == null || LocalDensity.current.fontScale <= 1.1f
        state.roadName?.takeIf { roomForRoad }?.let { road ->
            GlanceText(
                text = road,
                color = accent.copy(alpha = alpha),
                style = MaterialTheme.typography.titleSmall,
            )
        }
        if (!isAmbient) {
            if (status != null) {
                StatusPill(status.first, status.second)
            } else {
                GlanceText(
                    text = HudFormatters.telemetry(context, state.speedKmh, state.unitSystem, state.etaEpochSeconds),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            Spacer(Modifier.height(2.dp))
            FaceButtons {
                if (!motionLocked) {
                    CompactButton(
                        onClick = onOpenThemes,
                        label = { GlanceText(stringResource(R.string.action_theme)) },
                    )
                }
                CompactButton(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                    label = { GlanceText(stringResource(R.string.action_stop)) },
                )
            }
        }
    }
}

// Two short buttons near the bottom edge, where a round screen is narrow.
@Composable
private fun FaceButtons(content: @Composable () -> Unit) {
    Layout(content) { buttons, constraints ->
        val gap = 6.dp.roundToPx()
        val room = constraints.maxWidth - gap * (buttons.size - 1)
        val share = room / buttons.size.coerceAtLeast(1)
        val wanted = buttons.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        // A long label may use what a short one leaves over.
        val placed = buttons.mapIndexed { i, button -> button.measure(Constraints(maxWidth = maxOf(share, room - (wanted.sum() - wanted[i])))) }
        layout(placed.sumOf { it.width } + gap * (placed.size - 1), placed.maxOfOrNull { it.height } ?: 0) {
            var x = 0
            placed.forEach {
                it.placeRelative(x, 0)
                x += it.width + gap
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
            // The clock grows with the text size.
            .padding(start = 20.dp, end = 20.dp, top = 21.dp * LocalDensity.current.fontScale, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (!isAmbient && notificationsGranted) {
            Image(
                painter = painterResource(R.drawable.ic_ridehud_apex),
                contentDescription = null,
                // Gives way to the words and the button below when the text is large.
                modifier = Modifier.weight(1f, fill = false).sizeIn(maxWidth = 32.dp, maxHeight = 32.dp),
            )
        }
        GlanceText(
            stringResource(R.string.idle_ready),
            // The highest line, where a round screen is narrowest.
            modifier = Modifier.padding(horizontal = 12.dp),
            color = accent,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(2.dp))
        GlanceText(
            stringResource(R.string.idle_start_on_phone),
            color = if (isAmbient) AmbientInk else White,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
        )
        if (!isAmbient) {
            if (notificationsGranted) {
                Spacer(Modifier.height(2.dp))
                GlanceText(
                    stringResource(
                        R.string.idle_mode_profile,
                        stringResource(HudFormatters.hudStyleRes(state.hudStyle)),
                        stringResource(HudFormatters.profileRes(state.riderProfile)),
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                )
                Spacer(Modifier.height(6.dp))
                CompactButton(
                    onClick = onOpenPreferences,
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    label = { GlanceText(stringResource(R.string.action_prefs)) },
                )
            } else {
                Spacer(Modifier.height(4.dp))
                GlanceText(
                    stringResource(R.string.idle_notifications_off_aod),
                    color = MaterialTheme.colorScheme.tertiary,
                    style = MaterialTheme.typography.bodyExtraSmall,
                    maxLines = 2,
                )
                Spacer(Modifier.height(4.dp))
                FaceButtons {
                    CompactButton(
                        onClick = onEnableNotifications,
                        label = { GlanceText(stringResource(R.string.action_enable)) },
                    )
                    CompactButton(
                        onClick = onOpenPreferences,
                        colors = ButtonDefaults.filledTonalButtonColors(),
                        label = { GlanceText(stringResource(R.string.action_prefs)) },
                    )
                }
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
        GlanceText(
            stringResource(R.string.maneuver_arrived),
            color = accent,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        state.destinationLabel?.let {
            GlanceText(
                it,
                color = if (isAmbient) AmbientInk else White,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
            )
        }
        if (!isAmbient && state.activeSessionId != null) {
            Spacer(Modifier.height(6.dp))
            CompactButton(
                onClick = onDone,
                label = { GlanceText(stringResource(R.string.action_done)) },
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
        GlanceText(
            stringResource(R.string.status_reconnecting),
            color = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.tertiary,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
        )
        GlanceText(
            stringResource(R.string.signal_lost_title),
            color = ink,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
        )
        if (!isAmbient) {
            GlanceText(
                stringResource(R.string.signal_lost_body),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyExtraSmall,
                maxLines = 3,
            )
        }
    }
}

@Composable
internal fun HudControlsScreen(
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
                GlanceText(stringResource(R.string.action_map))
            }
        },
    ) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(
                    modifier = Modifier.transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) {
                    RowText(stringResource(R.string.controls_title), TextAlign.Center)
                }
            }
            item {
                Button(
                    onClick = onOpenThemes,
                    icon = { ThemeIcon(state.themeTokens, state, isRound) },
                    label = { RowText(stringResource(R.string.pref_watch_theme)) },
                    secondaryLabel = { RowText(state.themeTokens.label) },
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
                    label = { RowText(stringResource(R.string.pref_hud_style)) },
                    secondaryLabel = { RowText(stringResource(HudFormatters.hudStyleRes(state.hudStyle))) },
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
                    label = { RowText(stringResource(R.string.pref_title)) },
                    secondaryLabel = { RowText(stringResource(R.string.pref_synced_with_phone)) },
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
                    label = { RowText(stringResource(R.string.pref_screen_on_rides)) },
                    secondaryLabel = { RowText(stringResource(state.screenMode.labelRes)) },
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
                        label = { RowText(stringResource(R.string.pref_notifications_off)) },
                        secondaryLabel = { RowText(stringResource(R.string.pref_needed_for_aod)) },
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
                        RowText(
                            stringResource(if (isFreeRoam) R.string.action_stop_free_roam else R.string.action_end_ride),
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

// Bidirectional watch preferences screen synced with the phone over Sidecar v1 (/ridehud/v1/cmd & /ridehud/v1/settings).
@Composable
internal fun WatchPreferencesScreen(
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
                GlanceText(stringResource(R.string.action_back))
            }
        },
    ) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader(
                    modifier = Modifier.transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) {
                    RowText(stringResource(R.string.pref_title), TextAlign.Center)
                }
            }
            item {
                SwitchButton(
                    checked = state.freeRoamMap,
                    onCheckedChange = actions.onToggleFreeRoam,
                    label = { RowText(stringResource(R.string.pref_free_roam_map)) },
                    secondaryLabel = {
                        RowText(
                            stringResource(if (state.freeRoamMap) R.string.pref_free_roam_on else R.string.pref_free_roam_off),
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
                    label = { RowText(stringResource(R.string.pref_watch_theme)) },
                    secondaryLabel = { RowText(state.themeTokens.label) },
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
                    label = { RowText(stringResource(R.string.pref_hud_style)) },
                    secondaryLabel = { RowText(stringResource(HudFormatters.hudStyleRes(state.hudStyle))) },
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
                    label = { RowText(stringResource(R.string.pref_wrist_haptics)) },
                    secondaryLabel = {
                        RowText(
                            stringResource(if (state.hapticsEnabled) R.string.pref_wrist_haptics_on else R.string.pref_wrist_haptics_off),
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
                    label = { RowText(stringResource(R.string.pref_units)) },
                    secondaryLabel = {
                        RowText(
                            stringResource(if (state.unitSystem == UnitSystem.IMPERIAL) R.string.pref_units_imperial else R.string.pref_units_metric),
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
                    label = { RowText(stringResource(R.string.pref_mirror_hazards)) },
                    secondaryLabel = {
                        RowText(
                            stringResource(if (state.mirrorHazards) R.string.pref_mirror_hazards_on else R.string.pref_mirror_hazards_off),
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
                    label = { RowText(stringResource(R.string.pref_screen_on_rides)) },
                    secondaryLabel = { RowText(stringResource(state.screenMode.labelRes)) },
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
                        label = { RowText(stringResource(R.string.pref_notifications_off)) },
                        secondaryLabel = { RowText(stringResource(R.string.pref_needed_for_aod)) },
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
