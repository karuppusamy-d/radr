package net.techbuz.ridehud.offline.valhalla

/**
 * A failure inside libridehud_valhalla.so. [code] is Valhalla's own error code (for example 171 "No suitable edges near location" or 442 "No path could be found for input") or one of the negative `CODE_*` values below.
 */
class ValhallaNativeException(
    val code: Int,
    val httpStatus: Int,
    message: String,
) : RuntimeException(message) {

    // Called from JNI with the message as UTF-8, see throw_engine_error in ridehud_valhalla_jni.cpp.
    internal constructor(code: Int, httpStatus: Int, utf8Message: ByteArray) :
        this(code, httpStatus, utf8Message.decodeToString())

    companion object {
        const val CODE_NATIVE_FAILURE = -1
        const val CODE_INTERRUPTED = -2
        const val CODE_CLOSED = -3
    }
}
