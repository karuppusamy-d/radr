package net.techbuz.ridehud.presentation

import android.content.Context
import android.os.PowerManager
import net.techbuz.ridehud.sidecar.WatchHudUiState
import net.techbuz.ridehud.core.protocol.FreshnessState
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.TurnLead
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.max

// Decides when "Wake for turns" lights the screen: before a turn, off route, and briefly when the position is lost.
internal class WatchTurnWake {
    private var restAtMs = Long.MIN_VALUE
    private var positionLost = false
    // The turn the screen is lit for.
    var nearTurn: String? = null
        private set
    private var nearFromMeters = 0

    // Milliseconds until the screen may rest; 0 when it may rest now.
    fun restInMs(state: WatchHudUiState, nowMs: Long): Long {
        if (state.sessionState == SessionState.ARRIVED) {
            // Keeps the time left, or the screen would go dark on the arrival itself.
            nearTurn = null
            return (restAtMs - nowMs).takeIf { restAtMs > nowMs } ?: 0L
        }
        if (!state.sessionState.isActiveSession()) {
            reset()
            return 0L
        }
        val lost = state.hasLostPosition()
        if (lost) {
            // Frozen guidance must not hold the screen on, so losing the position only wakes it once.
            if (!positionLost) restAtMs = nowMs + LINGER_MS
        } else if (state.isOffRoute() || isTurnNear(state)) {
            restAtMs = nowMs + LINGER_MS
        }
        positionLost = lost
        return if (restAtMs > nowMs) restAtMs - nowMs else 0L
    }

    fun reset() {
        restAtMs = Long.MIN_VALUE
        positionLost = false
        nearTurn = null
    }

    private fun isTurnNear(state: WatchHudUiState): Boolean {
        val distance = state.distanceToManeuverMeters ?: return false
        val lead = TurnLead.meters(state.speedKmh, state.riderProfile, state.maneuverType)
        // A new route numbers its turns from the start again.
        val turn = state.maneuverId?.let { "${state.routeRevision}:$it" }
        val alreadyNear = turn != null && nearTurn == turn
        // Braking shortens the lead, which must not put the screen to sleep just before the turn.
        val from = if (alreadyNear) max(lead, nearFromMeters) else lead
        val near = distance <= if (alreadyNear) from + TurnLead.HYSTERESIS_METERS else from
        nearTurn = turn.takeIf { near }
        nearFromMeters = from
        return near
    }

    companion object {
        const val LINGER_MS = 5_000L
    }
}

internal fun WatchHudUiState.hasLostPosition(): Boolean =
    sessionState == SessionState.GPS_UNAVAILABLE || clearGuidance ||
        freshness == FreshnessState.GPS_UNAVAILABLE || freshness == FreshnessState.STALE || freshness == FreshnessState.DISCONNECTED

internal fun WatchHudUiState.isOffRoute(): Boolean =
    sessionState == SessionState.OFF_ROUTE || sessionState == SessionState.REROUTING

// Whether lighting the screen would show RideHud, and not the watch face or another app.
internal class HudPresence {
    private var started = false
    val inFront = MutableStateFlow(false)

    fun onStart() {
        started = true
        inFront.value = true
    }

    // Without always-on, the dark screen stops the HUD too, and the next turn must still light it.
    fun onStop(isScreenOn: Boolean) {
        started = false
        inFront.value = !isScreenOn
    }

    // Wear OS can return to the watch face while the screen is dark, which only shows once it is lit.
    fun onLit(isScreenOn: Boolean) {
        if (isScreenOn && !started) inFront.value = false
    }
}

// Lights the screen from always-on, which a window flag cannot do, and keeps it lit until released.
internal class TurnScreenLock(private val acquire: () -> Unit, private val release: () -> Unit, private val isHeld: () -> Boolean) {
    private var awake = false
    private var turn: String? = null

    fun release() {
        if (awake) release.invoke()
        awake = false
        turn = null
    }

    // Lights the screen once per turn, so a screen the rider covers with a palm stays dark until the next one.
    fun hold(nearTurn: String?, isMoving: Boolean) {
        val nextTurn = nearTurn != null && nearTurn != turn
        val ridesOnAfterLongStop = isMoving && !isHeld()
        if (nearTurn != null) turn = nearTurn
        if (awake && !nextTurn && !ridesOnAfterLongStop) return
        awake = true
        acquire()
    }

    companion object {
        // A long stop beside a turn falls back to the watch's own timeout.
        private const val MAX_HOLD_MS = 10 * 60_000L

        fun create(context: Context, onLit: () -> Unit): TurnScreenLock {
            val power = context.getSystemService(PowerManager::class.java)
            @Suppress("DEPRECATION")
            val lock = power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "ridehud:turn")
                .apply { setReferenceCounted(false) }
            return TurnScreenLock(
                acquire = {
                    lock.acquire(MAX_HOLD_MS)
                    onLit()
                },
                release = { if (lock.isHeld) lock.release() },
                isHeld = lock::isHeld,
            )
        }
    }
}
