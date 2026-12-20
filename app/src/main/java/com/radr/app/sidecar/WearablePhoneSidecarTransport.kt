package com.radr.app.sidecar

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.radr.core.protocol.CommandAckPayload
import com.radr.core.protocol.CorridorPayload
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RouteMetadataPayload
import com.radr.core.protocol.SessionStatePayload
import com.radr.core.protocol.SettingsPayload
import com.radr.core.protocol.SidecarCapabilities
import com.radr.core.protocol.SidecarConstants
import com.radr.core.protocol.SidecarJson
import com.radr.core.protocol.SidecarPaths
import com.radr.core.protocol.SyncSnapshotPayload
import com.radr.core.protocol.ThemeTokensPayload
import com.radr.core.protocol.WatchCommandPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeoutException

internal class WatchNodeCache(
    private val ttlMs: Long = NODE_CACHE_TTL_MS,
    private val monotonicClockMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private var cachedNodeId: String? = null
    private var cachedAtMs: Long = Long.MIN_VALUE

    @Synchronized
    fun getIfFresh(): String? {
        val nodeId = cachedNodeId ?: return null
        if (cachedAtMs == Long.MIN_VALUE || monotonicClockMs() - cachedAtMs >= ttlMs) {
            cachedNodeId = null
            cachedAtMs = Long.MIN_VALUE
            return null
        }
        return nodeId
    }

    @Synchronized
    fun put(nodeId: String) {
        cachedNodeId = nodeId
        cachedAtMs = monotonicClockMs()
    }

    @Synchronized
    fun invalidate(nodeId: String? = null) {
        if (nodeId == null || cachedNodeId == nodeId) {
            cachedNodeId = null
            cachedAtMs = Long.MIN_VALUE
        }
    }

    companion object {
        const val NODE_CACHE_TTL_MS = 30_000L
    }
}

// Converts only the helper's own timeout to failure so enclosing coroutine timeouts and cancellation propagate.
internal suspend inline fun <T> runWithIpcTimeout(
    timeoutMs: Long = WearablePhoneSidecarTransport.IPC_TIMEOUT_MS,
    crossinline block: suspend () -> T,
): Result<T> = try {
    withTimeoutOrNull(timeoutMs) {
        Result.success(block())
    } ?: Result.failure(TimeoutException("IPC timed out after ${timeoutMs}ms"))
} catch (e: CancellationException) {
    throw e
} catch (t: Throwable) {
    Result.failure(t)
}

internal suspend fun sendWithSingleRetry(
    cache: WatchNodeCache,
    resolveNode: suspend () -> String?,
    send: suspend (String) -> Result<Unit>,
): Result<Unit> {
    val nodeId = cache.getIfFresh() ?: resolveNode() ?: return Result.failure(IllegalStateException("No watch node available"))
    val firstResult = send(nodeId)
    if (firstResult.isSuccess) return firstResult

    // Invalidate even a freshly resolved node so the single retry can re-query or recover from a transient drop.
    cache.invalidate(nodeId)
    val refreshedNodeId = resolveNode() ?: return firstResult
    val retryResult = send(refreshedNodeId)
    if (retryResult.isFailure) {
        cache.invalidate(refreshedNodeId)
    }
    return retryResult
}

