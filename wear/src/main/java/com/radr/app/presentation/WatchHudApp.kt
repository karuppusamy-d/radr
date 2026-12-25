package com.radr.app.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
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
import com.radr.app.presentation.radar.ChaseRadarCanvas
import com.radr.app.presentation.radar.HudTone
import com.radr.app.presentation.radar.ManeuverPill
import com.radr.app.presentation.radar.NorthPip
import com.radr.app.presentation.radar.PerimeterProgress
import com.radr.app.presentation.radar.RadarPose
import com.radr.app.presentation.radar.StatusPill
import com.radr.app.presentation.radar.TelemetryPill
import com.radr.app.presentation.theme.AmbientInk
import com.radr.app.presentation.theme.RadrWearTheme
import com.radr.app.presentation.theme.White
import com.radr.app.radar.RadarHudMath
import com.radr.app.radar.RadarScene
import com.radr.app.sidecar.WatchHudUiState
import com.radr.core.protocol.FreshnessState
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.UnitSystem
import com.radr.core.protocol.WatchHudStyle
import com.radr.core.protocol.withForkSide
import kotlin.math.atan2
import kotlin.math.hypot

internal const val POSE_SNAP_DISTANCE_M = 80f

// Snaps large reconnect jumps immediately instead of animating the map across blocks.
internal fun shouldSnapPose(from: RadarPose, to: RadarPose, isAmbient: Boolean): Boolean =
    isAmbient || hypot(to.x - from.x, to.y - from.y) >= POSE_SNAP_DISTANCE_M

class WatchHudActions(
    val onNextTheme: () -> Unit = {},
    val onCycleHudStyle: () -> Unit = {},
    val onToggleKeepScreenOn: (Boolean) -> Unit = {},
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
            var confirmStop by remember { mutableStateOf(false) }
            val sid = state.activeSessionId
            val showPrefs = prefsOpen && !isAmbient
            val showControls = !showPrefs && controlsOpen && !isAmbient && sid != null && state.sessionState.isActiveSession()
            BackHandler(enabled = showPrefs || showControls) {
                if (showPrefs) prefsOpen = false else controlsOpen = false
            }

            when {
                showPrefs -> WatchPreferencesScreen(
                    state = state,
                    notificationsGranted = notificationsGranted,
                    actions = actions,
                    onBack = { prefsOpen = false },
                )

                showControls -> HudControlsScreen(
                    state = state,
                    notificationsGranted = notificationsGranted,
                    onNextTheme = actions.onNextTheme,
                    onCycleHudStyle = actions.onCycleHudStyle,
                    onOpenPreferences = { prefsOpen = true },
                    onToggleKeepScreenOn = actions.onToggleKeepScreenOn,
                    onEnableNotifications = actions.onEnableNotifications,
                    onStop = { confirmStop = true },
                    onBack = { controlsOpen = false },
                )

                else -> HudScreen(
                    state = state,
                    isAmbient = isAmbient,
                    isRound = isRound,
                    notificationsGranted = notificationsGranted,
                    onOpenControls = { controlsOpen = true },
                    onOpenPreferences = { prefsOpen = true },
                    onEnableNotifications = actions.onEnableNotifications,
                    onResumeService = actions.onResumeService,
                    onNextTheme = actions.onNextTheme,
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
    notificationsGranted: Boolean,
    onOpenControls: () -> Unit,
    onOpenPreferences: () -> Unit,
    onEnableNotifications: () -> Unit,
    onResumeService: () -> Unit,
    onNextTheme: () -> Unit,
    onStop: () -> Unit,
    onDone: () -> Unit,
) {
    val active = state.sessionState.isActiveSession()
    // The HUD carries its own ETA/speed, so the clock is hidden while riding to keep the top pill clear.
    ScreenScaffold(timeText = if (active) ({}) else null) { _ ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    enabled = active && !isAmbient,
                    onClickLabel = "Show ride controls",
                    onClick = {
                        if (state.serviceDegradedReason != null) onResumeService()
                        onOpenControls()
                    },
                ),
        ) {
            val radarScene = remember(state.route, state.corridor) { RadarScene.build(state.route, state.corridor) }
            val wantsRadar = state.hudStyle != WatchHudStyle.TURN_ONLY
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
                state.sessionState == SessionState.FREE_ROAM && wantsRadar && state.canDrawRadar && radarScene != null ->
                    RadarHud(state, radarScene, isAmbient, isRound)
                state.sessionState == SessionState.FREE_ROAM ->
                    FreeRoamFallbackHud(state, isAmbient, onOpenPreferences)
                wantsRadar && state.canDrawRadar && radarScene != null -> RadarHud(state, radarScene, isAmbient, isRound)
                else -> TurnOnlyHud(state, isAmbient, onNextTheme, onStop)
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

private fun isDimmed(state: WatchHudUiState): Boolean =
    state.dimGuidance || state.freshness == FreshnessState.GPS_UNAVAILABLE || state.sessionState == SessionState.OFF_ROUTE

private fun distanceText(state: WatchHudUiState): String =
    state.distanceToManeuverMeters?.let { HudFormatters.distance(it, state.unitSystem) }
        ?: HudFormatters.maneuverLabel(state.maneuverType, state.maneuverModifier, state.sessionState)

// Interpolates between 1 Hz Sidecar poses so the heading-up map glides instead of jumping each tick.
private class PoseAnimator(initial: RadarPose) {
    private val progress = Animatable(1f)
    private var from by mutableStateOf(initial)
    private var to by mutableStateOf(initial)

    val current: RadarPose
        get() {
            val t = progress.value
            return RadarPose(
                x = from.x + (to.x - from.x) * t,
                y = from.y + (to.y - from.y) * t,
                headingDeg = RadarScene.smoothHeading(from.headingDeg, to.headingDeg, t),
            )
        }

    suspend fun animateTo(target: RadarPose, durationMs: Int) {
        if (target == to) return
        from = current
        to = target
        if (durationMs <= 0) {
            progress.snapTo(1f)
            return
        }
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMs, easing = LinearOutSlowInEasing))
    }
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
    val target = RadarPose(riderX, riderY, heading)
    val animator = remember(scene) { PoseAnimator(target) }
    LaunchedEffect(animator, target, isAmbient) {
        animator.animateTo(target, if (shouldSnapPose(animator.current, target, isAmbient)) 0 else 450)
    }

    val isFreeRoam = state.sessionState == SessionState.FREE_ROAM
    val accent = if (isAmbient) AmbientInk else MaterialTheme.colorScheme.primary
    val status = statusFor(state)
    val progress = if (isFreeRoam) null else RadarHudMath.legProgress(state.distanceToManeuverMeters, state.legDistanceMeters)
    // The M3 indicator observes its lambda as snapshot state; a captured plain Float would freeze the arc at its first value.
    val progressState = rememberUpdatedState(progress ?: 0f)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        ChaseRadarCanvas(
            scene = scene,
            pose = { animator.current },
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
                isAmbient -> AmbientManeuver(state)
                else -> {
                    ManeuverPill(
                        maneuverType = state.maneuverType.withForkSide(state.maneuverModifier),
                        distanceText = distanceText(state),
                        roadName = state.roadName,
                        accent = accent,
                        tone = status?.second ?: HudTone.NORMAL,
                    )
                    status?.let { (text, tone) -> StatusPill(text, tone) }
                }
            }
        }
        if (!isAmbient) {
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
            if (state.hudStyle == WatchHudStyle.TURN_ONLY) {
                Spacer(Modifier.height(6.dp))
                CompactButton(onClick = onOpenPreferences, label = { Text("PREFS") })
            }
        }
    }
}

