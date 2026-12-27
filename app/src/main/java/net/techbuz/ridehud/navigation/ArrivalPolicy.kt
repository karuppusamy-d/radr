package net.techbuz.ridehud.navigation

import net.techbuz.ridehud.domain.navigation.NavigationProgress
import net.techbuz.ridehud.domain.navigation.RiderSafetyPolicy
import net.techbuz.ridehud.core.protocol.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

object ArrivalPolicy {
    private const val LEFT_DESTINATION_METERS = 100

    // Parking, walking off the line or losing GPS under a roof is still an arrival; only riding away is not.
    fun rodeOn(progress: NavigationProgress): Boolean =
        (progress.state == SessionState.NAVIGATING || progress.state == SessionState.OFF_ROUTE) &&
            progress.speedKmh >= RiderSafetyPolicy.MOTION_LOCKOUT_SPEED_KMH &&
            (progress.remainingDistanceMeters ?: 0) >= LEFT_DESTINATION_METERS
}

// Leaves time to read the arrival on phone and watch, then ends the ride even if the rider forgets to.
class ArrivalCountdown(private val scope: CoroutineScope, private val now: () -> Long = System::currentTimeMillis) {
    private var job: Job? = null

    // Kept until cancel, so the ride log ends at the arrival and not at the end of the countdown.
    var arrivedAtEpochMs: Long? = null
        private set
    val isRunning: Boolean get() = arrivedAtEpochMs != null

    // Someone riding slowly past the destination needs longer than the countdown to get clear of it, so it waits for them to stop.
    fun onState(state: SessionState, isMoving: () -> Boolean, onFinished: () -> Unit) {
        if (state != SessionState.ARRIVED) return cancel()
        if (isRunning) return
        arrivedAtEpochMs = now()
        job = scope.launch {
            delay(LINGER_MS)
            while (isMoving()) delay(RECHECK_MS)
            onFinished()
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        arrivedAtEpochMs = null
    }

    companion object {
        const val LINGER_MS = 30_000L
        private const val RECHECK_MS = 1_000L
    }
}
