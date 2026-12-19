package com.radr.app.presentation

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.ambient.AmbientLifecycleObserver
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.ui.tooling.preview.WearPreviewDevices
import com.radr.app.presentation.theme.Black
import com.radr.app.presentation.theme.NeonOrangePrimary
import com.radr.app.presentation.theme.RadrColorTheme
import com.radr.app.presentation.theme.RadrTheme
import com.radr.app.sidecar.WatchHudUiState
import com.radr.app.sidecar.WatchSidecarRuntime
import com.radr.core.protocol.FreshnessState
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.UnitSystem
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    private var isAmbientState by mutableStateOf(false)

    private val ambientCallback = object : AmbientLifecycleObserver.AmbientLifecycleCallback {
        override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
            isAmbientState = true
        }

        override fun onExitAmbient() {
            isAmbientState = false
        }

        override fun onUpdateAmbient() {
            WatchSidecarRuntime.store.evaluateFreshness()
        }
    }

    private val ambientObserver by lazy { AmbientLifecycleObserver(this, ambientCallback) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycle.addObserver(ambientObserver)
        WatchSidecarRuntime.advertiseWatchCapability(applicationContext)
        WatchSidecarRuntime.loadPersistedSettings(applicationContext)

        setContent {
            val state by WatchSidecarRuntime.store.uiState.collectAsState()
            val scope = rememberCoroutineScope()

            WatchHudScreen(
                state = state,
                isAmbient = isAmbientState,
                onSelectTheme = { nextTheme ->
                    scope.launch { WatchSidecarRuntime.sendThemeCommand(applicationContext, nextTheme) }
                },
                onConfirmStop = { sid ->
                    scope.launch { WatchSidecarRuntime.sendStopNavCommand(applicationContext, sid) }
                },
            )
        }
    }
}

@Composable
fun WatchHudScreen(
    state: WatchHudUiState,
    isAmbient: Boolean,
    onSelectTheme: (ThemeId) -> Unit,
    onConfirmStop: (String) -> Unit,
) {
    val colorTheme = when (state.themeId) {
        ThemeId.VECTOR -> RadrColorTheme.VECTOR
        ThemeId.RACE_TRACK -> RadrColorTheme.RACE_TRACK
        ThemeId.GREEN_CRT, ThemeId.UNKNOWN -> RadrColorTheme.GREEN_CRT
    }

    RadrTheme(themeStyle = colorTheme) {
        if (isAmbient) {
            AmbientHudContent(state = state)
        } else {
            InteractiveHudContent(
                state = state,
                onSelectTheme = onSelectTheme,
                onConfirmStop = onConfirmStop,
            )
        }
    }
}

