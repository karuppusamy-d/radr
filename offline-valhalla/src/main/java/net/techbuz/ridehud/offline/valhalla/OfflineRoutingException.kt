package net.techbuz.ridehud.offline.valhalla

/** Why an offline route could not be computed, grouped by what the caller can do about it. */
sealed class OfflineRoutingException(message: String, cause: Throwable? = null) : Exception(message, cause) {

    /** Valhalla's error code when the failure came from the engine, otherwise null. */
    open val valhallaCode: Int? get() = null

    /** libridehud_valhalla.so is not packaged for this build or ABI; fall back to another router. */
    class EngineUnavailable(cause: Throwable?) :
        OfflineRoutingException("Offline Valhalla routing is not available on this device", cause)

    /** No routing tiles are installed for the active region. */
    class TilesNotInstalled(val path: String?) :
        OfflineRoutingException(if (path == null) "No offline routing tiles installed" else "Offline routing tiles not found at $path")

    /** The tile extract exists but Valhalla could not load it (truncated download, wrong format). */
    class TilesUnreadable(val path: String, cause: Throwable) :
        OfflineRoutingException("Offline routing tiles at $path could not be loaded: ${cause.message}", cause)

    /** Valhalla 171: the origin or destination is too far from any road usable by the profile. */
    class NoRoadNearLocation(override val valhallaCode: Int, message: String) : OfflineRoutingException(message)

    /** Valhalla 170, 441 and 442: both points are on roads but nothing connects them for this profile. */
    class NoRoute(override val valhallaCode: Int, message: String) : OfflineRoutingException(message)

    /** Valhalla 154 and 166: the trip is longer than the service limit for the costing. */
    class TooFar(override val valhallaCode: Int, message: String) : OfflineRoutingException(message)

    /** Valhalla 100 to 169: the request itself is malformed; a bug in the caller, not the rider's input. */
    class InvalidRequest(override val valhallaCode: Int, message: String) : OfflineRoutingException(message)

    /** Anything else, including native crashes caught at the JNI boundary. */
    class EngineFailure(override val valhallaCode: Int?, message: String, cause: Throwable? = null) :
        OfflineRoutingException(message, cause)

    companion object {
        fun from(error: ValhallaNativeException): OfflineRoutingException {
            val message = error.message ?: "Valhalla error ${error.code}"
            return when (error.code) {
                171 -> NoRoadNearLocation(error.code, message)
                170, 441, 442 -> NoRoute(error.code, message)
                154, 166 -> TooFar(error.code, message)
                in 100..169 -> InvalidRequest(error.code, message)
                else -> EngineFailure(error.code, message, error)
            }
        }
    }
}
