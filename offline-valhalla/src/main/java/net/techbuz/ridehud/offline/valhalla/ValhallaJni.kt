package net.techbuz.ridehud.offline.valhalla

// Members stay public: Kotlin mangles internal member names, and JNI binds these by name.
internal object ValhallaJni {
    const val LIBRARY = "ridehud_valhalla"

    @JvmStatic
    external fun nativeCreate(configJson: ByteArray): Long

    @JvmStatic
    external fun nativeRoute(handle: Long, request: ByteArray): ByteArray

    @JvmStatic
    external fun nativeStatus(handle: Long, request: ByteArray): ByteArray

    @JvmStatic
    external fun nativeInterrupt(handle: Long)

    @JvmStatic
    external fun nativeDestroy(handle: Long)

    @JvmStatic
    external fun nativeVersion(): String
}