@Composable
private fun AmbientManeuver(state: WatchHudUiState) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ManeuverArrowIcon(state.maneuverType.withForkSide(state.maneuverModifier), color = AmbientInk, isAmbient = true, modifier = Modifier.size(26.dp))
        Text(distanceText(state), color = AmbientInk, style = MaterialTheme.typography.titleMedium, maxLines = 1)
    }
    state.roadName?.let {
        Text(it, color = AmbientInk, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TurnOnlyHud(state: WatchHudUiState, isAmbient: Boolean, onNextTheme: () -> Unit, onStop: () -> Unit) {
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
        ManeuverArrowIcon(
            maneuverType = state.maneuverType.withForkSide(state.maneuverModifier),
            color = accent.copy(alpha = alpha),
            isAmbient = isAmbient,
            modifier = Modifier.size(if (isAmbient) 40.dp else 52.dp),
        )
        Text(
            text = distanceText(state),
            color = (if (isAmbient) AmbientInk else White).copy(alpha = alpha),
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
                CompactButton(onClick = onNextTheme, label = { Text("THEME") })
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
    onNextTheme: () -> Unit,
    onCycleHudStyle: () -> Unit,
    onOpenPreferences: () -> Unit,
    onToggleKeepScreenOn: (Boolean) -> Unit,
    onEnableNotifications: () -> Unit,
    onStop: () -> Unit,
    onBack: () -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val nextTheme = nextThemeLabel(state)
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
                    Text(state.themeTokens.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            item {
                Button(
                    onClick = onNextTheme,
                    label = { Text("Next theme", maxLines = 1) },
                    secondaryLabel = { Text(nextTheme, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                SwitchButton(
                    checked = state.keepScreenOn,
                    onCheckedChange = onToggleKeepScreenOn,
                    label = { Text("Keep screen on", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = {
                        Text(
                            if (state.keepScreenOn) "Prevents sleep" else "Watch timeout",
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
    onBack: () -> Unit,
) {
    val listState = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val nextTheme = nextThemeLabel(state)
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
                    onClick = actions.onNextTheme,
                    label = { Text("Watch theme", maxLines = 1) },
                    secondaryLabel = { Text("${state.themeTokens.label} -> $nextTheme", maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                SwitchButton(
                    checked = state.keepScreenOn,
                    onCheckedChange = actions.onToggleKeepScreenOn,
                    label = { Text("Keep screen on", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = { Text(if (state.keepScreenOn) "Prevents sleep" else "Watch timeout", maxLines = 1) },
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

fun nextThemeIndex(state: WatchHudUiState): Int {
    val choices = state.themeChoices
    if (choices.isEmpty()) return -1
    val current = choices.indexOfFirst { it.id == state.themeKey }
    return (current + 1).mod(choices.size)
}

private fun nextThemeLabel(state: WatchHudUiState): String =
    nextThemeIndex(state).takeIf { it >= 0 }?.let { state.themeChoices[it].label } ?: state.themeTokens.label
