package net.techbuz.ridehud.sidecar

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import net.techbuz.ridehud.i18n.WatchLocales
import net.techbuz.ridehud.core.protocol.CommandType
import net.techbuz.ridehud.core.protocol.CorridorPayload
import net.techbuz.ridehud.core.protocol.FreshnessState
import net.techbuz.ridehud.core.protocol.HapticCueStage
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RidersPayload
import net.techbuz.ridehud.core.protocol.RouteMetadataPayload
import net.techbuz.ridehud.core.protocol.SessionStatePayload
import net.techbuz.ridehud.core.protocol.SettingsPayload
import net.techbuz.ridehud.core.protocol.SidecarCapabilities
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.core.protocol.SidecarPaths
import net.techbuz.ridehud.core.protocol.SyncSnapshotPayload
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.core.protocol.ThemeTokensPayload
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchCommandPayload
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import net.techbuz.ridehud.core.protocol.withSide
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

internal fun applySessionAndShouldRunService(
    store: WatchSidecarStore,
    payload: SessionStatePayload,
): Boolean {
    store.onSessionState(payload)
    return store.uiState.value.sessionState.isActiveSession()
}

internal data class NavTickApplyResult(
    val cue: HapticCueStage?,
    val shouldRunService: Boolean,
    val shouldRequestSync: Boolean,
)

// Coordinates startup and reconnect REQUEST_SYNC admission with bounded trailing retries until a /ridehud/v1/sync snapshot arrives or the session ends.
internal class WatchSyncRecoveryCoordinator(
    private val scope: CoroutineScope,
    private val sendSync: suspend () -> Boolean,
    private val monotonicClockMs: () -> Long,
    private val cooldownMs: Long = WatchSidecarRuntime.SYNC_REQUEST_COOLDOWN_MS,
    private val retryDelayMs: Long = WatchSidecarRuntime.SYNC_RETRY_DELAY_MS,
    private val maxRetries: Int = WatchSidecarRuntime.MAX_SYNC_RETRIES,
) {
    private val lock = Any()
    private var recoveryPending: Boolean = false
    private var retryAttempt: Int = 0
    private var inFlight: Boolean = false
    private var lastAttemptElapsedMs: Long = Long.MIN_VALUE
    private var retryGeneration: Long = 0L
    private var retryJob: Job? = null

    fun requestStartupSync() {
        val shouldLaunch = synchronized(lock) {
            val now = monotonicClockMs()
            if (inFlight) return@synchronized false
            if (lastAttemptElapsedMs != Long.MIN_VALUE && now - lastAttemptElapsedMs < cooldownMs) {
                return@synchronized false
            }
            inFlight = true
            lastAttemptElapsedMs = now
            true
        }
        if (shouldLaunch) launchSend()
    }

    fun markRecoveryNeededAndRequest() {
        val action = synchronized(lock) {
            if (!recoveryPending) {
                recoveryPending = true
                retryAttempt = 0
            }
            decideRecoveryActionLocked()
        }
        executeAction(action)
    }

    fun onSyncSnapshotReceived() {
        val jobToCancel = synchronized(lock) {
            recoveryPending = false
            retryAttempt = 0
            retryGeneration += 1
            val prev = retryJob
            retryJob = null
            prev
        }
        jobToCancel?.cancel()
    }

    fun onSessionEnded() = onSyncSnapshotReceived()

    private sealed interface RecoveryAction {
        data object None : RecoveryAction
        data class SendNow(val previousJob: Job? = null) : RecoveryAction
        data class ScheduleRetry(val delayMs: Long, val generation: Long, val previousJob: Job?) : RecoveryAction
    }

    private fun decideRecoveryActionLocked(): RecoveryAction {
        if (!recoveryPending || inFlight) return RecoveryAction.None
        val now = monotonicClockMs()
        val elapsed = if (lastAttemptElapsedMs == Long.MIN_VALUE) Long.MAX_VALUE else now - lastAttemptElapsedMs
        if (elapsed >= cooldownMs) {
            retryGeneration += 1
            val prev = retryJob
            retryJob = null
            inFlight = true
            lastAttemptElapsedMs = now
            return RecoveryAction.SendNow(prev)
        }
        if (retryJob?.isActive == true) return RecoveryAction.None
        val waitMs = (cooldownMs - elapsed).coerceAtLeast(1L)
        retryGeneration += 1
        val prev = retryJob
        retryJob = null
        return RecoveryAction.ScheduleRetry(waitMs, retryGeneration, prev)
    }

    private fun executeAction(action: RecoveryAction) {
        when (action) {
            RecoveryAction.None -> Unit
            is RecoveryAction.SendNow -> {
                action.previousJob?.cancel()
                launchSend()
            }
            is RecoveryAction.ScheduleRetry -> {
                action.previousJob?.cancel()
                val job = scope.launch {
                    delay(action.delayMs)
                    val next = synchronized(lock) {
                        if (retryGeneration != action.generation || !recoveryPending || inFlight) {
                            RecoveryAction.None
                        } else {
                            retryJob = null
                            inFlight = true
                            lastAttemptElapsedMs = monotonicClockMs()
                            RecoveryAction.SendNow()
                        }
                    }
                    executeAction(next)
                }
                synchronized(lock) {
                    if (retryGeneration == action.generation) {
                        retryJob = job
                    } else {
                        job.cancel()
                    }
                }
            }
        }
    }

    private fun launchSend() {
        scope.launch {
            val delivered = try {
                sendSync()
            } catch (e: CancellationException) {
                synchronized(lock) { inFlight = false }
                throw e
            } catch (_: Throwable) {
                false
            }
            val followUp = synchronized(lock) {
                inFlight = false
                if (!recoveryPending) {
                    RecoveryAction.None
                } else if (retryAttempt >= maxRetries) {
                    recoveryPending = false
                    RecoveryAction.None
                } else {
                    retryAttempt += 1
                    val delayMs = if (delivered) cooldownMs else retryDelayMs
                    retryGeneration += 1
                    val prev = retryJob
                    retryJob = null
                    RecoveryAction.ScheduleRetry(delayMs, retryGeneration, prev)
                }
            }
            executeAction(followUp)
        }
    }
}

