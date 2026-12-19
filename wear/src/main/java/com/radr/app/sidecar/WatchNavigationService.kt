package com.radr.app.sidecar

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import com.radr.app.R
import com.radr.app.presentation.MainActivity
import com.radr.core.protocol.SidecarCapabilities
import com.radr.core.protocol.SidecarConstants
import com.radr.core.protocol.SidecarPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// Watch foreground service backing Wear OS OngoingActivity, live listeners, and the 1s monotonic freshness watchdog.
class WatchNavigationService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var watchdogJob: Job? = null
    private var listenersRegistered = false
    private var sessionInitialized = false

    private val messageListener = MessageClient.OnMessageReceivedListener { event ->
        if (event.path.startsWith(SidecarPaths.PREFIX)) {
            WatchSidecarRuntime.handleMessage(applicationContext, event.path, event.data.copyOf())
        }
    }

    private val dataListener = DataClient.OnDataChangedListener { buffer ->
        // Copy DataEventBuffer entries synchronously before buffer is released.
        val items = mutableListOf<Pair<String, String>>()
        for (event in buffer) {
            if (event.type == DataEvent.TYPE_CHANGED) {
                val path = event.dataItem.uri.path ?: continue
                if (!path.startsWith(SidecarPaths.PREFIX)) continue
                val payload = DataMapItem.fromDataItem(event.dataItem)
                    .dataMap
                    .getString(SidecarConstants.DATA_KEY_PAYLOAD)
                    ?: continue
                items.add(path to payload)
            }
        }
        items.forEach { (path, json) ->
            WatchSidecarRuntime.handleDataPayload(applicationContext, path, json)
        }
    }

    private val capabilityListener = CapabilityClient.OnCapabilityChangedListener { info ->
        if (info.name != SidecarCapabilities.PHONE) return@OnCapabilityChangedListener
        val reachable = info.nodes.isNotEmpty()
        WatchSidecarRuntime.onPhoneCapabilityUpdated(reachable)
        if (reachable) {
            serviceScope.launch { WatchSidecarRuntime.sendRequestSync(applicationContext) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        WatchSidecarRuntime.advertiseWatchCapability(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServiceCleanly()
            return START_NOT_STICKY
        }

        if (sessionInitialized) {
            return START_NOT_STICKY
        }
        sessionInitialized = true
        isRunning = true

        promoteToOngoingForeground("Radr HUD active")
        registerWearableListeners()
        startFreshnessWatchdog()
        serviceScope.launch {
            val reachable = WatchSidecarRuntime.resolvePreferredPhoneNodeId(applicationContext) != null
            WatchSidecarRuntime.onPhoneCapabilityUpdated(reachable)
            if (reachable) {
                WatchSidecarRuntime.sendRequestSync(applicationContext)
            }
        }
        return START_NOT_STICKY
    }

    private fun registerWearableListeners() {
        if (listenersRegistered) return
        Wearable.getMessageClient(this).addListener(messageListener)
        Wearable.getDataClient(this).addListener(dataListener)
        Wearable.getCapabilityClient(this).addListener(capabilityListener, SidecarCapabilities.PHONE)
        listenersRegistered = true
    }

    private fun unregisterWearableListeners() {
        if (!listenersRegistered) return
        Wearable.getMessageClient(this).removeListener(messageListener)
        Wearable.getDataClient(this).removeListener(dataListener)
        Wearable.getCapabilityClient(this).removeListener(capabilityListener)
        listenersRegistered = false
    }

    private fun startFreshnessWatchdog() {
        if (watchdogJob != null) return
        watchdogJob = serviceScope.launch {
            while (isActive) {
                delay(1_000L)
                WatchSidecarRuntime.store.evaluateFreshness()
            }
        }
    }

    private fun promoteToOngoingForeground(statusText: String) {
        val touchIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Radr HUD")
            .setContentText(statusText)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setContentIntent(touchIntent)

        val ongoingStatus = Status.Builder()
            .addTemplate(statusText)
            .build()

        val ongoingActivity = OngoingActivity.Builder(applicationContext, NOTIFICATION_ID, builder)
            .setStaticIcon(R.mipmap.ic_launcher)
            .setTouchIntent(touchIntent)
            .setStatus(ongoingStatus)
            .build()
        ongoingActivity.apply(applicationContext)

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            builder.build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Radr Navigation HUD",
            NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
    }

    private fun stopServiceCleanly() {
        sessionInitialized = false
        isRunning = false
        watchdogJob?.cancel()
        watchdogJob = null
        unregisterWearableListeners()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        sessionInitialized = false
        isRunning = false
        watchdogJob?.cancel()
        unregisterWearableListeners()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val ACTION_START = "com.radr.wear.action.START"
        private const val ACTION_STOP = "com.radr.wear.action.STOP"
        private const val CHANNEL_ID = "radr_wear_hud"
        private const val NOTIFICATION_ID = 2001

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            if (isRunning) return
            val intent = Intent(context, WatchNavigationService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, WatchNavigationService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
