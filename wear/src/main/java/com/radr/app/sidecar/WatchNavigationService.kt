package com.radr.app.sidecar

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import com.radr.app.R
import com.radr.app.presentation.HudFormatters
import com.radr.app.presentation.MainActivity
import com.radr.core.protocol.FreshnessState
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.SidecarCapabilities
import com.radr.core.protocol.SidecarConstants
import com.radr.core.protocol.SidecarPaths
import com.radr.core.protocol.arrivesAtStop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal enum class StartCommandDecision {
    INITIALIZE,
    REFRESH_ONGOING,
    STOP_CLEANLY,
    STOP_UNINITIALIZED,
    NO_OP,
}

internal data class OngoingStatusSnapshot(
    val text: String,
    val structuralKey: String,
)

// Throttles routine distance updates while delivering maneuver and connection-state transitions immediately.
internal class OngoingStatusThrottler(
    private val minRoutineIntervalMs: Long = WatchNavigationService.ONGOING_UPDATE_MIN_INTERVAL_MS,
) {
    private var lastText: String? = null
    private var lastStructuralKey: String? = null
    private var lastPublishElapsedMs: Long = Long.MIN_VALUE

    fun recordPublished(snapshot: OngoingStatusSnapshot, nowElapsedMs: Long) {
        lastText = snapshot.text
        lastStructuralKey = snapshot.structuralKey
        lastPublishElapsedMs = nowElapsedMs
    }

    fun remainingDelayMs(snapshot: OngoingStatusSnapshot, nowElapsedMs: Long): Long {
        if (snapshot.text == lastText) return 0L
        val structuralChanged = lastStructuralKey == null || snapshot.structuralKey != lastStructuralKey
        if (structuralChanged || lastPublishElapsedMs == Long.MIN_VALUE) return 0L
        return (minRoutineIntervalMs - (nowElapsedMs - lastPublishElapsedMs)).coerceAtLeast(0L)
    }

    fun shouldPublish(snapshot: OngoingStatusSnapshot, nowElapsedMs: Long): Boolean {
        if (snapshot.text == lastText) return false
        val structuralChanged = lastStructuralKey == null || snapshot.structuralKey != lastStructuralKey
        if (structuralChanged || lastPublishElapsedMs == Long.MIN_VALUE || nowElapsedMs - lastPublishElapsedMs >= minRoutineIntervalMs) {
            recordPublished(snapshot, nowElapsedMs)
            return true
        }
        return false
    }
}

