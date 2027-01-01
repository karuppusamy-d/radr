package net.techbuz.ridehud.sidecar

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.annotation.StringRes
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
import net.techbuz.ridehud.R
import net.techbuz.ridehud.i18n.WatchLocales
import net.techbuz.ridehud.presentation.HudFormatters
import net.techbuz.ridehud.presentation.MainActivity
import net.techbuz.ridehud.core.protocol.FreshnessState
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SidecarCapabilities
import net.techbuz.ridehud.core.protocol.SidecarConstants
import net.techbuz.ridehud.core.protocol.SidecarPaths
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.arrivesAtStop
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

internal sealed interface OngoingStatusSpec {
    data class Fixed(@StringRes val textRes: Int) : OngoingStatusSpec
    data class Maneuver(
        @StringRes val maneuverRes: Int,
        val distanceMeters: Int,
        val unitSystem: UnitSystem,
    ) : OngoingStatusSpec
}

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

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(WatchLocales.wrapContext(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        hideBridgedRideNotifications(applicationContext)
        WatchSidecarRuntime.advertiseWatchCapability(applicationContext)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        WatchLocales.syncFromSystem(this)
        ensureChannel(this)
        if (sessionInitialized && isRunning) {
            promoteToOngoingForeground(ongoingStatusSnapshot(this, WatchSidecarRuntime.store.uiState.value))
        }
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
                ensureChannel(WatchLocales.localizedContext(this))
                promoteToOngoingForeground(ongoingStatusSnapshot(this, WatchSidecarRuntime.store.uiState.value))
                return START_NOT_STICKY
            }
            StartCommandDecision.NO_OP -> return START_NOT_STICKY
            StartCommandDecision.INITIALIZE -> {
                backgroundStartBlocked = false
                cancelResumeNotification(applicationContext)
                WatchSidecarRuntime.onServiceDegraded(null)
                sessionInitialized = true
                isRunning = true

                promoteToOngoingForeground(ongoingStatusSnapshot(this, WatchSidecarRuntime.store.uiState.value))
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
                val snapshot = ongoingStatusSnapshot(this@WatchNavigationService, state)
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
                            val latest = ongoingStatusSnapshot(this@WatchNavigationService, WatchSidecarRuntime.store.uiState.value)
                            if (!statusThrottler.shouldPublish(latest, SystemClock.elapsedRealtime())) return@launch
                            val ongoing = activeOngoingActivity ?: return@launch
                            val status = buildOngoingStatus(latest.text)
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
                val status = buildOngoingStatus(snapshot.text)
                try {
                    ongoing.update(applicationContext, status)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Failed to update ongoing activity status", e)
                }
            }
        }
    }

    private fun promoteToOngoingForeground(snapshot: OngoingStatusSnapshot) {
        val localized = WatchLocales.localizedContext(this)
        val touchIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ridehud_status)
            .setContentTitle(localized.getString(R.string.notification_hud_title))
            .setContentText(snapshot.text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(touchIntent)

        val ongoingStatus = buildOngoingStatus(snapshot.text)

        val ongoingActivity = OngoingActivity.Builder(applicationContext, NOTIFICATION_ID, builder)
            .setAnimatedIcon(R.drawable.ic_ridehud_status)
            .setStaticIcon(R.drawable.ic_ridehud_status)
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
        postResumeNotification(
            this,
            R.string.notification_hud_paused_title,
            R.string.notification_hud_paused_text,
        )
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
        internal const val ACTION_START = "net.techbuz.ridehud.wear.action.START"
        internal const val ACTION_REFRESH = "net.techbuz.ridehud.wear.action.REFRESH"
        internal const val ACTION_STOP = "net.techbuz.ridehud.wear.action.STOP"
        internal const val ONGOING_UPDATE_MIN_INTERVAL_MS = 5_000L
        private const val CHANNEL_ID = "ridehud_wear_hud"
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
                    postResumeNotification(
                        context.applicationContext,
                        R.string.notification_ride_active_title,
                        R.string.notification_ride_active_text,
                    )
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

        // Pass text as a template part so localized strings containing '#' are never misparsed.
        private fun buildOngoingStatus(text: String): Status =
            Status.Builder().addTemplate("#s#").addPart("s", Status.TextPart(text)).build()

        internal fun ongoingStatusSpec(state: WatchHudUiState): OngoingStatusSpec = when {
            state.clearGuidance || state.showReconnectingBanner ||
                state.freshness == FreshnessState.DISCONNECTED || state.freshness == FreshnessState.STALE ->
                OngoingStatusSpec.Fixed(R.string.status_reconnecting)
            state.sessionState == SessionState.GPS_UNAVAILABLE || state.freshness == FreshnessState.GPS_UNAVAILABLE ->
                OngoingStatusSpec.Fixed(R.string.status_gps_lost)
            state.sessionState == SessionState.FREE_ROAM ->
                OngoingStatusSpec.Fixed(R.string.ongoing_free_roam_map)
            state.sessionState == SessionState.OFF_ROUTE ->
                OngoingStatusSpec.Fixed(R.string.ambient_off_route)
            state.sessionState == SessionState.REROUTING ->
                OngoingStatusSpec.Fixed(R.string.ambient_rerouting)
            state.distanceToManeuverMeters != null -> OngoingStatusSpec.Maneuver(
                maneuverRes = HudFormatters.maneuverLabelRes(
                    state.maneuverType,
                    state.maneuverModifier,
                    state.sessionState,
                    arrivesAtStop(state.maneuverType, state.distanceToManeuverMeters, state.remainingDistanceMeters),
                ),
                distanceMeters = state.distanceToManeuverMeters,
                unitSystem = state.unitSystem,
            )
            else -> OngoingStatusSpec.Fixed(R.string.ongoing_hud_active)
        }

        internal fun ongoingStatusStructuralKey(state: WatchHudUiState, localeTag: String = ""): String =
            "${state.sessionState}|${state.freshness}|${state.clearGuidance}|${state.showReconnectingBanner}|${state.maneuverType}|${state.maneuverId.orEmpty()}|${state.unitSystem}|$localeTag"

        internal fun ongoingStatusSnapshot(context: Context, state: WatchHudUiState): OngoingStatusSnapshot {
            val localized = WatchLocales.localizedContext(context)
            val localeTag = WatchLocales.effectiveLocale(localized).toLanguageTag()
            return OngoingStatusSnapshot(
                text = ongoingStatusText(localized, state),
                structuralKey = ongoingStatusStructuralKey(state, localeTag),
            )
        }

        internal fun ongoingStatusText(context: Context, state: WatchHudUiState): String {
            val localized = WatchLocales.localizedContext(context)
            return when (val spec = ongoingStatusSpec(state)) {
                is OngoingStatusSpec.Fixed -> localized.getString(spec.textRes)
                is OngoingStatusSpec.Maneuver -> localized.getString(
                    R.string.ongoing_maneuver_distance,
                    localized.getString(spec.maneuverRes),
                    HudFormatters.distance(localized, spec.distanceMeters, spec.unitSystem),
                )
            }
        }

        private fun hasNotificationPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        private fun ensureChannel(context: Context) {
            val localized = WatchLocales.localizedContext(context)
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                localized.getString(R.string.notification_channel_hud),
                NotificationManager.IMPORTANCE_LOW,
            )
            manager.createNotificationChannel(channel)
        }

        private fun postResumeNotification(context: Context, @StringRes titleRes: Int, @StringRes textRes: Int) {
            if (!hasNotificationPermission(context)) return
            val localized = WatchLocales.localizedContext(context)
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
                .setSmallIcon(R.drawable.ic_ridehud_status)
                .setContentTitle(localized.getString(titleRes))
                .setContentText(localized.getString(textRes))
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
