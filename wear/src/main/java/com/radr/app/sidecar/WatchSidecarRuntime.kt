package com.radr.app.sidecar

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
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
import kotlinx.coroutines.tasks.await
import java.util.UUID

// Process-wide Sidecar state hub shared between DataLayerListenerService, WatchNavigationService, and MainActivity.
object WatchSidecarRuntime {

    val store: WatchSidecarStore = WatchSidecarStore(monotonicClockMs = { SystemClock.elapsedRealtime() })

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
                if (cue != null) WatchHapticsController(context).play(cue)
                syncWatchServiceLifecycle(context, tick.state.isActiveSession())
            }.onFailure { Log.w(TAG, "Invalid nav_snapshot payload", it) }

            SidecarPaths.SETTINGS -> runCatching {
                store.onSettings(SidecarJson.decodeFromString<SettingsPayload>(jsonPayload))
            }.onFailure { Log.w(TAG, "Invalid settings payload", it) }
        }
    }

    fun handleMessage(context: Context, path: String, data: ByteArray) {
        when (path) {
            SidecarPaths.NAV -> runCatching {
                val tick = SidecarJson.decodeFromBytes<NavTickPayload>(data)
                val cue = store.onNavTick(tick)
                if (cue != null) WatchHapticsController(context).play(cue)
                syncWatchServiceLifecycle(context, tick.state.isActiveSession())
            }.onFailure { Log.w(TAG, "Invalid nav tick", it) }

            SidecarPaths.SYNC -> runCatching {
                val snapshot = SidecarJson.decodeFromBytes<SyncSnapshotPayload>(data)
                val cue = store.onSyncSnapshot(snapshot)
                if (cue != null) WatchHapticsController(context).play(cue)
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

    suspend fun resolvePreferredPhoneNodeId(context: Context): String? {
        val info = runCatching {
            Wearable.getCapabilityClient(context)
                .getCapability(SidecarCapabilities.PHONE, CapabilityClient.FILTER_REACHABLE)
                .await()
        }.getOrNull() ?: return null
        val nodes = info.nodes
        if (nodes.isEmpty()) return null
        return nodes.firstOrNull { it.isNearby }?.id ?: nodes.first().id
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
