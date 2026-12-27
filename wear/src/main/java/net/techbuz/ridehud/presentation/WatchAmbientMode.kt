package net.techbuz.ridehud.presentation

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.wear.ambient.AmbientLifecycleObserver
import androidx.wear.compose.foundation.AmbientMode
import androidx.wear.compose.foundation.AmbientModeManager
import com.google.wear.Sdk
import com.google.wear.services.ambient.AmbientManager
import kotlinx.coroutines.suspendCancellableCoroutine

// API 36+ (Wear OS 6+) uses rememberAmbientModeManager() when wear-sdk exposes AmbientManager; otherwise fall back to AmbientLifecycleObserver.
internal fun usePlatformAmbientModeManager(
    sdkInt: Int = Build.VERSION.SDK_INT,
    hasPlatformAmbientManager: Boolean = true,
): Boolean = sdkInt >= 36 && hasPlatformAmbientManager

internal fun isPlatformAmbientManagerAvailable(context: Context): Boolean = try {
    Sdk.getWearManager(context.applicationContext, AmbientManager::class.java) != null
} catch (_: Throwable) {
    false
}

internal class LegacyAmbientModeManager : AmbientModeManager {
    private var ambientMode: AmbientMode by mutableStateOf(AmbientMode.Interactive)
    private val oneShotTickCallbacks = mutableListOf<() -> Unit>()

    override val currentAmbientMode: AmbientMode
        get() = ambientMode

    override suspend fun withAmbientTick(block: () -> Unit) {
        suspendCancellableCoroutine { co ->
            val callback: () -> Unit = { co.resumeWith(runCatching(block)) }
            oneShotTickCallbacks.add(callback)
            co.invokeOnCancellation { oneShotTickCallbacks.remove(callback) }
        }
    }

    val callback: AmbientLifecycleObserver.AmbientLifecycleCallback =
        object : AmbientLifecycleObserver.AmbientLifecycleCallback {
            override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
                ambientMode = AmbientMode.Ambient(
                    isBurnInProtectionRequired = ambientDetails.burnInProtectionRequired,
                    isLowBitAmbientSupported = ambientDetails.deviceHasLowBitAmbient,
                )
            }

            override fun onExitAmbient() {
                ambientMode = AmbientMode.Interactive
            }

            override fun onUpdateAmbient() {
                // Snapshot and clear before invoking so resumed coroutines can safely register the next tick.
                val pending = oneShotTickCallbacks.toList()
                oneShotTickCallbacks.clear()
                pending.forEach { it() }
            }
        }
}
