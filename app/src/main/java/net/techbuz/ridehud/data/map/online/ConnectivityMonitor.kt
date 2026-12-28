package net.techbuz.ridehud.data.map.online

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

data class NetworkState(val online: Boolean = false, val unmetered: Boolean = false)

class ConnectivityMonitor(context: Context) {
    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    val state: Flow<NetworkState> = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(capabilities.toState())
            }

            override fun onLost(network: Network) {
                trySend(NetworkState())
            }
        }
        // No callback arrives while there is no network at all, so report the starting state first.
        trySend(current())
        manager.registerDefaultNetworkCallback(callback)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.conflate().distinctUntilChanged()

    fun isOnline(): Boolean = current().online

    private fun current() = manager.getNetworkCapabilities(manager.activeNetwork)?.toState() ?: NetworkState()

    // Validated means the system reached the internet, which a captive hotspot does not offer.
    private fun NetworkCapabilities.toState() = NetworkState(
        online = hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
        unmetered = hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
    )
}
