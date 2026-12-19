package com.radr.app.navigation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.radr.app.MainActivity
import com.radr.app.R
import com.radr.app.data.navigation.ReplayLocationProvider
import com.radr.app.data.navigation.ReplayNavigationEngine
import com.radr.app.sidecar.WearablePhoneSidecarTransport
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.ThemeId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// Foreground service (location type) that owns active navigation and Sidecar publishing while the phone is locked.
class NavigationService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var coordinator: NavigationSessionCoordinator? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopNavigationAndSelf()
                return START_NOT_STICKY
            }
            ACTION_START_REPLAY -> {
                val profileName = intent.getStringExtra(EXTRA_RIDER_PROFILE) ?: RiderProfile.MOTORCYCLE.name
                val profile = runCatching { RiderProfile.valueOf(profileName) }.getOrDefault(RiderProfile.MOTORCYCLE)
                val themeName = intent.getStringExtra(EXTRA_THEME_ID) ?: ThemeId.GREEN_CRT.name
                val theme = runCatching { ThemeId.valueOf(themeName) }.getOrDefault(ThemeId.GREEN_CRT)

                startForegroundNavigation("Starting ${profile.name.lowercase()} replay...")
                startReplaySession(profile, theme)
                return START_NOT_STICKY
            }
            ACTION_UPDATE_THEME -> {
                val themeName = intent.getStringExtra(EXTRA_THEME_ID) ?: return START_NOT_STICKY
                val theme = runCatching { ThemeId.valueOf(themeName) }.getOrNull() ?: return START_NOT_STICKY
                coordinator?.updateTheme(theme)
                return START_NOT_STICKY
            }
            else -> return START_NOT_STICKY
        }
    }

    private fun startReplaySession(profile: RiderProfile, theme: ThemeId) {
        coordinator?.shutdown()
        val route = ReplayNavigationEngine.sampleRoute(profile)
        val locationProvider = ReplayLocationProvider(
            fixes = ReplayNavigationEngine.sampleFixes(profile),
            emitDelayMs = 2_000L,
        )
        val engine = ReplayNavigationEngine(
            locationProvider = locationProvider,
            scope = serviceScope,
        )
        val transport = WearablePhoneSidecarTransport(applicationContext)
        val newCoordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = serviceScope,
            onStopRequested = { stopNavigationAndSelf() },
        )
        coordinator = newCoordinator
        newCoordinator.startCommandListener()
        newCoordinator.startSession(route = route, themeId = theme)
        _isRunning.value = true

        serviceScope.launch {
            newCoordinator.latestTick.collect { tick ->
                if (tick == null) return@collect
                val summary = when (tick.state) {
                    SessionState.NAVIGATING -> "${tick.maneuverType.name} in ${tick.distanceToManeuverMeters ?: 0}m (${tick.roadName ?: "Route"})"
                    SessionState.OFF_ROUTE -> "Off route - waiting for signal"
                    SessionState.ARRIVED -> "Arrived at destination"
                    SessionState.GPS_UNAVAILABLE -> "GPS lost"
                    else -> "Radr navigation active"
                }
                _statusSummary.value = summary
                updateNotification(summary)
            }
        }
    }

    private fun startForegroundNavigation(contentText: String) {
        val notification = buildNotification(contentText)
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
    }

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        try {
            manager.notify(NOTIFICATION_ID, buildNotification(contentText))
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS may be denied on API 33+; keep foreground session running safely.
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, NavigationService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Radr Navigation")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Active Navigation",
            NotificationManager.IMPORTANCE_LOW,
        )
        manager.createNotificationChannel(channel)
    }

    private fun stopNavigationAndSelf() {
        coordinator?.shutdown()
        coordinator = null
        _isRunning.value = false
        _statusSummary.value = "Idle"
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        coordinator?.shutdown()
        coordinator = null
        _isRunning.value = false
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START_REPLAY = "com.radr.app.action.START_REPLAY"
        const val ACTION_STOP = "com.radr.app.action.STOP"
        const val ACTION_UPDATE_THEME = "com.radr.app.action.UPDATE_THEME"
        const val EXTRA_RIDER_PROFILE = "extra_rider_profile"
        const val EXTRA_THEME_ID = "extra_theme_id"

        private const val CHANNEL_ID = "radr_navigation"
        private const val NOTIFICATION_ID = 1001

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _statusSummary = MutableStateFlow("Idle")
        val statusSummary: StateFlow<String> = _statusSummary.asStateFlow()

        fun startReplay(context: Context, profile: RiderProfile, themeId: ThemeId) {
            val intent = Intent(context, NavigationService::class.java).apply {
                action = ACTION_START_REPLAY
                putExtra(EXTRA_RIDER_PROFILE, profile.name)
                putExtra(EXTRA_THEME_ID, themeId.name)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, NavigationService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
