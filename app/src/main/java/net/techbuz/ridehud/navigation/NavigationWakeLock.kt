package net.techbuz.ridehud.navigation

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock

// Keeps the phone CPU awake during active rides so Doze does not freeze heartbeats, replay timers, or Wearable IPC.
class NavigationWakeLockController(
    private val acquireLock: (Long) -> Unit,
    private val releaseLock: () -> Unit,
    private val isLockHeld: () -> Boolean,
    private val monotonicClockMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val renewIntervalMs: Long = DEFAULT_RENEW_INTERVAL_MS,
) {
    private var lastAcquireMs: Long = Long.MIN_VALUE

    @Synchronized
    fun onSessionActive() {
        val now = monotonicClockMs()
        if (!isLockHeld() || lastAcquireMs == Long.MIN_VALUE || now - lastAcquireMs >= renewIntervalMs) {
            acquireLock(timeoutMs)
            lastAcquireMs = now
        }
    }

    @Synchronized
    fun onSessionInactive() {
        if (isLockHeld()) {
            releaseLock()
        }
        lastAcquireMs = Long.MIN_VALUE
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30 * 60 * 1_000L
        const val DEFAULT_RENEW_INTERVAL_MS = 5 * 60 * 1_000L
        private const val WAKE_LOCK_TAG = "RideHud:NavigationWakeLock"

        fun forContext(context: Context): NavigationWakeLockController {
            val powerManager = context.applicationContext.getSystemService(PowerManager::class.java)
            val wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)?.apply {
                setReferenceCounted(false)
            }
            return NavigationWakeLockController(
                acquireLock = { timeout ->
                    if (wakeLock != null) {
                        try {
                            wakeLock.acquire(timeout)
                        } catch (_: RuntimeException) {
                        }
                    }
                },
                releaseLock = {
                    if (wakeLock != null && wakeLock.isHeld) {
                        try {
                            wakeLock.release()
                        } catch (_: RuntimeException) {
                        }
                    }
                },
                isLockHeld = { wakeLock?.isHeld == true },
            )
        }
    }
}