// Watch foreground service backing Wear OS OngoingActivity, live listeners, and the 1s monotonic freshness watchdog.
class WatchNavigationService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val statusThrottler = OngoingStatusThrottler()
    private var activeOngoingActivity: OngoingActivity? = null
    private var watchdogJob: Job? = null
    private var statusUpdateJob: Job? = null
    private var trailingFlushJob: Job? = null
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
        WatchSidecarRuntime.onPhoneCapabilityUpdated(applicationContext, reachable)
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        hideBridgedRideNotifications(applicationContext)
        WatchSidecarRuntime.advertiseWatchCapability(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (resolveStartCommandAction(intent?.action, sessionInitialized)) {
            StartCommandDecision.STOP_CLEANLY -> {
                backgroundStartBlocked = false
                cancelResumeNotification(applicationContext)
                WatchSidecarRuntime.onServiceDegraded(null)
                stopServiceCleanly(clearResumeNotification = true)
                return START_NOT_STICKY
            }
            StartCommandDecision.STOP_UNINITIALIZED -> {
                stopSelfResult(startId)
                return START_NOT_STICKY
            }
            StartCommandDecision.REFRESH_ONGOING -> {
                backgroundStartBlocked = false
                cancelResumeNotification(applicationContext)
                WatchSidecarRuntime.onServiceDegraded(null)
                promoteToOngoingForeground(ongoingStatusSnapshot(WatchSidecarRuntime.store.uiState.value))
                return START_NOT_STICKY
            }
            StartCommandDecision.NO_OP -> return START_NOT_STICKY
            StartCommandDecision.INITIALIZE -> {
                backgroundStartBlocked = false
                cancelResumeNotification(applicationContext)
                WatchSidecarRuntime.onServiceDegraded(null)
                sessionInitialized = true
                isRunning = true

                promoteToOngoingForeground(ongoingStatusSnapshot(WatchSidecarRuntime.store.uiState.value))
                registerWearableListeners()
                startFreshnessWatchdog()
                startOngoingStatusUpdates()
                serviceScope.launch {
                    val reachable = WatchSidecarRuntime.resolvePreferredPhoneNodeId(applicationContext) != null
                    WatchSidecarRuntime.onPhoneCapabilityUpdated(applicationContext, reachable)
                    if (reachable) {
                        WatchSidecarRuntime.requestStartupSync(applicationContext)
                    }
                }
                return START_NOT_STICKY
            }
        }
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

    private fun startOngoingStatusUpdates() {
        if (statusUpdateJob != null) return
        // Collect on Main.immediate so ongoing status updates serialize with promoteToOngoingForeground.
        statusUpdateJob = serviceScope.launch(Dispatchers.Main.immediate) {
            WatchSidecarRuntime.store.uiState.collect { state ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(this@WatchNavigationService, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    return@collect
                }
                val snapshot = ongoingStatusSnapshot(state)
                val nowMs = SystemClock.elapsedRealtime()
                if (!statusThrottler.shouldPublish(snapshot, nowMs)) {
                    val waitMs = statusThrottler.remainingDelayMs(snapshot, nowMs)
                    if (waitMs > 0L) {
                        trailingFlushJob?.cancel()
                        trailingFlushJob = serviceScope.launch(Dispatchers.Main.immediate) {
                            delay(waitMs)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                ContextCompat.checkSelfPermission(this@WatchNavigationService, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                            ) {
                                return@launch
                            }
                            val latest = ongoingStatusSnapshot(WatchSidecarRuntime.store.uiState.value)
                            if (!statusThrottler.shouldPublish(latest, SystemClock.elapsedRealtime())) return@launch
                            val ongoing = activeOngoingActivity ?: return@launch
                            val status = Status.Builder().addTemplate(latest.text).build()
                            try {
                                ongoing.update(applicationContext, status)
                            } catch (e: RuntimeException) {
                                Log.w(TAG, "Failed to flush ongoing activity status", e)
                            }
                        }
                    }
                    return@collect
                }
                trailingFlushJob?.cancel()
                trailingFlushJob = null
                val ongoing = activeOngoingActivity ?: return@collect
                val status = Status.Builder().addTemplate(snapshot.text).build()
                try {
                    ongoing.update(applicationContext, status)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Failed to update ongoing activity status", e)
                }
            }
        }
    }

    private fun promoteToOngoingForeground(snapshot: OngoingStatusSnapshot) {
        val touchIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_radr_status)
            .setContentTitle("Radr HUD")
            .setContentText(snapshot.text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(touchIntent)

        val ongoingStatus = Status.Builder()
            .addTemplate(snapshot.text)
            .build()

        val ongoingActivity = OngoingActivity.Builder(applicationContext, NOTIFICATION_ID, builder)
            .setAnimatedIcon(R.drawable.ic_radr_status)
            .setStaticIcon(R.drawable.ic_radr_status)
            .setTouchIntent(touchIntent)
            .setStatus(ongoingStatus)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .build()
        ongoingActivity.apply(applicationContext)
        activeOngoingActivity = ongoingActivity
        trailingFlushJob?.cancel()
        trailingFlushJob = null
        statusThrottler.recordPublished(snapshot, SystemClock.elapsedRealtime())

        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            builder.build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
    }

    private fun stopServiceCleanly(clearResumeNotification: Boolean) {
        sessionInitialized = false
        isRunning = false
        activeOngoingActivity = null
        watchdogJob?.cancel()
        watchdogJob = null
        statusUpdateJob?.cancel()
        statusUpdateJob = null
        trailingFlushJob?.cancel()
        trailingFlushJob = null
        unregisterWearableListeners()
        if (clearResumeNotification) {
            cancelResumeNotification(applicationContext)
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "WatchNavigationService FGS timeout (fgsType=$fgsType); pausing foreground service")
        WatchSidecarRuntime.onServiceDegraded(WatchServiceDegradedReason.FGS_TIMEOUT)
        stopServiceCleanly(clearResumeNotification = false)
        postResumeNotification(applicationContext, "Radr HUD paused", "Tap to resume navigation HUD")
    }

    override fun onDestroy() {
        sessionInitialized = false
        isRunning = false
        activeOngoingActivity = null
        watchdogJob?.cancel()
        statusUpdateJob?.cancel()
        trailingFlushJob?.cancel()
        unregisterWearableListeners()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        internal const val ACTION_START = "com.radr.wear.action.START"
        internal const val ACTION_REFRESH = "com.radr.wear.action.REFRESH"
        internal const val ACTION_STOP = "com.radr.wear.action.STOP"
        internal const val ONGOING_UPDATE_MIN_INTERVAL_MS = 5_000L
        private const val CHANNEL_ID = "radr_wear_hud"
        private const val NOTIFICATION_ID = 2001
        private const val NOTIFICATION_ID_RESUME = 2002
        private const val TAG = "WatchNavService"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var backgroundStartBlocked: Boolean = false

        internal fun shouldAutoStartFromBackground(
            isRunning: Boolean,
            degradedReason: WatchServiceDegradedReason?,
            backgroundStartBlocked: Boolean,
        ): Boolean = !isRunning && degradedReason == null && !backgroundStartBlocked

        internal fun resolveStartCommandAction(action: String?, sessionInitialized: Boolean): StartCommandDecision = when (action) {
            ACTION_STOP -> if (sessionInitialized) StartCommandDecision.STOP_CLEANLY else StartCommandDecision.STOP_UNINITIALIZED
            ACTION_REFRESH -> if (sessionInitialized) StartCommandDecision.REFRESH_ONGOING else StartCommandDecision.STOP_UNINITIALIZED
            else -> if (sessionInitialized) StartCommandDecision.NO_OP else StartCommandDecision.INITIALIZE
        }

        fun start(context: Context, fromBackground: Boolean = false) {
            val degraded = WatchSidecarRuntime.store.uiState.value.serviceDegradedReason
            // Avoid retrying background FGS starts on every tick after timeout or blocked start until explicit recovery.
            if (fromBackground && !shouldAutoStartFromBackground(isRunning, degraded, backgroundStartBlocked)) {
                return
            }
            if (isRunning) return
            if (!fromBackground) {
                backgroundStartBlocked = false
            }
            val intent = Intent(context, WatchNavigationService::class.java).apply {
                action = ACTION_START
            }
            // DataLayerListenerService runs in the background where Android 14+/Wear OS 5 can block FGS starts until MainActivity opens.
            try {
                context.startForegroundService(intent)
            } catch (e: IllegalStateException) {
                backgroundStartBlocked = true
                Log.w(TAG, "Deferred WatchNavigationService start from background", e)
                if (WatchSidecarRuntime.store.uiState.value.serviceDegradedReason == null) {
                    WatchSidecarRuntime.onServiceDegraded(WatchServiceDegradedReason.BACKGROUND_START_BLOCKED)
                    postResumeNotification(context.applicationContext, "Radr ride active", "Tap to open watch HUD")
                }
            }
        }

        fun refreshIfRunning(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, WatchNavigationService::class.java).apply {
                action = ACTION_REFRESH
            }
            try {
                context.startService(intent)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Failed to refresh WatchNavigationService", e)
            }
        }

        fun ensureStarted(context: Context) {
            if (isRunning) {
                refreshIfRunning(context)
            } else {
                start(context)
            }
        }

        fun stop(context: Context) {
            backgroundStartBlocked = false
            cancelResumeNotification(context.applicationContext)
            WatchSidecarRuntime.onServiceDegraded(null)
            if (!isRunning) return
            val intent = Intent(context, WatchNavigationService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.startService(intent)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Failed to stop WatchNavigationService", e)
            }
        }

        internal fun ongoingStatusSnapshot(state: WatchHudUiState): OngoingStatusSnapshot = OngoingStatusSnapshot(
            text = ongoingStatusText(state),
            structuralKey = "${state.sessionState}|${state.freshness}|${state.clearGuidance}|${state.showReconnectingBanner}|${state.maneuverType}|${state.maneuverId.orEmpty()}",
        )

        internal fun ongoingStatusText(state: WatchHudUiState): String = when {
            state.clearGuidance || state.showReconnectingBanner ||
                state.freshness == FreshnessState.DISCONNECTED || state.freshness == FreshnessState.STALE -> "Reconnecting..."
            state.sessionState == SessionState.GPS_UNAVAILABLE || state.freshness == FreshnessState.GPS_UNAVAILABLE -> "GPS lost"
            state.sessionState == SessionState.FREE_ROAM -> "Free-roam map"
            state.sessionState == SessionState.OFF_ROUTE -> "Off route"
            state.sessionState == SessionState.REROUTING -> "Rerouting"
            state.distanceToManeuverMeters != null ->
                "${HudFormatters.maneuverLabel(state.maneuverType, state.maneuverModifier, state.sessionState, arrivesAtStop(state.maneuverType, state.distanceToManeuverMeters, state.remainingDistanceMeters))} ${HudFormatters.distance(state.distanceToManeuverMeters, state.unitSystem)}"
            else -> "Radr HUD active"
        }

        private fun hasNotificationPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        private fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Radr Navigation HUD",
                NotificationManager.IMPORTANCE_LOW,
            )
            manager.createNotificationChannel(channel)
        }

        private fun postResumeNotification(context: Context, title: String, text: String) {
            if (!hasNotificationPermission(context)) return
            ensureChannel(context)
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val touchIntent = PendingIntent.getActivity(
                context,
                1,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_radr_status)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(touchIntent)
                .build()
            try {
                manager.notify(NOTIFICATION_ID_RESUME, notification)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Failed to post resume notification", e)
            }
        }

        private fun cancelResumeNotification(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.cancel(NOTIFICATION_ID_RESUME)
        }
    }
}