// Bridges phone navigation state to the watch over Wearable Data Layer using the v1 DataClient/MessageClient split.
class WearablePhoneSidecarTransport(
    context: Context,
) : PhoneSidecarTransport {

    private val dataClient = Wearable.getDataClient(context)
    private val messageClient = Wearable.getMessageClient(context)
    private val capabilityClient = Wearable.getCapabilityClient(context)
    private val nodeClient = Wearable.getNodeClient(context)
    private val nodeCache = WatchNodeCache()

    init {
        capabilityClient.addLocalCapability(SidecarCapabilities.PHONE)
    }

    override val incomingCommands: Flow<WatchCommandPayload> = callbackFlow {
        val listener = MessageClient.OnMessageReceivedListener { event ->
            if (event.path != SidecarPaths.CMD) return@OnMessageReceivedListener
            runCatching { SidecarJson.decodeFromBytes<WatchCommandPayload>(event.data) }
                .onSuccess { trySend(it) }
                .onFailure { Log.w(TAG, "Failed to decode watch command", it) }
        }
        messageClient.addListener(listener)
        awaitClose { messageClient.removeListener(listener) }
    }

    override suspend fun putRoute(payload: RouteMetadataPayload) {
        putUrgentDataItem(SidecarPaths.ROUTE, SidecarJson.encodeToString(payload))
    }

    override suspend fun putSession(payload: SessionStatePayload) {
        putUrgentDataItem(SidecarPaths.SESSION, SidecarJson.encodeToString(payload))
    }

    override suspend fun putNavSnapshot(payload: NavTickPayload) {
        putUrgentDataItem(SidecarPaths.NAV_SNAPSHOT, SidecarJson.encodeToString(payload))
    }

    override suspend fun putThemeTokens(payload: ThemeTokensPayload) {
        putUrgentDataItem(SidecarPaths.THEME_TOKENS, SidecarJson.encodeToString(payload))
    }

    override suspend fun putCorridor(payload: CorridorPayload) {
        putUrgentDataItem(SidecarPaths.CORRIDOR, SidecarJson.encodeToString(payload))
    }

    override suspend fun putSettings(payload: SettingsPayload) {
        val request = PutDataMapRequest.create(SidecarPaths.SETTINGS).apply {
            dataMap.putString(SidecarConstants.DATA_KEY_PAYLOAD, SidecarJson.encodeToString(payload))
        }.asPutDataRequest()
        runWithIpcTimeout { dataClient.putDataItem(request).await() }
            .onFailure { Log.w(TAG, "Failed to sync settings DataItem", it) }
    }

    override suspend fun sendNavTick(payload: NavTickPayload) {
        sendToPreferredWatchNode(SidecarPaths.NAV, SidecarJson.encodeToBytes(payload))
    }

    override suspend fun sendCommandAck(payload: CommandAckPayload) {
        sendToPreferredWatchNode(SidecarPaths.ACK, SidecarJson.encodeToBytes(payload))
    }

    override suspend fun sendSyncSnapshot(payload: SyncSnapshotPayload) {
        sendToPreferredWatchNode(SidecarPaths.SYNC, SidecarJson.encodeToBytes(payload))
    }

    private suspend fun putUrgentDataItem(path: String, json: String) {
        val request = PutDataMapRequest.create(path).apply {
            dataMap.putString(SidecarConstants.DATA_KEY_PAYLOAD, json)
        }.asPutDataRequest().setUrgent()
        runWithIpcTimeout { dataClient.putDataItem(request).await() }
            .onFailure { Log.w(TAG, "Failed to put DataItem at $path", it) }
    }

    private suspend fun sendToPreferredWatchNode(path: String, bytes: ByteArray) {
        val result = sendWithSingleRetry(
            cache = nodeCache,
            resolveNode = ::resolvePreferredWatchNodeId,
            send = { nodeId ->
                runWithIpcTimeout {
                    messageClient.sendMessage(nodeId, path, bytes).await()
                    Unit
                }
            },
        )
        result.onFailure { Log.w(TAG, "Failed to send message $path", it) }
    }

    private suspend fun resolvePreferredWatchNodeId(): String? {
        val capabilityNodes = runWithIpcTimeout {
            capabilityClient.getCapability(
                SidecarCapabilities.WATCH,
                CapabilityClient.FILTER_REACHABLE,
            ).await().nodes
        }.getOrDefault(emptySet())
        pickPreferredNode(capabilityNodes)?.let {
            nodeCache.put(it.id)
            return it.id
        }

        // Fall back to connectedNodes when GMS static capability replication lags on fresh installs or emulators.
        val connected = runWithIpcTimeout { nodeClient.connectedNodes.await() }.getOrDefault(emptyList())
        return pickPreferredNode(connected)?.id?.also(nodeCache::put)
    }

    private fun pickPreferredNode(nodes: Collection<Node>): Node? {
        if (nodes.isEmpty()) return null
        return nodes.firstOrNull { it.isNearby } ?: nodes.first()
    }

    internal companion object {
        const val TAG = "PhoneSidecar"
        const val IPC_TIMEOUT_MS = 2_500L
    }
}
