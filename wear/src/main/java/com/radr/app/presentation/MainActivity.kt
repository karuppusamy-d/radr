package com.radr.app.presentation

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import java.util.Locale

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
    // Burn-in-safe low-bit text layout with no large filled shapes.
    val dimColor = Color(0xFFB0B0B0)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Black)
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (state.showReconnectingBanner) {
                Text(text = "Reconnecting...", color = dimColor, fontSize = 14.sp)
            } else if (state.sessionState == SessionState.IDLE) {
                Text(text = "RADR IDLE", color = dimColor, fontSize = 14.sp)
            } else if (state.clearGuidance) {
                Text(text = "SIGNAL LOST", color = dimColor, fontSize = 14.sp)
            } else {
                Text(
                    text = formatManeuverLabel(state.maneuverType),
                    color = dimColor,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                )
                state.distanceToManeuverMeters?.let { dist ->
                    Text(
                        text = formatDistance(dist, state.unitSystem),
                        color = dimColor,
                        fontSize = 22.sp,
                    )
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
            .padding(14.dp),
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
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
                state.freshness == FreshnessState.GPS_UNAVAILABLE -> {
                    Text(
                        text = "GPS lost",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
                state.sessionState == SessionState.OFF_ROUTE || state.sessionState == SessionState.REROUTING -> {
                    Text(
                        text = "Off route - waiting for signal",
                        color = NeonOrangePrimary,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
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
                Text(
                    text = formatManeuverLabel(state.maneuverType),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = contentAlpha),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                state.distanceToManeuverMeters?.let { dist ->
                    Text(
                        text = formatDistance(dist, state.unitSystem),
                        color = Color.White.copy(alpha = contentAlpha),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                }
                state.roadName?.let { road ->
                    Text(
                        text = road,
                        color = MaterialTheme.colorScheme.secondary.copy(alpha = contentAlpha),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "${state.speedKmh} km/h",
                    color = MaterialTheme.colorScheme.onSecondary.copy(alpha = contentAlpha),
                    fontSize = 12.sp,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            val sid = state.activeSessionId
            if (sid != null && state.sessionState.isActiveSession()) {
                if (confirmingStop) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                confirmingStop = false
                                onConfirmStop(sid)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = Black,
                            ),
                        ) {
                            Text("END")
                        }
                        Button(onClick = { confirmingStop = false }) {
                            Text("KEEP")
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
                        ) {
                            Text("THEME")
                        }
                        Button(onClick = { confirmingStop = true }) {
                            Text("STOP")
                        }
                    }
                }
            }
        }
    }
}

private fun formatManeuverLabel(type: ManeuverType): String = when (type) {
    ManeuverType.TURN_LEFT -> "LEFT"
    ManeuverType.TURN_RIGHT -> "RIGHT"
    ManeuverType.SLIGHT_LEFT -> "SLIGHT LEFT"
    ManeuverType.SLIGHT_RIGHT -> "SLIGHT RIGHT"
    ManeuverType.SHARP_LEFT -> "SHARP LEFT"
    ManeuverType.SHARP_RIGHT -> "SHARP RIGHT"
    ManeuverType.STRAIGHT -> "STRAIGHT"
    ManeuverType.UTURN -> "U-TURN"
    ManeuverType.ROUNDABOUT -> "ROUNDABOUT"
    ManeuverType.EXIT_ROUNDABOUT -> "EXIT"
    ManeuverType.MERGE -> "MERGE"
    ManeuverType.FORK -> "FORK"
    ManeuverType.DEPART -> "DEPART"
    ManeuverType.ARRIVE -> "ARRIVED"
    ManeuverType.UNKNOWN -> "FOLLOW ROUTE"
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

@WearPreviewDevices
@Composable
fun DefaultPreview() {
    WatchHudScreen(
        state = WatchHudUiState(
            activeSessionId = "preview-sid",
            sessionState = SessionState.NAVIGATING,
            freshness = FreshnessState.LIVE,
            themeId = ThemeId.GREEN_CRT,
            maneuverType = ManeuverType.TURN_RIGHT,
            distanceToManeuverMeters = 185,
            roadName = "MG Road",
            speedKmh = 46,
        ),
        isAmbient = false,
        onSelectTheme = {},
        onConfirmStop = {},
    )
}