private const val THEME_REPLY_TIMEOUT_MS = 4_000L

// One limit for sending and for the answer, so the rider never waits longer than this.
internal suspend fun themeAnswered(state: Flow<WatchHudUiState>, key: String, send: suspend () -> Boolean): Boolean =
    withTimeoutOrNull(THEME_REPLY_TIMEOUT_MS) {
        if (!send()) return@withTimeoutOrNull false
        state.first { it.themeKey == key }
        true
    } ?: false

internal fun shouldRequestIdleSyncOnPhoneReachable(before: WatchHudUiState, isReachable: Boolean): Boolean =
    isReachable && !before.sessionState.isActiveSession()

internal fun shouldRequestSyncOnPhoneReachable(before: WatchHudUiState, isReachable: Boolean): Boolean =
    isReachable && (
        !before.isPhoneReachable ||
            before.freshness == FreshnessState.STALE ||
            before.freshness == FreshnessState.DISCONNECTED ||
            before.clearGuidance
        ) && before.sessionState.isActiveSession()

internal fun applyNavTickAndShouldRunService(
    store: WatchSidecarStore,
    tick: NavTickPayload,
    fromLiveMessage: Boolean = false,
): NavTickApplyResult {
    val update = store.onNavTickDetailed(tick, fromLiveMessage = fromLiveMessage)
    return NavTickApplyResult(
        cue = update.hapticCue,
        shouldRunService = store.uiState.value.sessionState.isActiveSession(),
        shouldRequestSync = update.recoveredFromSignalLoss,
    )
}

internal fun applySyncSnapshotAndShouldRunService(
    store: WatchSidecarStore,
    snapshot: SyncSnapshotPayload,
): Pair<HapticCueStage?, Boolean> {
    val cue = store.onSyncSnapshot(snapshot)
    return cue to store.uiState.value.sessionState.isActiveSession()
}

// Process-wide Sidecar state hub shared between DataLayerListenerService, WatchNavigationService, and MainActivity.
object WatchSidecarRuntime {

