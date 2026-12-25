package com.radr.app.navigation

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
