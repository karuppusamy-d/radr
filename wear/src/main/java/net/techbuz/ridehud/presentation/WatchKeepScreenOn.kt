package net.techbuz.ridehud.presentation

import net.techbuz.ridehud.sidecar.WatchHudUiState
import net.techbuz.ridehud.sidecar.WatchScreenMode

internal fun shouldKeepScreenOn(
    state: WatchHudUiState,
    isAmbient: Boolean,
    isResumed: Boolean = true,
): Boolean = isResumed && state.screenMode == WatchScreenMode.ALWAYS_ON && state.sessionState.isActiveSession() && !isAmbient

internal data class KeepScreenOnSyncKey(
    val active: Boolean,
    val resumeGeneration: Int,
)

internal fun keepScreenOnSyncKey(active: Boolean, resumeGeneration: Int): KeepScreenOnSyncKey =
    KeepScreenOnSyncKey(active = active, resumeGeneration = resumeGeneration)

// Drives Activity Window FLAG_KEEP_SCREEN_ON directly instead of View.setKeepScreenOn, which can stay stuck on Wear OS 6.
internal class WatchKeepScreenOnController(
    private val addFlag: () -> Unit,
    private val clearFlag: () -> Unit,
) {
    private var applied: Boolean? = null

    fun update(shouldKeepOn: Boolean) {
        if (applied == shouldKeepOn) return
        applied = shouldKeepOn
        if (shouldKeepOn) addFlag() else clearFlag()
    }

    fun clear() {
        applied = false
        clearFlag()
    }
}