    val store: WatchSidecarStore = WatchSidecarStore(monotonicClockMs = { SystemClock.elapsedRealtime() })
    private val runtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var appContext: Context? = null
    private val syncRecoveryCoordinator = WatchSyncRecoveryCoordinator(
        scope = runtimeScope,
        sendSync = { appContext?.let { sendRequestSync(it) } ?: false },
        monotonicClockMs = { SystemClock.elapsedRealtime() },
    )
    @Volatile
    private var settingsLoaded = false

    fun loadPersistedSettings(context: Context) {
        if (settingsLoaded) return
        settingsLoaded = true
        val appContext = context.applicationContext
        runtimeScope.launch {
            runCatching { WatchPreferencesRepository(appContext).load() }
                .onSuccess { persisted ->
                    store.applyPersistedSettings(
                        settings = persisted.settings,
                        themeTokens = persisted.themeTokens,
                        screenMode = persisted.screenMode,
                        notificationPrompted = persisted.notificationPrompted,
                    )
                    if (WatchLocales.applyFromPhone(appContext, persisted.settings.languageTag)) {
                        WatchNavigationService.refreshIfRunning(appContext)
                    }
                }
                .onFailure {
                    Log.w(TAG, "Failed to load persisted watch settings", it)
                    store.markSettingsLoaded()
                }
        }
    }

    fun handleDataPayload(context: Context, path: String, jsonPayload: String) {
        when (path) {
            SidecarPaths.SESSION -> runCatching {
                val payload = SidecarJson.decodeFromString<SessionStatePayload>(jsonPayload)
                val shouldRun = applySessionAndShouldRunService(store, payload)
                syncWatchServiceLifecycle(context, shouldRun)
            }.onFailure { Log.w(TAG, "Invalid session payload", it) }

            SidecarPaths.ROUTE -> runCatching {
                store.onRouteMetadata(SidecarJson.decodeFromString<RouteMetadataPayload>(jsonPayload))
            }.onFailure { Log.w(TAG, "Invalid route payload", it) }

            SidecarPaths.NAV_SNAPSHOT -> runCatching {
                val tick = SidecarJson.decodeFromString<NavTickPayload>(jsonPayload)
                val (cue, shouldRun, shouldRequestSync) = applyNavTickAndShouldRunService(store, tick)
                if (cue != null) WatchHapticsController(context).play(cue, tick.maneuverType.withSide(tick.maneuverModifier))
                if (shouldRequestSync) requestRecoverySync(context)
                syncWatchServiceLifecycle(context, shouldRun)
            }.onFailure { Log.w(TAG, "Invalid nav_snapshot payload", it) }

            SidecarPaths.SETTINGS -> runCatching {
                val settings = SidecarJson.decodeFromString<SettingsPayload>(jsonPayload)
                store.onSettings(settings)
                val appContext = context.applicationContext
                if (WatchLocales.applyFromPhone(appContext, settings.languageTag)) {
                    WatchNavigationService.refreshIfRunning(appContext)
                }
                runtimeScope.launch {
                    runCatching { WatchPreferencesRepository(appContext).save(settings) }
                }
            }.onFailure { Log.w(TAG, "Invalid settings payload", it) }

            SidecarPaths.THEME_TOKENS -> runCatching {
                val tokens = SidecarJson.decodeFromString<ThemeTokensPayload>(jsonPayload)
                store.onThemeTokens(tokens)
                val appContext = context.applicationContext
                runtimeScope.launch {
                    runCatching { WatchPreferencesRepository(appContext).saveThemeTokens(tokens) }
                }
            }.onFailure { Log.w(TAG, "Invalid theme_tokens payload", it) }

            SidecarPaths.CORRIDOR -> runCatching {
                store.onCorridor(SidecarJson.decodeFromString<CorridorPayload>(jsonPayload))
            }.onFailure { Log.w(TAG, "Invalid corridor payload", it) }
        }
    }

