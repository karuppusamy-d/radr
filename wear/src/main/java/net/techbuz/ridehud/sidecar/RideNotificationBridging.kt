package net.techbuz.ridehud.sidecar

import android.content.Context
import android.util.Log
import androidx.wear.phone.interactions.notifications.BridgingConfig
import androidx.wear.phone.interactions.notifications.BridgingManager
import net.techbuz.ridehud.core.protocol.SidecarConstants

// Phone Live Updates can reach Wear OS 7 watches, where this app already shows the ride itself.
internal fun hideBridgedRideNotifications(context: Context) {
    // Throws when the watch's system service is missing or updating, and a duplicate notification is better than no app.
    runCatching {
        val config = BridgingConfig.Builder(context, true)
            .addExcludedTag(SidecarConstants.RIDE_NOTIFICATION_BRIDGE_TAG)
            .build()
        BridgingManager.fromContext(context).setConfig(config)
    }.onFailure { Log.w("RideNotifications", "Could not hide the phone's ride notification", it) }
}
