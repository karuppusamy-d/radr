package net.techbuz.ridehud.sidecar

import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.navigation.WatchPrefsUpdate
import net.techbuz.ridehud.core.protocol.CommandAckPayload
import net.techbuz.ridehud.core.protocol.CommandType
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SessionStatePayload
import net.techbuz.ridehud.core.protocol.SettingsPayload
import net.techbuz.ridehud.core.protocol.SyncSnapshotPayload
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.ThemeTokensPayload
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchCommandPayload
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// Mirrors phone settings and Theme Studio watch tokens to the watch and handles watch commands while NavigationService is idle.
@OptIn(FlowPreview::class)
class SidecarStatePublisher(
    private val settings: Flow<RideHudSettings>,
    private val themeStudio: Flow<ThemeStudioState>,
    private val transport: () -> PhoneSidecarTransport,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val isActiveSessionRunning: () -> Boolean = { false },
    private val onWatchThemeSelected: suspend (String) -> Boolean = { false },
    private val onWatchHudStyleSelected: suspend (WatchHudStyle) -> Boolean = { true },
    // Returns null when accepted or a short machine-readable rejection reason when persistence/activation fails.
    private val onWatchPrefsUpdated: suspend (WatchPrefsUpdate) -> String? = { null },
    private val languageTag: Flow<String?> = flowOf(null),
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
            combine(settings, themeStudio, languageTag) { s, studio, lang -> wireSettings(s, studio, lang) }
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
        val commandJob = scope.launch {
            transport().incomingCommands.collect { command ->
                // Active sessions own command handling while NavigationService is running.
                if (isActiveSessionRunning()) return@collect
                handleIdleCommand(command)
            }
        }
        jobs = listOf(settingsJob, tokensJob, commandJob)
    }

    private suspend fun handleIdleCommand(command: WatchCommandPayload) {
        val currentTransport = transport()
        when (command.type) {
            CommandType.SET_THEME -> {
                val key = command.themeKey?.takeIf { it.isNotBlank() }
                    ?: command.themeId?.takeIf { it != ThemeId.UNKNOWN && it != ThemeId.CUSTOM }?.name
                val accepted = key != null && runCatching { onWatchThemeSelected(key) }.getOrDefault(false)
                if (accepted) resendTheme(key)
                runCatching {
                    currentTransport.sendCommandAck(
                        CommandAckPayload(
                            commandId = command.commandId,
                            accepted = accepted,
                            reason = if (accepted) null else "invalid_theme",
                            timestampMs = now(),
                        ),
                    )
                }
            }
            CommandType.SET_HUD_STYLE -> {
                val style = command.hudStyle
                val valid = style != null && style != WatchHudStyle.UNKNOWN
                val accepted = if (!valid) {
                    false
                } else {
                    try {
                        onWatchHudStyleSelected(style)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        false
                    }
                }
                val reason = when {
                    accepted -> null
                    !valid -> "invalid_hud_style"
                    else -> "persist_failed"
                }
                if (!accepted) republishAuthoritativeSettings(currentTransport)
                runCatching {
                    currentTransport.sendCommandAck(
                        CommandAckPayload(
                            commandId = command.commandId,
                            accepted = accepted,
                            reason = reason,
                            timestampMs = now(),
                        ),
                    )
                }
            }
            CommandType.SET_PREFS -> {
                val update = WatchPrefsUpdate(
                    unitSystem = command.unitSystem?.takeIf { it != UnitSystem.UNKNOWN },
                    hapticsEnabled = command.hapticsEnabled,
                    mirrorHazards = command.mirrorHazards,
                    freeRoamMap = command.freeRoamMap,
                )
                val valid = update.unitSystem != null || update.hapticsEnabled != null || update.mirrorHazards != null || update.freeRoamMap != null
                val rejectionReason = if (!valid) {
                    "empty_prefs"
                } else {
                    try {
                        onWatchPrefsUpdated(update)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        "persist_failed"
                    }
                }
                val accepted = rejectionReason == null
                if (!accepted) republishAuthoritativeSettings(currentTransport)
                runCatching {
                    currentTransport.sendCommandAck(
                        CommandAckPayload(
                            commandId = command.commandId,
                            accepted = accepted,
                            reason = rejectionReason,
                            timestampMs = now(),
                        ),
                    )
                }
            }
            CommandType.REQUEST_SYNC -> {
                val ts = now()
                val snapshot = SyncSnapshotPayload(
                    session = SessionStatePayload(
                        sessionId = "idle",
                        routeRevision = 0,
                        state = SessionState.IDLE,
                        riderProfile = latestSettings?.riderProfile ?: RiderProfile.MOTORCYCLE,
                        timestampMs = ts,
                    ),
                    settings = latestSettings?.copy(timestampMs = ts),
                    themeTokens = latestThemeTokens?.copy(timestampMs = ts),
                    timestampMs = ts,
                )
                runCatching { currentTransport.sendSyncSnapshot(snapshot) }
                runCatching {
                    currentTransport.sendCommandAck(
                        CommandAckPayload(commandId = command.commandId, accepted = true, timestampMs = ts),
                    )
                }
            }
            CommandType.STOP_NAV, CommandType.UNKNOWN -> Unit
        }
    }

    // Reads live settings directly so rejection reconciliation works even before the initial debounce settles.
    private suspend fun republishAuthoritativeSettings(currentTransport: PhoneSidecarTransport) {
        val current = runCatching { wireSettings(settings.first(), themeStudio.first(), languageTag.first()) }.getOrNull()
            ?: latestSettings
            ?: return
        val stamped = current.copy(timestampMs = now())
        latestSettings = stamped
        runCatching { currentTransport.putSettings(stamped) }
    }

    // A watch that asks for the theme it was already sent never got it, and the flow in start() only sends changes.
    suspend fun resendTheme(key: String) {
        val sent = latestThemeTokens?.takeIf { it.activeThemeKey == key } ?: return
        runCatching { transport().putThemeTokens(sent.copy(timestampMs = now())) }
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

        fun wireSettings(settings: RideHudSettings, studio: ThemeStudioState, languageTag: String? = null): SettingsPayload {
            val themeId = studio.themeId.takeIf { it != ThemeId.UNKNOWN } ?: settings.themeId
            return settings.copy(themeId = themeId).toWirePayload(timestampMs = 0L).copy(languageTag = languageTag)
        }
    }
}
