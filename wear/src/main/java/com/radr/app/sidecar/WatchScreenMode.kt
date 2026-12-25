package com.radr.app.sidecar

// What the watch screen does during a ride.
enum class WatchScreenMode(val label: String) {
    ALWAYS_ON("Always on"),
    WAKE_FOR_TURNS("Wake for turns"),
    WATCH_DECIDES("Watch decides");

    fun next(): WatchScreenMode = entries[(ordinal + 1) % entries.size]

    companion object {
        // Riders who had "Keep screen on" switched off keep that behaviour.
        fun fromStored(name: String?, legacyKeepScreenOn: Boolean?): WatchScreenMode =
            entries.firstOrNull { it.name == name } ?: if (legacyKeepScreenOn == false) WATCH_DECIDES else ALWAYS_ON
    }
}