@Composable
private fun AmbientHudContent(state: WatchHudUiState) {
    // Burn-in-safe low-bit wireframe layout with no large filled neon surfaces.
    val dimColor = Color(0xFFB0B0B0)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Black)
            .padding(18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when {
                state.showReconnectingBanner -> {
                    Text(text = "Reconnecting...", color = dimColor, fontSize = 14.sp)
                }
                state.sessionState == SessionState.IDLE -> {
                    Text(text = "RADR IDLE", color = dimColor, fontSize = 14.sp)
                }
                state.clearGuidance -> {
                    Text(text = "SIGNAL LOST", color = dimColor, fontSize = 14.sp)
                }
                else -> {
                    ManeuverArrowIcon(
                        maneuverType = state.maneuverType,
                        color = dimColor,
                        isAmbient = true,
                        modifier = Modifier.size(34.dp),
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    state.distanceToManeuverMeters?.let { dist ->
                        Text(
                            text = formatDistance(dist, state.unitSystem),
                            color = dimColor,
                            fontSize = 22.sp,
                        )
                    }
                    state.roadName?.let { road ->
                        Text(
                            text = road,
                            color = dimColor,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InteractiveHudContent(
    state: WatchHudUiState,
    onSelectTheme: (ThemeId) -> Unit,
    onConfirmStop: (String) -> Unit,
) {
    var confirmingStop by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Black)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when {
                state.showReconnectingBanner -> {
                    Text(
                        text = "Reconnecting...",
                        color = NeonOrangePrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }
                state.freshness == FreshnessState.GPS_UNAVAILABLE -> {
                    Text(
                        text = "GPS lost",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }
                state.sessionState == SessionState.OFF_ROUTE || state.sessionState == SessionState.REROUTING -> {
                    Text(
                        text = "Off route - waiting for signal",
                        color = NeonOrangePrimary,
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }
            }

            if (state.sessionState == SessionState.IDLE) {
                Text(
                    text = "RADR READY",
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Start route on phone",
                    color = MaterialTheme.colorScheme.onSecondary,
                    fontSize = 12.sp,
                )
            } else if (!state.clearGuidance) {
                val contentAlpha = if (state.dimGuidance) 0.45f else 1.0f
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ManeuverArrowIcon(
                        maneuverType = state.maneuverType,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = contentAlpha),
                        isAmbient = false,
                        modifier = Modifier.size(34.dp),
                    )
                    Text(
                        text = state.distanceToManeuverMeters?.let { formatDistance(it, state.unitSystem) }
                            ?: formatManeuverLabel(state.maneuverType, state.sessionState),
                        color = Color.White.copy(alpha = contentAlpha),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                }
                state.roadName?.let { road ->
                    Text(
                        text = road,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = contentAlpha),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                val speedText = formatSpeed(state.speedKmh, state.unitSystem)
                val etaText = state.etaEpochSeconds?.let { " | ${formatEta(it)}" } ?: ""
                Text(
                    text = "$speedText$etaText",
                    color = MaterialTheme.colorScheme.onSecondary.copy(alpha = contentAlpha),
                    fontSize = 11.sp,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            val sid = state.activeSessionId
            if (sid != null && state.sessionState.isActiveSession()) {
                val compactPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                if (confirmingStop) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                confirmingStop = false
                                onConfirmStop(sid)
                            },
                            modifier = Modifier.height(34.dp),
                            contentPadding = compactPadding,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = Black,
                            ),
                        ) {
                            Text("END", fontSize = 12.sp)
                        }
                        Button(
                            onClick = { confirmingStop = false },
                            modifier = Modifier.height(34.dp),
                            contentPadding = compactPadding,
                        ) {
                            Text("KEEP", fontSize = 12.sp)
                        }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                val next = when (state.themeId) {
                                    ThemeId.GREEN_CRT -> ThemeId.VECTOR
                                    ThemeId.VECTOR -> ThemeId.RACE_TRACK
                                    else -> ThemeId.GREEN_CRT
                                }
                                onSelectTheme(next)
                            },
                            modifier = Modifier.height(34.dp),
                            contentPadding = compactPadding,
                        ) {
                            Text("THEME", fontSize = 12.sp)
                        }
                        Button(
                            onClick = { confirmingStop = true },
                            modifier = Modifier.height(34.dp),
                            contentPadding = compactPadding,
                        ) {
                            Text("STOP", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

private fun formatManeuverLabel(type: ManeuverType, sessionState: SessionState): String = when (type) {
    ManeuverType.TURN_LEFT -> "LEFT"
    ManeuverType.TURN_RIGHT -> "RIGHT"
    ManeuverType.SLIGHT_LEFT -> "SLIGHT L"
    ManeuverType.SLIGHT_RIGHT -> "SLIGHT R"
    ManeuverType.SHARP_LEFT -> "SHARP L"
    ManeuverType.SHARP_RIGHT -> "SHARP R"
    ManeuverType.STRAIGHT -> "STRAIGHT"
    ManeuverType.UTURN -> "U-TURN"
    ManeuverType.ROUNDABOUT -> "ROUNDABOUT"
    ManeuverType.EXIT_ROUNDABOUT -> "EXIT"
    ManeuverType.MERGE -> "MERGE"
    ManeuverType.FORK -> "FORK"
    ManeuverType.DEPART -> "DEPART"
    ManeuverType.ARRIVE -> if (sessionState == SessionState.ARRIVED) "ARRIVED" else "DEST"
    ManeuverType.UNKNOWN -> "ROUTE"
}

private fun formatDistance(meters: Int, unitSystem: UnitSystem): String = when (unitSystem) {
    UnitSystem.IMPERIAL -> {
        val feet = (meters * 3.28084).toInt()
        if (feet >= 1000) String.format(Locale.getDefault(), "%.1f mi", meters / 1609.34) else "$feet ft"
    }
    UnitSystem.METRIC, UnitSystem.UNKNOWN -> {
        if (meters >= 1000) String.format(Locale.getDefault(), "%.1f km", meters / 1000.0) else "$meters m"
    }
}

private fun formatSpeed(speedKmh: Int, unitSystem: UnitSystem): String = when (unitSystem) {
    UnitSystem.IMPERIAL -> "${(speedKmh * 0.621371).roundToInt()} mph"
    UnitSystem.METRIC, UnitSystem.UNKNOWN -> "$speedKmh km/h"
}

private fun formatEta(etaEpochSeconds: Long): String {
    val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
    return formatter.format(Date(etaEpochSeconds * 1_000L))
}

@WearPreviewDevices
@Composable
fun InteractiveHudPreview() {
    WatchHudScreen(
        state = WatchHudUiState(
            activeSessionId = "preview-sid",
            sessionState = SessionState.NAVIGATING,
            freshness = FreshnessState.LIVE,
            themeId = ThemeId.GREEN_CRT,
            maneuverType = ManeuverType.TURN_RIGHT,
            distanceToManeuverMeters = 185,
            roadName = "Anna Salai",
            speedKmh = 48,
            etaEpochSeconds = 1_797_672_620L,
        ),
        isAmbient = false,
        onSelectTheme = {},
        onConfirmStop = {},
    )
}

@WearPreviewDevices
@Composable
fun AmbientHudPreview() {
    WatchHudScreen(
        state = WatchHudUiState(
            activeSessionId = "preview-sid",
            sessionState = SessionState.NAVIGATING,
            freshness = FreshnessState.LIVE,
            themeId = ThemeId.VECTOR,
            maneuverType = ManeuverType.TURN_LEFT,
            distanceToManeuverMeters = 120,
            roadName = "Marina Beach",
            speedKmh = 36,
        ),
        isAmbient = true,
        onSelectTheme = {},
        onConfirmStop = {},
    )
}
