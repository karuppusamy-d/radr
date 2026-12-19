package com.radr.app.presentation

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.wear.compose.foundation.AmbientMode
import androidx.wear.compose.foundation.AmbientTickEffect
import androidx.wear.compose.foundation.LocalAmbientModeManager
import androidx.wear.compose.foundation.rememberAmbientModeManager
import com.radr.app.sidecar.WatchSidecarRuntime
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WatchSidecarRuntime.advertiseWatchCapability(applicationContext)
        WatchSidecarRuntime.loadPersistedSettings(applicationContext)

        setContent {
            // Provided exactly once at the root; screens read LocalAmbientModeManager.current.
            CompositionLocalProvider(LocalAmbientModeManager provides rememberAmbientModeManager()) {
                RadrWearRoot()
            }
        }
    }
}

@Composable
private fun RadrWearRoot() {
    val context = LocalContext.current.applicationContext
    val state by WatchSidecarRuntime.store.uiState.collectAsState()
    val scope = rememberCoroutineScope()
    val ambientManager = LocalAmbientModeManager.current
    val isAmbient = ambientManager?.currentAmbientMode is AmbientMode.Ambient

    // Ambient ticks (about once a minute) and a 1 s interactive loop both re-run the monotonic watchdog.
    ambientManager?.AmbientTickEffect { WatchSidecarRuntime.store.evaluateFreshness() }
    LaunchedEffect(isAmbient) {
        while (!isAmbient) {
            delay(1_000L)
            WatchSidecarRuntime.store.evaluateFreshness()
        }
    }

    WatchHudApp(
        state = state,
        isAmbient = isAmbient,
        isRound = LocalConfiguration.current.isScreenRound,
        actions = WatchHudActions(
            onNextTheme = {
                val index = nextThemeIndex(WatchSidecarRuntime.store.uiState.value)
                if (index >= 0) {
                    val next = WatchSidecarRuntime.store.uiState.value.themeChoices[index]
                    scope.launch { WatchSidecarRuntime.sendThemeCommand(context, next) }
                }
            },
            onCycleHudStyle = {
                val next = HudFormatters.nextHudStyle(WatchSidecarRuntime.store.uiState.value.hudStyle)
                scope.launch { WatchSidecarRuntime.sendHudStyleCommand(context, next) }
            },
            onConfirmStop = { sid ->
                scope.launch { WatchSidecarRuntime.sendStopNavCommand(context, sid) }
            },
        ),
    )
}
