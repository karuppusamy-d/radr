package com.radr.app.sidecar

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.radr.core.protocol.CommandType
import com.radr.core.protocol.CorridorPayload
import com.radr.core.protocol.HapticCueStage
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RouteMetadataPayload
import com.radr.core.protocol.SessionStatePayload
import com.radr.core.protocol.SettingsPayload
import com.radr.core.protocol.SidecarCapabilities
import com.radr.core.protocol.SidecarJson
import com.radr.core.protocol.SidecarPaths
import com.radr.core.protocol.SyncSnapshotPayload
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeTokens
import com.radr.core.protocol.ThemeTokensPayload
import com.radr.core.protocol.WatchCommandPayload
import com.radr.core.protocol.WatchHudStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.UUID

internal fun applySessionAndShouldRunService(
    store: WatchSidecarStore,
    payload: SessionStatePayload,
): Boolean {
    store.onSessionState(payload)
    return store.uiState.value.sessionState.isActiveSession()
}

internal fun applyNavTickAndShouldRunService(
    store: WatchSidecarStore,
    tick: NavTickPayload,
    fromLiveMessage: Boolean = false,
): Pair<HapticCueStage?, Boolean> {
    val cue = store.onNavTick(tick, fromLiveMessage = fromLiveMessage)
    return cue to store.uiState.value.sessionState.isActiveSession()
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
                        keepScreenOn = persisted.keepScreenOn,
                        notificationPrompted = persisted.notificationPrompted,
                    )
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
                val (cue, shouldRun) = applyNavTickAndShouldRunService(store, tick)
                if (cue != null) WatchHapticsController(context).play(cue, tick.maneuverType)
                syncWatchServiceLifecycle(context, shouldRun)
            }.onFailure { Log.w(TAG, "Invalid nav_snapshot payload", it) }

            SidecarPaths.SETTINGS -> runCatching {
                val settings = SidecarJson.decodeFromString<SettingsPayload>(jsonPayload)
                store.onSettings(settings)
                val appContext = context.applicationContext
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
                val (cue, shouldRun) = applyNavTickAndShouldRunService(store, tick, fromLiveMessage = true)
                if (cue != null) WatchHapticsController(context).play(cue, tick.maneuverType)
                syncWatchServiceLifecycle(context, shouldRun)
            }.onFailure { Log.w(TAG, "Invalid nav tick", it) }

            SidecarPaths.SYNC -> runCatching {
                val snapshot = SidecarJson.decodeFromBytes<SyncSnapshotPayload>(data)
                val (cue, shouldRun) = applySyncSnapshotAndShouldRunService(store, snapshot)
                val maneuverType = snapshot.nav?.maneuverType ?: ManeuverType.UNKNOWN
                if (cue != null) WatchHapticsController(context).play(cue, maneuverType)
                val appContext = context.applicationContext
                runtimeScope.launch {
                    val prefs = WatchPreferencesRepository(appContext)
                    snapshot.settings?.let { runCatching { prefs.save(it) } }
                    snapshot.themeTokens?.let { runCatching { prefs.saveThemeTokens(it) } }
                }
                syncWatchServiceLifecycle(context, shouldRun)
            }.onFailure { Log.w(TAG, "Invalid sync snapshot", it) }
        }
    }

    fun onPhoneCapabilityUpdated(isReachable: Boolean) {
        store.onPhoneReachabilityChanged(isReachable)
    }

    suspend fun sendThemeCommand(context: Context, tokens: ThemeTokens) {
        store.selectThemeLocally(tokens)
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

    suspend fun setKeepScreenOn(context: Context, enabled: Boolean) {
        store.setKeepScreenOn(enabled)
        runCatching { WatchPreferencesRepository(context.applicationContext).saveKeepScreenOn(enabled) }
            .onFailure { Log.w(TAG, "Failed to persist keepScreenOn", it) }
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

    suspend fun sendRequestSync(context: Context) {
        val current = store.uiState.value
        sendCommand(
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

    private suspend fun sendCommand(context: Context, command: WatchCommandPayload) {
        val nodeId = resolvePreferredPhoneNodeId(context) ?: return
        val bytes = SidecarJson.encodeToBytes(command)
        runCatching {
            Wearable.getMessageClient(context).sendMessage(nodeId, SidecarPaths.CMD, bytes).await()
        }.onFailure { Log.w(TAG, "Failed to send command ${command.type}", it) }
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
            WatchNavigationService.stop(context)
        }
    }

    private const val TAG = "WatchSidecar"
}
