package com.radr.app.navigation

import android.Manifest
import android.app.Notification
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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.radr.app.MainActivity
import com.radr.app.R
import com.radr.app.data.navigation.ActiveRouteStore
import com.radr.app.data.navigation.FusedLocationProviderAdapter
import com.radr.app.data.navigation.PersistedActiveRoute
import com.radr.app.data.navigation.ReplayLocationProvider
import com.radr.app.data.navigation.ReplayNavigationEngine
import com.radr.app.data.settings.RadrPreferencesRepository
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.sidecar.WearablePhoneSidecarTransport
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.UnitSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// Foreground service (location type) owning active navigation, route persistence, and Sidecar publishing while locked.
class NavigationService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var activeRouteStore: ActiveRouteStore
    private lateinit var preferencesRepository: RadrPreferencesRepository
    private var coordinator: NavigationSessionCoordinator? = null
    private var voiceGuidance: VoiceGuidanceController? = null

    override fun onCreate() {
        super.onCreate()
        activeRouteStore = ActiveRouteStore(applicationContext)
        preferencesRepository = RadrPreferencesRepository(applicationContext)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopNavigationAndSelf(clearSavedRoute = true)
                return START_NOT_STICKY
            }
            ACTION_START_REPLAY, ACTION_START_LIVE -> {
                val useLiveGps = intent.action == ACTION_START_LIVE
                val profileName = intent.getStringExtra(EXTRA_RIDER_PROFILE) ?: RiderProfile.MOTORCYCLE.name
                val profile = runCatching { RiderProfile.valueOf(profileName) }.getOrDefault(RiderProfile.MOTORCYCLE)
                val themeName = intent.getStringExtra(EXTRA_THEME_ID) ?: ThemeId.GREEN_CRT.name
                val theme = runCatching { ThemeId.valueOf(themeName) }.getOrDefault(ThemeId.GREEN_CRT)
                val unitName = intent.getStringExtra(EXTRA_UNIT_SYSTEM) ?: UnitSystem.METRIC.name
                val units = runCatching { UnitSystem.valueOf(unitName) }.getOrDefault(UnitSystem.METRIC)
                val haptics = intent.getBooleanExtra(EXTRA_HAPTICS_ENABLED, true)
                val ttsEnabled = intent.getBooleanExtra(EXTRA_TTS_ENABLED, false)

                if (!hasFineLocationPermission()) {
                    _statusSummary.value = "Fine location permission required"
                    activeRouteStore.clear()
                    stopSelf()
                    return START_NOT_STICKY
                }

                val route = activeRouteStore.load()?.toNavigationRoute()
                    ?: ReplayNavigationEngine.sampleRoute(profile)

                val label = if (useLiveGps) "Navigating to ${route.destinationLabel}..." else "Replay: ${route.destinationLabel}..."
                try {
                    startForegroundNavigation(label)
                } catch (_: SecurityException) {
                    // Permission revoked between UI check and service start (Gate G10).
                    _statusSummary.value = "Location permission revoked"
                    activeRouteStore.clear()
                    stopSelf()
                    return START_NOT_STICKY
                }
                startNavigationSession(route, theme, units, haptics, ttsEnabled, useLiveGps)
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

    private fun startNavigationSession(
        route: NavigationRoute,
        theme: ThemeId,
        units: UnitSystem,
        haptics: Boolean,
        ttsEnabled: Boolean,
        useLiveGps: Boolean,
    ) {
        coordinator?.shutdown()
        voiceGuidance?.shutdown()
        voiceGuidance = if (ttsEnabled) VoiceGuidanceController(applicationContext) else null
        val locationProvider = if (useLiveGps) {
            FusedLocationProviderAdapter(applicationContext)
        } else {
            ReplayLocationProvider(
                fixes = ReplayNavigationEngine.fixesAlongRoute(route),
                emitDelayMs = 2_000L,
            )
        }
        val engine = ReplayNavigationEngine(
            locationProvider = locationProvider,
            scope = serviceScope,
        )
        val transport = WearablePhoneSidecarTransport(applicationContext)
        val newCoordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = serviceScope,
            onThemeChanged = { updatedTheme ->
                _activeTheme.value = updatedTheme
                serviceScope.launch { preferencesRepository.setTheme(updatedTheme) }
            },
            onStopRequested = { stopNavigationAndSelf(clearSavedRoute = true) },
        )
        _activeTheme.value = theme
        coordinator = newCoordinator
        newCoordinator.startCommandListener()
        newCoordinator.startSession(
            route = route,
            themeId = theme,
            unitSystem = units,
            haptics = haptics,
        )
        val sid = newCoordinator.sessionState.value?.sessionId ?: route.routeId
        activeRouteStore.save(PersistedActiveRoute.from(sid, routeRevision = 1, route = route))
        _isRunning.value = true

        serviceScope.launch {
            newCoordinator.latestTick.collect { tick ->
                if (tick == null) return@collect
                if (useLiveGps && !hasFineLocationPermission()) {
                    _statusSummary.value = "Location permission revoked"
                    stopNavigationAndSelf(clearSavedRoute = true)
                    return@collect
                }
                _currentSpeedKmh.value = tick.speedKmh
                voiceGuidance?.onNavTick(tick)
                val summary = when (tick.state) {
                    SessionState.NAVIGATING -> "${tick.maneuverType.name} in ${tick.distanceToManeuverMeters ?: 0}m (${tick.roadName ?: "Route"})"
                    SessionState.OFF_ROUTE -> "Off route - waiting for signal"
                    SessionState.ARRIVED -> "Arrived at ${route.destinationLabel}"
                    SessionState.GPS_UNAVAILABLE -> "GPS lost"
                    else -> "Radr navigation active"
                }
                _statusSummary.value = summary
                updateNotification(summary)
                if (tick.state == SessionState.ARRIVED) {
                    activeRouteStore.clear()
                }
            }
        }
    }

    private fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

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

    private fun stopNavigationAndSelf(clearSavedRoute: Boolean) {
        coordinator?.shutdown()
        coordinator = null
        voiceGuidance?.shutdown()
        voiceGuidance = null
        if (clearSavedRoute) {
            activeRouteStore.clear()
        }
        _isRunning.value = false
        _currentSpeedKmh.value = 0
        _statusSummary.value = "Idle"
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        coordinator?.shutdown()
        coordinator = null
        voiceGuidance?.shutdown()
        voiceGuidance = null
        _isRunning.value = false
        _currentSpeedKmh.value = 0
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START_REPLAY = "com.radr.app.action.START_REPLAY"
        const val ACTION_START_LIVE = "com.radr.app.action.START_LIVE"
        const val ACTION_STOP = "com.radr.app.action.STOP"
        const val ACTION_UPDATE_THEME = "com.radr.app.action.UPDATE_THEME"
        const val EXTRA_RIDER_PROFILE = "extra_rider_profile"
        const val EXTRA_THEME_ID = "extra_theme_id"
        const val EXTRA_UNIT_SYSTEM = "extra_unit_system"
        const val EXTRA_HAPTICS_ENABLED = "extra_haptics_enabled"
        const val EXTRA_TTS_ENABLED = "extra_tts_enabled"

        private const val CHANNEL_ID = "radr_navigation"
        private const val NOTIFICATION_ID = 1001

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _statusSummary = MutableStateFlow("Idle")
        val statusSummary: StateFlow<String> = _statusSummary.asStateFlow()

        private val _currentSpeedKmh = MutableStateFlow(0)
        val currentSpeedKmh: StateFlow<Int> = _currentSpeedKmh.asStateFlow()

        private val _activeTheme = MutableStateFlow<ThemeId?>(null)
        val activeTheme: StateFlow<ThemeId?> = _activeTheme.asStateFlow()

        fun startNavigation(
            context: Context,
            route: NavigationRoute,
            themeId: ThemeId,
            unitSystem: UnitSystem,
            hapticsEnabled: Boolean,
            ttsEnabled: Boolean = false,
            useLiveGps: Boolean,
        ) {
            ActiveRouteStore(context).save(PersistedActiveRoute.from(route.routeId, 1, route))
            val intent = Intent(context, NavigationService::class.java).apply {
                action = if (useLiveGps) ACTION_START_LIVE else ACTION_START_REPLAY
                putExtra(EXTRA_RIDER_PROFILE, route.riderProfile.name)
                putExtra(EXTRA_THEME_ID, themeId.name)
                putExtra(EXTRA_UNIT_SYSTEM, unitSystem.name)
                putExtra(EXTRA_HAPTICS_ENABLED, hapticsEnabled)
                putExtra(EXTRA_TTS_ENABLED, ttsEnabled)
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

        fun updateTheme(context: Context, themeId: ThemeId) {
            val intent = Intent(context, NavigationService::class.java).apply {
                action = ACTION_UPDATE_THEME
                putExtra(EXTRA_THEME_ID, themeId.name)
            }
            context.startService(intent)
        }
    }
}
