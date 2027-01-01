package net.techbuz.ridehud.offline.valhalla

import java.io.Closeable

/** Valhalla's JSON API on top of a loaded tile set. Implementations are not reentrant: calls are serialised. */
interface ValhallaEngine : Closeable {
    fun route(requestJson: String): String

    fun status(requestJson: String = "{}"): String

    // Safe from any thread; makes the running call fail with ValhallaNativeException.CODE_INTERRUPTED.
    fun interrupt()
}

class ValhallaNativeEngine private constructor(handle: Long) : ValhallaEngine {

    private val callLock = Any()

    // Separate from callLock so interrupt() is not stuck behind the call it is meant to stop, yet never races close().
    private val handleLock = Any()

    @Volatile
    private var handle: Long = handle

    override fun route(requestJson: String): String = call { ValhallaJni.nativeRoute(it, requestJson.encodeToByteArray()) }

    override fun status(requestJson: String): String = call { ValhallaJni.nativeStatus(it, requestJson.encodeToByteArray()) }

    override fun interrupt() {
        synchronized(handleLock) {
            if (handle != 0L) ValhallaJni.nativeInterrupt(handle)
        }
    }

    override fun close() {
        synchronized(callLock) {
            synchronized(handleLock) {
                val closing = handle
                handle = 0L
                if (closing != 0L) ValhallaJni.nativeDestroy(closing)
            }
        }
    }

    private inline fun call(block: (Long) -> ByteArray): String = synchronized(callLock) {
        val current = handle
        if (current == 0L) {
            throw ValhallaNativeException(ValhallaNativeException.CODE_CLOSED, 500, "Valhalla engine is closed")
        }
        block(current).decodeToString()
    }

    companion object {
        private val loadFailure: Throwable? by lazy {
            try {
                System.loadLibrary(ValhallaJni.LIBRARY)
                null
            } catch (e: UnsatisfiedLinkError) {
                e
            } catch (e: SecurityException) {
                e
            }
        }

        /** False on builds without the native prebuilts, and on ABIs they do not cover (such as 32-bit x86). */
        val isAvailable: Boolean
            get() = loadFailure == null

        val unavailableReason: Throwable?
            get() = loadFailure

        /** The Valhalla release compiled into libridehud_valhalla.so, or null when it is not available. */
        fun valhallaVersion(): String? = if (isAvailable) ValhallaJni.nativeVersion() else null

        /** Loads the tiles named in [configJson] (see [ValhallaConfig]). Throws [ValhallaNativeException] for a bad config or unreadable tiles. */
        fun open(configJson: String): ValhallaNativeEngine {
            loadFailure?.let { throw OfflineRoutingException.EngineUnavailable(it) }
            return ValhallaNativeEngine(ValhallaJni.nativeCreate(configJson.encodeToByteArray()))
        }
    }
}
