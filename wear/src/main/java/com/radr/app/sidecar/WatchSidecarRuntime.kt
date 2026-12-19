package com.radr.app.sidecar

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.radr.core.protocol.CommandType
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RouteMetadataPayload
import com.radr.core.protocol.SessionStatePayload
import com.radr.core.protocol.SettingsPayload
import com.radr.core.protocol.SidecarCapabilities
import com.radr.core.protocol.SidecarJson
import com.radr.core.protocol.SidecarPaths
import com.radr.core.protocol.SyncSnapshotPayload
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.WatchCommandPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.UUID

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
                .onSuccess { store.onSettings(it) }
        }
    }

    fun handleDataPayload(context: Context, path: String, jsonPayload: String) {
        when (path) {
            SidecarPaths.SESSION -> runCatching {
                val payload = SidecarJson.decodeFromString<SessionStatePayload>(jsonPayload)
                store.onSessionState(payload)
                syncWatchServiceLifecycle(context, payload.state.isActiveSession())
            }.onFailure { Log.w(TAG, "Invalid session payload", it) }

            SidecarPaths.ROUTE -> runCatching {
                store.onRouteMetadata(SidecarJson.decodeFromString<RouteMetadataPayload>(jsonPayload))
            }.onFailure { Log.w(TAG, "Invalid route payload", it) }

            SidecarPaths.NAV_SNAPSHOT -> runCatching {
                val tick = SidecarJson.decodeFromString<NavTickPayload>(jsonPayload)
                val cue = store.onNavTick(tick)
                if (cue != null) WatchHapticsController(context).play(cue, tick.maneuverType)
                syncWatchServiceLifecycle(context, tick.state.isActiveSession())
            }.onFailure { Log.w(TAG, "Invalid nav_snapshot payload", it) }

            SidecarPaths.SETTINGS -> runCatching {
                val settings = SidecarJson.decodeFromString<SettingsPayload>(jsonPayload)
                store.onSettings(settings)
                val appContext = context.applicationContext
                runtimeScope.launch {
                    runCatching { WatchPreferencesRepository(appContext).save(settings) }
                }
            }.onFailure { Log.w(TAG, "Invalid settings payload", it) }
        }
    }

    fun handleMessage(context: Context, path: String, data: ByteArray) {
        when (path) {
            SidecarPaths.NAV -> runCatching {
                val tick = SidecarJson.decodeFromBytes<NavTickPayload>(data)
                val cue = store.onNavTick(tick, fromLiveMessage = true)
                if (cue != null) WatchHapticsController(context).play(cue, tick.maneuverType)
                syncWatchServiceLifecycle(context, tick.state.isActiveSession())
            }.onFailure { Log.w(TAG, "Invalid nav tick", it) }

            SidecarPaths.SYNC -> runCatching {
                val snapshot = SidecarJson.decodeFromBytes<SyncSnapshotPayload>(data)
                val cue = store.onSyncSnapshot(snapshot)
                val maneuverType = snapshot.nav?.maneuverType ?: com.radr.core.protocol.ManeuverType.UNKNOWN
                if (cue != null) WatchHapticsController(context).play(cue, maneuverType)
                snapshot.settings?.let { settings ->
                    val appContext = context.applicationContext
                    runtimeScope.launch {
                        runCatching { WatchPreferencesRepository(appContext).save(settings) }
                    }
                }
                syncWatchServiceLifecycle(context, snapshot.session.state.isActiveSession())
            }.onFailure { Log.w(TAG, "Invalid sync snapshot", it) }
        }
    }

    fun onPhoneCapabilityUpdated(isReachable: Boolean) {
        store.onPhoneReachabilityChanged(isReachable)
    }

    suspend fun sendThemeCommand(context: Context, themeId: ThemeId) {
        sendCommand(
            context = context,
            command = WatchCommandPayload(
                commandId = UUID.randomUUID().toString(),
                type = CommandType.SET_THEME,
                themeId = themeId,
                timestampMs = System.currentTimeMillis(),
            ),
        )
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
            WatchNavigationService.start(context)
        } else {
            WatchNavigationService.stop(context)
        }
    }

    private const val TAG = "WatchSidecar"
}
