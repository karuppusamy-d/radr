package net.techbuz.ridehud.sidecar

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import net.techbuz.ridehud.core.protocol.CommandAckPayload
import net.techbuz.ridehud.core.protocol.CorridorPayload
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RidersPayload
import net.techbuz.ridehud.core.protocol.RouteMetadataPayload
import net.techbuz.ridehud.core.protocol.SessionStatePayload
import net.techbuz.ridehud.core.protocol.SettingsPayload
import net.techbuz.ridehud.core.protocol.SidecarCapabilities
import net.techbuz.ridehud.core.protocol.SidecarConstants
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.core.protocol.SidecarPaths
import net.techbuz.ridehud.core.protocol.SyncSnapshotPayload
import net.techbuz.ridehud.core.protocol.ThemeTokensPayload
import net.techbuz.ridehud.core.protocol.WatchCommandPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeoutException

internal class WatchNodeCache(
    private val ttlMs: Long = NODE_CACHE_TTL_MS,
    private val monotonicClockMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private var cachedNodeId: String? = null
    private val lastNodeId = MutableStateFlow<String?>(null)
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

    // Also an entry that is due to be looked up again, for a message that is worth trying. Without one it waits for the lookup of somebody else.
    suspend fun lastKnown(waitMs: Long): String? = lastNodeId.value ?: withTimeoutOrNull(waitMs) { lastNodeId.filterNotNull().first() }

    @Synchronized
    fun put(nodeId: String) {
        cachedNodeId = nodeId
        lastNodeId.value = nodeId
        cachedAtMs = monotonicClockMs()
    }

    @Synchronized
    fun invalidate(nodeId: String? = null) {
        if (nodeId == null || lastNodeId.value == nodeId) lastNodeId.value = null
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

// Handle for an underlying async send (such as a GMS Task) that can outlive a coroutine timeout.
internal interface InFlightSend {
    suspend fun awaitCompletion(): Result<Unit>
}

// Single-flight latest-only dispatcher that resolves the watch node before consuming the newest pose and waits for underlying task settlement.
internal class LatestNavTickDispatcher<T>(
    private val scope: CoroutineScope,
    private val resolveNode: suspend () -> String?,
    private val invalidateNode: (String) -> Unit,
    private val submitSend: (String, T) -> InFlightSend,
    private val ipcTimeoutMs: Long = WearablePhoneSidecarTransport.NAV_TICK_IPC_TIMEOUT_MS,
    private val abandonTimeoutMs: Long = WearablePhoneSidecarTransport.NAV_TASK_ABANDON_TIMEOUT_MS,
    private val onError: (Throwable) -> Unit = {},
) {
    private val lock = Any()
    private var latestPending: T? = null
    private var pendingGeneration: Long = 0L
    private var activeToken: Long = 0L
    private var nextToken: Long = 0L

    fun enqueue(item: T) {
        val launchToken = synchronized(lock) {
            latestPending = item
            pendingGeneration += 1
            if (activeToken != 0L) {
                0L
            } else {
                nextToken += 1
                activeToken = nextToken
                activeToken
            }
        }
        if (launchToken != 0L) {
            try {
                scope.launch { drainLoop(launchToken) }
            } catch (t: Throwable) {
                synchronized(lock) {
                    if (activeToken == launchToken) activeToken = 0L
                }
                throw t
            }
        }
    }

    private suspend fun drainLoop(token: Long) {
        try {
            while (true) {
                val peekedGeneration = synchronized(lock) {
                    if (latestPending == null) {
                        if (activeToken == token) activeToken = 0L
                        return
                    }
                    pendingGeneration
                }
                val nodeId = try {
                    resolveNode()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    onError(t)
                    null
                }
                if (nodeId == null) {
                    synchronized(lock) {
                        if (pendingGeneration == peekedGeneration) {
                            latestPending = null
                        }
                    }
                    continue
                }
                val next = synchronized(lock) {
                    val item = latestPending
                    if (item == null) {
                        if (activeToken == token) activeToken = 0L
                        return
                    }
                    latestPending = null
                    item
                }
                val inFlight = try {
                    submitSend(nodeId, next)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    invalidateNode(nodeId)
                    onError(t)
                    continue
                }
                val timedResult = try {
                    withTimeoutOrNull(ipcTimeoutMs) { inFlight.awaitCompletion() }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Result.failure(t)
                }
                if (timedResult == null) {
                    // Invalidate cache at ipcTimeoutMs, then hold single-flight until the underlying GMS Task settles or hits the orphan cap.
                    invalidateNode(nodeId)
                    onError(TimeoutException("NAV IPC timed out after ${ipcTimeoutMs}ms"))
                    val remainingWaitMs = (abandonTimeoutMs - ipcTimeoutMs).coerceAtLeast(0L)
                    if (remainingWaitMs > 0L) {
                        val settled = try {
                            withTimeoutOrNull(remainingWaitMs) { inFlight.awaitCompletion() }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            Result.failure(t)
                        }
                        if (settled == null) {
                            onError(TimeoutException("Abandoned orphaned NAV task after ${abandonTimeoutMs}ms"))
                        }
                    }
                } else if (timedResult.isFailure) {
                    invalidateNode(nodeId)
                    timedResult.exceptionOrNull()?.let(onError)
                }
            }
        } finally {
            synchronized(lock) {
                if (activeToken == token) activeToken = 0L
            }
        }
    }
}

// The ticks look for the watch and this never does. It takes the last known one, or the riders would be lost each time a lookup is due or a message failed.
internal fun ridersDispatcher(scope: CoroutineScope, nodeCache: WatchNodeCache, submitSend: (String, RidersPayload) -> InFlightSend, onError: (Throwable) -> Unit) =
    LatestNavTickDispatcher<RidersPayload>(
        scope = scope,
        resolveNode = { nodeCache.lastKnown(2 * WearablePhoneSidecarTransport.NAV_DISCOVERY_TIMEOUT_MS) },
        invalidateNode = { nodeCache.invalidate(it) },
        submitSend = submitSend,
        onError = onError,
    )

// Bridges phone navigation state to the watch over Wearable Data Layer using the v1 DataClient/MessageClient split.
class WearablePhoneSidecarTransport(
    context: Context,
) : PhoneSidecarTransport {

    private val dataClient = Wearable.getDataClient(context)
    private val messageClient = Wearable.getMessageClient(context)
    private val capabilityClient = Wearable.getCapabilityClient(context)
    private val nodeClient = Wearable.getNodeClient(context)
    private val nodeCache = WatchNodeCache()
    private val transportScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
            Log.w(TAG, "Unhandled transport scope error", t)
        },
    )
    private val navTickDispatcher = LatestNavTickDispatcher<NavTickPayload>(
        scope = transportScope,
        resolveNode = { nodeCache.getIfFresh() ?: resolvePreferredWatchNodeId(NAV_DISCOVERY_TIMEOUT_MS) },
        invalidateNode = { nodeCache.invalidate(it) },
        submitSend = { nodeId, tick -> submitMessage(nodeId, SidecarPaths.NAV, SidecarJson.encodeToBytes(tick)) },
        onError = { Log.w(TAG, "Failed to send message ${SidecarPaths.NAV}", it) },
    )
    private val ridersDispatcher = ridersDispatcher(
        scope = transportScope,
        nodeCache = nodeCache,
        submitSend = { nodeId, riders -> submitMessage(nodeId, SidecarPaths.RIDERS, SidecarJson.encodeToBytes(riders)) },
        onError = { Log.w(TAG, "Failed to send message ${SidecarPaths.RIDERS}", it) },
    )
    private val watchCapabilityListener = CapabilityClient.OnCapabilityChangedListener { info ->
        if (info.name != SidecarCapabilities.WATCH) return@OnCapabilityChangedListener
        pickPreferredNode(info.nodes)?.let { nodeCache.put(it.id) } ?: nodeCache.invalidate()
    }

    init {
        capabilityClient.addLocalCapability(SidecarCapabilities.PHONE)
        runCatching { capabilityClient.addListener(watchCapabilityListener, SidecarCapabilities.WATCH) }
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
        navTickDispatcher.enqueue(payload)
    }

    override fun sendRiders(payload: RidersPayload) = ridersDispatcher.enqueue(payload)

    private fun submitMessage(nodeId: String, path: String, bytes: ByteArray): InFlightSend {
        val completion = CompletableDeferred<Result<Unit>>()
        messageClient.sendMessage(nodeId, path, bytes).addOnCompleteListener { task ->
            completion.complete(
                if (task.isSuccessful) {
                    Result.success(Unit)
                } else {
                    Result.failure(task.exception ?: IllegalStateException("Wearable sendMessage failed"))
                },
            )
        }
        return object : InFlightSend {
            override suspend fun awaitCompletion(): Result<Unit> = completion.await()
        }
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
            resolveNode = { resolvePreferredWatchNodeId() },
            send = { nodeId ->
                runWithIpcTimeout {
                    messageClient.sendMessage(nodeId, path, bytes).await()
                    Unit
                }
            },
        )
        result.onFailure { Log.w(TAG, "Failed to send message $path", it) }
    }

    private suspend fun resolvePreferredWatchNodeId(timeoutMs: Long = IPC_TIMEOUT_MS): String? {
        val capabilityNodes = runWithIpcTimeout(timeoutMs) {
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
        val connected = runWithIpcTimeout(timeoutMs) { nodeClient.connectedNodes.await() }.getOrDefault(emptyList())
        return pickPreferredNode(connected)?.id?.also(nodeCache::put)
    }

    private fun pickPreferredNode(nodes: Collection<Node>): Node? {
        if (nodes.isEmpty()) return null
        return nodes.firstOrNull { it.isNearby } ?: nodes.first()
    }

    internal companion object {
        const val TAG = "PhoneSidecar"
        const val IPC_TIMEOUT_MS = 2_500L
        const val NAV_TICK_IPC_TIMEOUT_MS = 1_500L
        const val NAV_DISCOVERY_TIMEOUT_MS = 1_000L
        const val NAV_TASK_ABANDON_TIMEOUT_MS = 15_000L
    }
}
