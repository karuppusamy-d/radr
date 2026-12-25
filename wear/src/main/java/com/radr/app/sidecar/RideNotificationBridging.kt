package com.radr.app.sidecar

import android.content.Context
import androidx.wear.phone.interactions.notifications.BridgingConfig
import androidx.wear.phone.interactions.notifications.BridgingManager
import com.radr.core.protocol.SidecarConstants

// Phone Live Updates can reach Wear OS 7 watches, where this app already shows the ride itself.
internal fun hideBridgedRideNotifications(context: Context) {
    val config = BridgingConfig.Builder(context, true)
        .addExcludedTag(SidecarConstants.RIDE_NOTIFICATION_BRIDGE_TAG)
        .build()
    BridgingManager.fromContext(context).setConfig(config)
}
