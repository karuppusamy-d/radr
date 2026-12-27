package net.techbuz.ridehud

import android.content.Context
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import net.techbuz.ridehud.i18n.WatchLocales
import net.techbuz.ridehud.sidecar.WatchSidecarRuntime
import net.techbuz.ridehud.core.protocol.SidecarCapabilities
import net.techbuz.ridehud.core.protocol.SidecarConstants
import net.techbuz.ridehud.core.protocol.SidecarPaths

class DataLayerListenerService : WearableListenerService() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(WatchLocales.wrapContext(newBase))
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        if (!messageEvent.path.startsWith(SidecarPaths.PREFIX)) return
        WatchSidecarRuntime.handleMessage(applicationContext, messageEvent.path, messageEvent.data.copyOf())
    }

    override fun onDataChanged(dataEvents: DataEventBuffer) {
        // Freeze and extract strings before DataEventBuffer is closed at callback return.
        val payloads = mutableListOf<Pair<String, String>>()
        for (event in dataEvents) {
            if (event.type == DataEvent.TYPE_CHANGED) {
                val path = event.dataItem.uri.path ?: continue
                if (!path.startsWith(SidecarPaths.PREFIX)) continue
                val json = DataMapItem.fromDataItem(event.dataItem)
                    .dataMap
                    .getString(SidecarConstants.DATA_KEY_PAYLOAD)
                    ?: continue
                payloads.add(path to json)
            }
        }
        payloads.forEach { (path, json) ->
            WatchSidecarRuntime.handleDataPayload(applicationContext, path, json)
        }
    }

    override fun onCapabilityChanged(capabilityInfo: CapabilityInfo) {
        if (capabilityInfo.name == SidecarCapabilities.PHONE) {
            WatchSidecarRuntime.onPhoneCapabilityUpdated(applicationContext, capabilityInfo.nodes.isNotEmpty())
        }
    }
}
