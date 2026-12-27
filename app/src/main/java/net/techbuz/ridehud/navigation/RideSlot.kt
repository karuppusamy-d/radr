package net.techbuz.ridehud.navigation

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// Holds the ride being ridden. A delayed stop names the ride it belongs to, so it cannot end the one that replaced it.
class RideSlot<T : Any>(private val scope: CoroutineScope) {
    @Volatile var current: T? = null

    fun whileCurrent(ride: T?, block: () -> Unit) = whileCurrent(ride, load = {}, block = { block() })

    // A new ride can start while [load] waits.
    fun <R> whileCurrent(ride: T?, load: suspend () -> R, block: (R) -> Unit) {
        scope.launch {
            if (current !== ride) return@launch
            val loaded = load()
            if (current === ride) block(loaded)
        }
    }
}

internal enum class WatchMapStop { STOP_MAP, KEEP_RIDE, CLOSE_SERVICE }

// A tap on the watch map's Stop can arrive after a ride has replaced the map, and must not end that ride.
internal fun watchMapStop(running: Boolean, freeRoam: Boolean): WatchMapStop = when {
    !running -> WatchMapStop.CLOSE_SERVICE
    freeRoam -> WatchMapStop.STOP_MAP
    else -> WatchMapStop.KEEP_RIDE
}
