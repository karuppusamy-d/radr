package com.radr.app.sidecar

import com.radr.app.data.settings.RadrSettings
import com.radr.app.data.settings.ThemeStudioState
import com.radr.core.protocol.SettingsPayload
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.ThemeTokensPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// Mirrors phone settings and Theme Studio tokens to the watch whenever they change, ride or no ride.
@OptIn(FlowPreview::class)
class SidecarStatePublisher(
    private val settings: Flow<RadrSettings>,
    private val themeStudio: Flow<ThemeStudioState>,
    private val transport: () -> PhoneSidecarTransport,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
) {
    @Volatile
    var latestSettings: SettingsPayload? = null
        private set

    @Volatile
    var latestThemeTokens: ThemeTokensPayload? = null
        private set

    private var jobs: List<Job> = emptyList()

    fun start() {
        if (jobs.isNotEmpty()) return
        // Timestamps are zeroed before distinctUntilChanged so only real changes reach the Data Layer.
        val settingsJob = scope.launch {
            combine(settings, themeStudio) { s, studio -> wireSettings(s, studio) }
                .distinctUntilChanged()
                .debounce(debounceMs)
                .collect { payload ->
                    val stamped = payload.copy(timestampMs = now())
                    latestSettings = stamped
                    publishCount += 1
                    runCatching { transport().putSettings(stamped) }
                }
        }
        val tokensJob = scope.launch {
            themeStudio.map { it.toWire(0L) }
                .distinctUntilChanged()
                .debounce(debounceMs)
                .collect { payload ->
                    val stamped = payload.copy(timestampMs = now())
                    latestThemeTokens = stamped
                    publishCount += 1
                    runCatching { transport().putThemeTokens(stamped) }
                }
        }
        jobs = listOf(settingsJob, tokensJob)
    }

    // Re-sends the latest state with fresh timestamps so a watch that missed DataItems converges.
    suspend fun republish() {
        latestSettings?.let { runCatching { transport().putSettings(it.copy(timestampMs = now())) } }
        latestThemeTokens?.let { runCatching { transport().putThemeTokens(it.copy(timestampMs = now())) } }
        publishCount += 1
    }

    @Volatile
    var publishCount: Int = 0
        private set

    fun stop() {
        jobs.forEach { it.cancel() }
        jobs = emptyList()
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 260L

        fun wireSettings(settings: RadrSettings, studio: ThemeStudioState): SettingsPayload {
            val themeId = studio.themeId.takeIf { it != ThemeId.UNKNOWN } ?: settings.themeId
            return settings.copy(themeId = themeId).toWirePayload(timestampMs = 0L)
        }
    }
}
