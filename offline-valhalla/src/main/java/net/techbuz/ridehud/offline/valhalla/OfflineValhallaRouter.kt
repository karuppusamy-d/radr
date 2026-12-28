package net.techbuz.ridehud.offline.valhalla

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable

/**
 * Routes on the installed Valhalla tiles. Keeps one engine open per tile set, reloads it when [tileSource] changes, serialises calls, and turns engine errors into [OfflineRoutingException]s.
 */
class OfflineValhallaRouter(
    private val tileSource: () -> ValhallaTileSource?,
    private val configFactory: (ValhallaTileSource) -> ValhallaConfig = { ValhallaConfig(it) },
    private val engineFactory: (ValhallaConfig) -> ValhallaEngine = { ValhallaNativeEngine.open(it.toJson()) },
    private val engineAvailable: () -> Boolean = { ValhallaNativeEngine.isAvailable },
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Closeable {

    private class Loaded(val fingerprint: String, val engine: ValhallaEngine)

    private val mutex = Mutex()
    private val stateLock = Any()
    private var stateEpoch: Long = 0L
    private var loaded: Loaded? = null

    /** Raw Valhalla `/route` JSON, the same document the hosted service returns. [source] routes on that tile set instead of the default one. */
    suspend fun route(request: ValhallaRouteRequest, source: ValhallaTileSource? = null): Result<String> = routeJson(request.toJson(), source)

    suspend fun routeJson(requestJson: String, source: ValhallaTileSource? = null): Result<String> = call(source) { it.route(requestJson) }

    /** Valhalla `/status`; `has_tiles` and `bbox` require `service_limits.status.allow_verbose = true`, left off by default because Valhalla caches the first verbose tile scan statically. */
    suspend fun status(requestJson: String = "{}"): Result<String> = call { it.status(requestJson) }

    /** False when the native library is missing or no tiles are installed, without loading anything. */
    fun isReady(): Boolean = engineAvailable() && tileSource()?.isInstalled() == true

    override fun close() {
        val closing = synchronized(stateLock) {
            stateEpoch++
            loaded.also { loaded = null }
        }
        closing?.engine?.close()
    }

    private suspend fun call(source: ValhallaTileSource? = null, block: (ValhallaEngine) -> String): Result<String> = withContext(dispatcher) {
        try {
            val json = mutex.withLock {
                val engine = engine(source ?: tileSource())
                interruptible(engine) { block(engine) }
            }
            Result.success(json)
        } catch (e: CancellationException) {
            throw e
        } catch (e: OfflineRoutingException) {
            Result.failure(e)
        } catch (e: ValhallaNativeException) {
            // Only interruptible() interrupts, and only for a cancelled caller.
            if (e.code == ValhallaNativeException.CODE_INTERRUPTED) throw CancellationException(e.message)
            Result.failure(OfflineRoutingException.from(e))
        } catch (e: LinkageError) {
            Result.failure(OfflineRoutingException.EngineUnavailable(e))
        } catch (e: RuntimeException) {
            Result.failure(OfflineRoutingException.EngineFailure(null, e.message ?: e.toString(), e))
        }
    }

    // Register the interrupt with onCancelling = true so Job.cancel() stops Valhalla immediately, before the blocked thread completes.
    @OptIn(InternalCoroutinesApi::class)
    private suspend fun <T> interruptible(engine: ValhallaEngine, block: () -> T): T {
        val job = currentCoroutineContext().job
        // dispose() does not wait for a hook that is already running, and a late interrupt would stop the next call.
        val hookLock = Any()
        var active = true
        val hook = job.invokeOnCompletion(onCancelling = true) { cause ->
            synchronized(hookLock) {
                if (active && cause is CancellationException) engine.interrupt()
            }
        }
        return try {
            currentCoroutineContext().ensureActive()
            block()
        } finally {
            synchronized(hookLock) { active = false }
            hook.dispose()
        }
    }

    private fun engine(requested: ValhallaTileSource?): ValhallaEngine {
        if (!engineAvailable()) throw OfflineRoutingException.EngineUnavailable(ValhallaNativeEngine.unavailableReason)
        val source = requested ?: throw OfflineRoutingException.TilesNotInstalled(null)
        if (!source.isInstalled()) throw OfflineRoutingException.TilesNotInstalled(source.path)
        val fingerprint = source.fingerprint()
        val epoch = synchronized(stateLock) {
            loaded?.let { current ->
                if (current.fingerprint == fingerprint) return current.engine
                current.engine.close()
                loaded = null
            }
            stateEpoch
        }
        val engine = try {
            engineFactory(configFactory(source))
        } catch (e: OfflineRoutingException) {
            throw e
        } catch (e: RuntimeException) {
            throw OfflineRoutingException.TilesUnreadable(source.path, e)
        }
        val published = synchronized(stateLock) {
            if (stateEpoch != epoch) {
                false
            } else {
                loaded = Loaded(fingerprint, engine)
                true
            }
        }
        if (!published) {
            engine.close()
            throw CancellationException("Valhalla router was closed while opening")
        }
        return engine
    }
}