    fun handleMessage(context: Context, path: String, data: ByteArray) {
        when (path) {
            SidecarPaths.NAV -> runCatching {
                val tick = SidecarJson.decodeFromBytes<NavTickPayload>(data)
                val (cue, shouldRun, shouldRequestSync) = applyNavTickAndShouldRunService(store, tick, fromLiveMessage = true)
                if (cue != null) WatchHapticsController(context).play(cue, tick.maneuverType.withSide(tick.maneuverModifier))
                if (shouldRequestSync) requestRecoverySync(context)
                syncWatchServiceLifecycle(context, shouldRun)
            }.onFailure { Log.w(TAG, "Invalid nav tick", it) }

            SidecarPaths.RIDERS -> runCatching {
                store.onRiders(SidecarJson.decodeFromBytes<RidersPayload>(data))
                // Without the error, which quotes what it could not read.
            }.onFailure { Log.w(TAG, "Invalid riders") }

            SidecarPaths.SYNC -> runCatching {
                val snapshot = SidecarJson.decodeFromBytes<SyncSnapshotPayload>(data)
                val (cue, shouldRun) = applySyncSnapshotAndShouldRunService(store, snapshot)
                syncRecoveryCoordinator.onSyncSnapshotReceived()
                val maneuverType = snapshot.nav?.let { it.maneuverType.withSide(it.maneuverModifier) } ?: ManeuverType.UNKNOWN
                if (cue != null) WatchHapticsController(context).play(cue, maneuverType)
                val appContext = context.applicationContext
                snapshot.settings?.let {
                    if (WatchLocales.applyFromPhone(appContext, it.languageTag)) {
                        WatchNavigationService.refreshIfRunning(appContext)
                    }
                }
                runtimeScope.launch {
                    val prefs = WatchPreferencesRepository(appContext)
                    snapshot.settings?.let { runCatching { prefs.save(it) } }
                    snapshot.themeTokens?.let { runCatching { prefs.saveThemeTokens(it) } }
                }
                syncWatchServiceLifecycle(context, shouldRun)
            }.onFailure { Log.w(TAG, "Invalid sync snapshot", it) }
        }
    }

    fun onPhoneCapabilityUpdated(context: Context, isReachable: Boolean) {
        val before = store.uiState.value
        store.onPhoneReachabilityChanged(isReachable)
        if (shouldRequestSyncOnPhoneReachable(before, isReachable)) {
            requestRecoverySync(context)
        } else if (shouldRequestIdleSyncOnPhoneReachable(before, isReachable)) {
            // Idle watches take one cooldown-limited sync; retries would repeat on every reconnect with no ride.
            requestStartupSync(context)
        }
    }

    fun requestStartupSync(context: Context) {
        appContext = context.applicationContext
        syncRecoveryCoordinator.requestStartupSync()
    }

    private fun requestRecoverySync(context: Context) {
        appContext = context.applicationContext
        syncRecoveryCoordinator.markRecoveryNeededAndRequest()
    }

