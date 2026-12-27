package net.techbuz.ridehud.presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import net.techbuz.ridehud.sidecar.WatchHudUiState
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SidecarConstants
import kotlinx.coroutines.delay

// The watch learns its speed from the phone, so it can only lock the menus during a ride or the free-roam map.
internal fun isMotionLocked(state: WatchHudUiState, speedExpired: Boolean): Boolean =
    state.sessionState.isActiveSession() && state.speedKmh >= SidecarConstants.MOTION_LOCK_SPEED_KMH && !state.clearGuidance && !speedExpired

// Without GPS the last speed is frozen, and must not lock a parked rider out for good.
@Composable
internal fun rememberMotionLocked(state: WatchHudUiState): Boolean {
    val gpsLost = state.sessionState == SessionState.GPS_UNAVAILABLE
    var speedExpired by remember { mutableStateOf(false) }
    LaunchedEffect(gpsLost) {
        speedExpired = false
        if (gpsLost) {
            delay(SPEED_MAX_AGE_MS)
            speedExpired = true
        }
    }
    return isMotionLocked(state, speedExpired)
}

private const val SPEED_MAX_AGE_MS = 30_000L
