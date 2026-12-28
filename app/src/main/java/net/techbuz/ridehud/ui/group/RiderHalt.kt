package net.techbuz.ridehud.ui.group

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.RiderSafetyPolicy
import kotlin.math.roundToInt

// Whether the rider has really stopped, and not only slowed down: close to 0 for a while without a break.
internal class RiderHalt {
    // When it counts as a halt, null while riding. A phone that has not moved yet lies on a table.
    private var haltAtMs: Long? = Long.MIN_VALUE

    // [speedKmh] is null when the phone does not know it. During directions that is a tunnel and no halt.
    fun onSpeed(speedKmh: Int?, hasDirections: Boolean, nowMs: Long) {
        when {
            speedKmh == null -> if (hasDirections) haltAtMs = null
            speedKmh > MAX_STILL_KMH -> haltAtMs = null
            haltAtMs == null -> haltAtMs = nowMs + MIN_STILL_MS
        }
    }

    // 0 at a halt, null while there is none in sight.
    fun msLeft(nowMs: Long): Long? = haltAtMs?.let { if (it <= nowMs) 0 else it - nowMs }

    companion object {
        const val MAX_STILL_KMH = 2
        const val MIN_STILL_MS = 5_000L
    }
}

// How the rider moves, as far as the phone knows.
internal data class RiderMotion(
    // Null without a position.
    val speedKmh: Int?,
    val hasDirections: Boolean,
    // At 8 km/h or more, as for all controls.
    val isLocked: Boolean,
    // False for a passenger, and for a rider who has switched the lock off.
    val canLock: Boolean,
)

// Reports how the rider moves while the window is visible, and once when it no longer is.
@Composable
internal fun RiderMotionEffect(motion: RiderMotion, onMotion: (RiderMotion) -> Unit, onHidden: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hidden by rememberUpdatedState(onHidden)
    // Again at each return to the window, also with the same motion.
    LaunchedEffect(lifecycle, motion) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { onMotion(motion) } }
    LifecycleStartEffect(Unit) { onStopOrDispose { hidden() } }
}

// Null when the phone does not know. The directions themselves say 0 then, which is not a halt.
internal fun riderSpeedKmh(tick: NavTickPayload?, hasDirections: Boolean, fix: LocationFix?, nowEpochMs: Long): Int? {
    val fresh = fix?.takeIf { nowEpochMs - it.timestampEpochMs <= RiderSafetyPolicy.FIX_MAX_AGE_MS }
    // A position from phone masts comes without a speed, which Android reports as 0.
    if (fresh != null && fresh.horizontalAccuracyMeters > MAX_ROUGHNESS_METERS) return null
    val ofFix = fresh?.let { (it.speedMetersPerSecond * 3.6).roundToInt() }
    if (!hasDirections) return ofFix
    val ofDirections = tick?.takeIf { it.state != SessionState.GPS_UNAVAILABLE }?.speedKmh ?: return null
    return maxOf(ofDirections, ofFix ?: 0)
}

private const val MAX_ROUGHNESS_METERS = 100.0