    // True once the phone answers with this theme. Until then the watch keeps its old one.
    suspend fun requestTheme(context: Context, tokens: ThemeTokens): Boolean = themeAnswered(store.uiState, tokens.id) {
        sendCommand(
            context = context,
            command = WatchCommandPayload(
                commandId = UUID.randomUUID().toString(),
                type = CommandType.SET_THEME,
                // Legacy phones read only the enum; newer phones prefer the key so custom themes round-trip.
                themeId = ThemeCatalog.themeIdFor(tokens.id),
                themeKey = tokens.id,
                timestampMs = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun sendHudStyleCommand(context: Context, style: WatchHudStyle) {
        store.selectHudStyleLocally(style)
        runCatching { WatchPreferencesRepository(context.applicationContext).saveHudStyle(style) }
        sendCommand(
            context = context,
            command = WatchCommandPayload(
                commandId = UUID.randomUUID().toString(),
                type = CommandType.SET_HUD_STYLE,
                hudStyle = style,
                timestampMs = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun sendPrefsCommand(
        context: Context,
        unitSystem: UnitSystem? = null,
        hapticsEnabled: Boolean? = null,
        mirrorHazards: Boolean? = null,
        freeRoamMap: Boolean? = null,
    ) {
        store.applyLocalPrefs(
            unitSystem = unitSystem,
            hapticsEnabled = hapticsEnabled,
            mirrorHazards = mirrorHazards,
            freeRoamMap = freeRoamMap,
        )
        runCatching {
            WatchPreferencesRepository(context.applicationContext).savePrefsUpdate(
                unitSystem = unitSystem,
                hapticsEnabled = hapticsEnabled,
                mirrorHazards = mirrorHazards,
                freeRoamMap = freeRoamMap,
            )
        }
        sendCommand(
            context = context,
            command = WatchCommandPayload(
                commandId = UUID.randomUUID().toString(),
                type = CommandType.SET_PREFS,
                unitSystem = unitSystem,
                hapticsEnabled = hapticsEnabled,
                mirrorHazards = mirrorHazards,
                freeRoamMap = freeRoamMap,
                timestampMs = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun setScreenMode(context: Context, mode: WatchScreenMode) {
        store.setScreenMode(mode)
        runCatching { WatchPreferencesRepository(context.applicationContext).saveScreenMode(mode) }
            .onFailure { Log.w(TAG, "Failed to persist screenMode", it) }
    }

    fun markNotificationPrompted(context: Context) {
        store.setNotificationPrompted(true)
        val appContext = context.applicationContext
        runtimeScope.launch {
            runCatching { WatchPreferencesRepository(appContext).saveNotificationPrompted(true) }
                .onFailure { Log.w(TAG, "Failed to persist notificationPrompted", it) }
        }
    }

    fun onServiceDegraded(reason: WatchServiceDegradedReason?) {
        store.setServiceDegradedReason(reason)
    }

    suspend fun sendStopNavCommand(context: Context, sessionId: String) {
        sendCommand(
            context = context,
            command = WatchCommandPayload(
                commandId = UUID.randomUUID().toString(),
                type = CommandType.STOP_NAV,
                sessionId = sessionId,
                timestampMs = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun sendRequestSync(context: Context): Boolean {
        val current = store.uiState.value
        return sendCommand(
            context = context,
            command = WatchCommandPayload(
                commandId = UUID.randomUUID().toString(),
                type = CommandType.REQUEST_SYNC,
                sessionId = current.activeSessionId,
                knownRevision = current.routeRevision,
                timestampMs = System.currentTimeMillis(),
            ),
        )
    }

    private suspend fun sendCommand(context: Context, command: WatchCommandPayload): Boolean {
        val nodeId = withTimeoutOrNull(COMMAND_SEND_TIMEOUT_MS) { resolvePreferredPhoneNodeId(context) } ?: return false
        val bytes = SidecarJson.encodeToBytes(command)
        val sent = withTimeoutOrNull(COMMAND_SEND_TIMEOUT_MS) {
            runCatching {
                Wearable.getMessageClient(context).sendMessage(nodeId, SidecarPaths.CMD, bytes).await()
            }.onFailure { Log.w(TAG, "Failed to send command ${command.type}", it) }.isSuccess
        }
        if (sent == null) {
            Log.w(TAG, "Timed out sending command ${command.type}")
            return false
        }
        return sent
    }

    fun advertiseWatchCapability(context: Context) {
        Wearable.getCapabilityClient(context).addLocalCapability(SidecarCapabilities.WATCH)
    }

    suspend fun resolvePreferredPhoneNodeId(context: Context): String? {
        val capNodes = runCatching {
            Wearable.getCapabilityClient(context)
                .getCapability(SidecarCapabilities.PHONE, CapabilityClient.FILTER_REACHABLE)
                .await()
                .nodes
        }.getOrDefault(emptySet())
        pickPreferredNode(capNodes)?.let { return it.id }

        // Fall back to connectedNodes when GMS static capability replication lags on fresh installs or emulators.
        val connected = runCatching {
            Wearable.getNodeClient(context).connectedNodes.await()
        }.getOrDefault(emptyList())
        return pickPreferredNode(connected)?.id
    }

    private fun pickPreferredNode(nodes: Collection<Node>): Node? {
        if (nodes.isEmpty()) return null
        return nodes.firstOrNull { it.isNearby } ?: nodes.first()
    }

    private fun syncWatchServiceLifecycle(context: Context, active: Boolean) {
        if (active) {
            WatchNavigationService.start(context, fromBackground = true)
        } else {
            syncRecoveryCoordinator.onSessionEnded()
            WatchNavigationService.stop(context)
        }
    }

    internal const val SYNC_REQUEST_COOLDOWN_MS = 3_000L
    internal const val SYNC_RETRY_DELAY_MS = 1_500L
    internal const val MAX_SYNC_RETRIES = 3
    private const val COMMAND_SEND_TIMEOUT_MS = 2_500L
    private const val TAG = "WatchSidecar"
}
