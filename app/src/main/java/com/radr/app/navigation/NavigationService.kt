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
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.radr.app.MainActivity
import com.radr.app.R
import com.radr.app.appContainer
import com.radr.app.data.map.corridor.PmtilesCorridorExtractor
import com.radr.app.data.navigation.ActiveRouteStore
import com.radr.app.data.navigation.FusedLocationProviderAdapter
import com.radr.app.data.navigation.PersistedActiveRoute
import com.radr.app.data.navigation.ReplayLocationProvider
import com.radr.app.data.navigation.ReplayNavigationEngine
import com.radr.app.data.ridelog.RideRecorder
import com.radr.app.data.settings.RadrPreferencesRepository
import com.radr.app.data.settings.ThemeStudioReducer
import com.radr.app.data.settings.ThemeStudioRepository
import com.radr.app.data.settings.ThemeStudioState
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.UnitSystem
import com.radr.core.protocol.WatchHudStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

// Foreground service (location type) owning active navigation, route persistence, and Sidecar publishing while locked.
class NavigationService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var activeRouteStore: ActiveRouteStore
    private lateinit var preferencesRepository: RadrPreferencesRepository
    private lateinit var themeStudioRepository: ThemeStudioRepository
    private lateinit var wakeLock: NavigationWakeLockController
    private val wakeLockGuard = Any()
    private var wakeLockOwner: NavigationSessionCoordinator? = null
    private var coordinator: NavigationSessionCoordinator? = null
    private var voiceGuidance: VoiceGuidanceController? = null
    private var corridorExtractor: PmtilesCorridorExtractor? = null
    private var rerouteJob: Job? = null
    private var tickCollectorJob: Job? = null

    // Shown instead of the generic off-route text so the next tick does not hide the reroute state.
    @Volatile private var rerouteNote: String? = null

    @Volatile
    private var activeRegionFile: File? = null

    @Volatile
    private var latestStudio: ThemeStudioState? = null

    private val rideRecorder = RideRecorder()

    override fun onCreate() {
        super.onCreate()
        val container = applicationContext.appContainer
        activeRouteStore = ActiveRouteStore(applicationContext)
        preferencesRepository = container.settingsRepository
        themeStudioRepository = container.themeStudioRepository
        wakeLock = NavigationWakeLockController.forContext(applicationContext)
        ensureNotificationChannel()
        serviceScope.launch {
            preferencesRepository.settings
                .map { it.activeRegionFileName }
                .distinctUntilChanged()
                .collect { name -> activeRegionFile = container.offlineRegionStore.resolveActiveRegion(name)?.file }
        }
        serviceScope.launch {
            themeStudioRepository.state.collect { studio ->
                latestStudio = studio
                coordinator?.syncTheme(studio.themeId)
                _activeTheme.value = studio.themeId
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                if (_isRunning.value && !_isFreeRoam.value) {
                    finishActiveNavigation(clearSavedRoute = true)
                } else {
                    stopNavigationAndSelf(clearSavedRoute = true)
                }
                return START_NOT_STICKY
            }
            ACTION_STOP_FREE_ROAM -> {
                stopNavigationAndSelf(clearSavedRoute = false)
                return START_NOT_STICKY
            }
            ACTION_START_FREE_ROAM -> {
                if (_isRunning.value && !_isFreeRoam.value) {
                    // Active route navigation already streams live poses to the watch; do not replace it with free-roam.
                    return START_NOT_STICKY
                }
                val profileName = intent.getStringExtra(EXTRA_RIDER_PROFILE) ?: RiderProfile.MOTORCYCLE.name
                val profile = runCatching { RiderProfile.valueOf(profileName) }.getOrDefault(RiderProfile.MOTORCYCLE)
                val themeName = intent.getStringExtra(EXTRA_THEME_ID) ?: ThemeId.PHOSPHOR.name
                val theme = runCatching { ThemeId.valueOf(themeName) }.getOrDefault(ThemeId.PHOSPHOR)
                val unitName = intent.getStringExtra(EXTRA_UNIT_SYSTEM) ?: UnitSystem.METRIC.name
                val units = runCatching { UnitSystem.valueOf(unitName) }.getOrDefault(UnitSystem.METRIC)
                val haptics = intent.getBooleanExtra(EXTRA_HAPTICS_ENABLED, true)

                if (!hasFineLocationPermission()) {
                    _statusSummary.value = "Fine location permission required for watch free-roam map"
                    stopSelf()
                    return START_NOT_STICKY
                }
                try {
                    startForegroundNavigation("Streaming free-roam map to watch...")
                } catch (_: SecurityException) {
                    _statusSummary.value = "Location permission revoked"
                    stopSelf()
                    return START_NOT_STICKY
                }
                startFreeRoamSession(profile, theme, units, haptics)
                return START_NOT_STICKY
            }
            ACTION_START_REPLAY, ACTION_START_LIVE -> {
                val useLiveGps = intent.action == ACTION_START_LIVE
                val profileName = intent.getStringExtra(EXTRA_RIDER_PROFILE) ?: RiderProfile.MOTORCYCLE.name
                val profile = runCatching { RiderProfile.valueOf(profileName) }.getOrDefault(RiderProfile.MOTORCYCLE)
                val themeName = intent.getStringExtra(EXTRA_THEME_ID) ?: ThemeId.PHOSPHOR.name
                val theme = runCatching { ThemeId.valueOf(themeName) }.getOrDefault(ThemeId.PHOSPHOR)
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
        tickCollectorJob?.cancel()
        tickCollectorJob = null
        finishRideRecording()
        // Only real GPS rides go into the ride log; replays are simulations.
        if (useLiveGps) rideRecorder.start(route.riderProfile, route.destinationLabel)
        voiceGuidance?.shutdown()
        voiceGuidance = if (ttsEnabled) VoiceGuidanceController(applicationContext) else null
        val locationProvider = if (useLiveGps) {
            FusedLocationProviderAdapter(applicationContext)
        } else {
            ReplayLocationProvider(
                fixes = ReplayNavigationEngine.fixesAlongRoute(route),
                emitDelayMs = (ReplayNavigationEngine.REPLAY_STEP_SECONDS * 1000).toLong(),
            )
        }
        val engine = ReplayNavigationEngine(
            locationProvider = locationProvider,
            scope = serviceScope,
        )
        val container = applicationContext.appContainer
        val transport = container.sidecarTransport
        corridorExtractor?.close()
        val extractor = PmtilesCorridorExtractor { activeRegionFile }
        corridorExtractor = extractor
        lateinit var newCoordinator: NavigationSessionCoordinator
        newCoordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = serviceScope,
            onThemeChanged = { updatedTheme ->
                _activeTheme.value = updatedTheme
                serviceScope.launch { themeStudioRepository.select(updatedTheme.name) }
            },
            onStopRequested = { finishActiveNavigation(clearSavedRoute = true) },
            onThemeKeyRequested = { key -> serviceScope.launch { themeStudioRepository.select(key) } },
            themeKeyValidator = { key ->
                latestStudio?.let { ThemeStudioReducer.find(it, key) != null } ?: (ThemeCatalog.builtIn(key) != null)
            },
            onHudStyleChanged = { style -> persistHudStyle(style) },
            onPrefsChanged = ::applyWatchPrefsUpdate,
            onPrefsApplied = ::afterWatchPrefsAcked,
            baseSettings = { container.statePublisher.latestSettings },
            themeTokens = { container.statePublisher.latestThemeTokens ?: latestStudio?.toWire(System.currentTimeMillis()) },
            corridorSource = extractor,
            onTickDispatched = {
                synchronized(wakeLockGuard) {
                    if (wakeLockOwner === newCoordinator) wakeLock.onSessionActive()
                }
            },
        )
        synchronized(wakeLockGuard) {
            wakeLockOwner = newCoordinator
            wakeLock.onSessionActive()
        }
        val startTheme = latestStudio?.themeId?.takeIf { it != ThemeId.UNKNOWN } ?: theme
        _activeTheme.value = startTheme
        coordinator = newCoordinator
        newCoordinator.startCommandListener()
        newCoordinator.startSession(
            route = route,
            themeId = startTheme,
            unitSystem = units,
            haptics = haptics,
        )
        val sid = newCoordinator.sessionState.value?.sessionId ?: route.routeId
        activeRouteStore.save(PersistedActiveRoute.from(sid, routeRevision = 1, route = route))
        _activeRoute.value = route
        _isFreeRoam.value = false
        _isRunning.value = true
        rerouteJob?.cancel()
        rerouteNote = null
        // Replays follow their own line, so only live rides can leave the route.
        rerouteJob = if (useLiveGps) watchForReroute(newCoordinator, engine, route, sid) else null

        tickCollectorJob?.cancel()
        tickCollectorJob = serviceScope.launch {
            newCoordinator.latestTick.collect { tick ->
                if (tick == null) return@collect
                if (useLiveGps && !hasFineLocationPermission()) {
                    _statusSummary.value = "Location permission revoked"
                    stopNavigationAndSelf(clearSavedRoute = true)
                    return@collect
                }
                _currentSpeedKmh.value = tick.speedKmh
                _liveTick.value = tick
                val lat = tick.latitude
                val lon = tick.longitude
                if (lat != null && lon != null) rideRecorder.onFix(GeoPoint(lat, lon))
                voiceGuidance?.onNavTick(tick)
                val summary = when (tick.state) {
                    SessionState.NAVIGATING -> if (tick.distanceToManeuverMeters != null) {
                        "${tick.maneuverType.name} in ${tick.distanceToManeuverMeters}m (${tick.roadName ?: "Route"})"
                    } else {
                        "Waiting for GPS fix (${route.destinationLabel})"
                    }
                    SessionState.OFF_ROUTE -> rerouteNote ?: "Off route - waiting for signal"
                    SessionState.ARRIVED -> "Arrived at ${route.destinationLabel}"
                    SessionState.GPS_UNAVAILABLE -> "GPS lost"
                    else -> "Radr navigation active"
                }
                _statusSummary.value = summary
                updateNotification(summary)
                if (tick.state == SessionState.ARRIVED) {
                    activeRouteStore.clear()
                    finishRideRecording()
                    synchronized(wakeLockGuard) {
                        if (wakeLockOwner === newCoordinator) {
                            wakeLockOwner = null
                            wakeLock.onSessionInactive()
                        }
                    }
                }
            }
        }
    }

    private fun startFreeRoamSession(
        profile: RiderProfile,
        theme: ThemeId,
        units: UnitSystem,
        haptics: Boolean,
    ) {
        coordinator?.shutdown()
        tickCollectorJob?.cancel()
        tickCollectorJob = null
        finishRideRecording()
        voiceGuidance?.shutdown()
        voiceGuidance = null
        rerouteJob?.cancel()
        rerouteJob = null
        rerouteNote = null

        val locationProvider = FusedLocationProviderAdapter(applicationContext)
        val idleEngine = ReplayNavigationEngine(locationProvider = locationProvider, scope = serviceScope)
        val container = applicationContext.appContainer
        val transport = container.sidecarTransport
        corridorExtractor?.close()
        val extractor = PmtilesCorridorExtractor { activeRegionFile }
        corridorExtractor = extractor

        lateinit var newCoordinator: NavigationSessionCoordinator
        newCoordinator = NavigationSessionCoordinator(
            engine = idleEngine,
            transport = transport,
            scope = serviceScope,
            onThemeChanged = { updatedTheme ->
                _activeTheme.value = updatedTheme
                serviceScope.launch { themeStudioRepository.select(updatedTheme.name) }
            },
            onStopRequested = {
                serviceScope.launch { preferencesRepository.setWatchFreeRoamMap(false) }
                stopNavigationAndSelf(clearSavedRoute = false)
            },
            onThemeKeyRequested = { key -> serviceScope.launch { themeStudioRepository.select(key) } },
            themeKeyValidator = { key ->
                latestStudio?.let { ThemeStudioReducer.find(it, key) != null } ?: (ThemeCatalog.builtIn(key) != null)
            },
            onHudStyleChanged = { style -> persistHudStyle(style) },
            onPrefsChanged = ::applyWatchPrefsUpdate,
            onPrefsApplied = ::afterWatchPrefsAcked,
            baseSettings = { container.statePublisher.latestSettings },
            themeTokens = { container.statePublisher.latestThemeTokens ?: latestStudio?.toWire(System.currentTimeMillis()) },
            corridorSource = extractor,
            onTickDispatched = {
                synchronized(wakeLockGuard) {
                    if (wakeLockOwner === newCoordinator) wakeLock.onSessionActive()
                }
            },
        )
        synchronized(wakeLockGuard) {
            wakeLockOwner = newCoordinator
            wakeLock.onSessionActive()
        }
        val startTheme = latestStudio?.themeId?.takeIf { it != ThemeId.UNKNOWN } ?: theme
        _activeTheme.value = startTheme
        coordinator = newCoordinator
        newCoordinator.startCommandListener()
        newCoordinator.startFreeRoamSession(
            locationFixes = locationProvider.locationUpdates(FREE_ROAM_FIX_INTERVAL_MS),
            riderProfile = profile,
            themeId = startTheme,
            unitSystem = units,
            haptics = haptics,
        )
        _activeRoute.value = null
        _isFreeRoam.value = true
        _isRunning.value = true
        _statusSummary.value = "Watch Free-Roam Map active"

        tickCollectorJob?.cancel()
        tickCollectorJob = serviceScope.launch {
            newCoordinator.latestTick.collect { tick ->
                if (tick == null) return@collect
                if (!hasFineLocationPermission()) {
                    _statusSummary.value = "Location permission revoked"
                    stopNavigationAndSelf(clearSavedRoute = false)
                    return@collect
                }
                _currentSpeedKmh.value = tick.speedKmh
                _liveTick.value = tick
            }
        }
    }

    // Restores free-roam cleanly when ending a route from phone, notification, or watch while free-roam is enabled.
    private fun finishActiveNavigation(clearSavedRoute: Boolean) {
        serviceScope.launch {
            val s = runCatching { preferencesRepository.settings.first() }.getOrNull()
            if (s?.watchFreeRoamMap == true && hasFineLocationPermission()) {
                if (clearSavedRoute) activeRouteStore.clear()
                val theme = latestStudio?.themeId?.takeIf { it != ThemeId.UNKNOWN } ?: s.themeId
                updateNotification("Streaming free-roam map to watch...")
                startFreeRoamSession(
                    profile = s.riderProfile,
                    theme = theme,
                    units = s.unitSystem,
                    haptics = s.hapticsEnabled,
                )
            } else {
                stopNavigationAndSelf(clearSavedRoute = clearSavedRoute)
            }
        }
    }

    private suspend fun persistHudStyle(style: WatchHudStyle): Boolean = try {
        preferencesRepository.setHudStyle(style)
        true
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        false
    }

    private suspend fun applyWatchPrefsUpdate(update: WatchPrefsUpdate): Boolean {
        return try {
            preferencesRepository.applyWatchPrefs(
                unitSystem = update.unitSystem,
                hapticsEnabled = update.hapticsEnabled,
                mirrorHazards = update.mirrorHazards,
                watchFreeRoamMap = update.freeRoamMap,
            )
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        }
    }

    // Runs after the coordinator finishes sending CommandAck so teardown never cancels ack delivery.
    private fun afterWatchPrefsAcked(update: WatchPrefsUpdate) {
        if (update.freeRoamMap == false && _isFreeRoam.value) {
            stopNavigationAndSelf(clearSavedRoute = false)
        }
    }

    private fun watchForReroute(
        session: NavigationSessionCoordinator,
        engine: ReplayNavigationEngine,
        initialRoute: NavigationRoute,
        sessionId: String,
    ) = serviceScope.launch {
        val routing = applicationContext.appContainer.routingProvider
        var route = initialRoute
        var offSince = 0L
        var lastAttempt = 0L
        engine.progress.collect { progress ->
            val here = progress.riderLocation
            if (progress.state != SessionState.OFF_ROUTE || here == null) {
                offSince = 0L
                rerouteNote = null
                return@collect
            }
            val now = SystemClock.elapsedRealtime()
            if (offSince == 0L) {
                offSince = now
                rerouteNote = REROUTING
            }
            if (now - offSince < REROUTE_AFTER_MS || (lastAttempt != 0L && now - lastAttempt < REROUTE_COOLDOWN_MS)) return@collect
            lastAttempt = now
            rerouteNote = REROUTING
            _statusSummary.value = REROUTING
            updateNotification(REROUTING)
            // Below walking pace the course is GPS noise, so the router may then start either way.
            val heading = progress.headingDegrees?.takeIf { progress.speedKmh >= HEADING_MIN_SPEED_KMH }
            routing.computeRoute(here, route.geometry.last(), route.destinationLabel, route.riderProfile, heading)
                .onSuccess { fresh ->
                    if (coordinator !== session) return@onSuccess
                    val revision = session.replaceRoute(fresh) ?: return@onSuccess
                    route = fresh
                    offSince = 0L
                    rerouteNote = null
                    _activeRoute.value = fresh
                    activeRouteStore.save(PersistedActiveRoute.from(sessionId, revision, fresh))
                }
                .onFailure { error ->
                    val note = "Off route - reroute failed: ${error.message ?: "no route"}"
                    rerouteNote = note
                    _statusSummary.value = note
                    updateNotification(note)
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
            .setSmallIcon(R.drawable.ic_radr_status)
            .setContentTitle("Radr Navigation")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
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

    // Persists on the app scope because serviceScope is cancelled as the service stops.
    private fun finishRideRecording() {
        val entry = rideRecorder.finish() ?: return
        val container = applicationContext.appContainer
        container.appScope.launch { runCatching { container.rideLog.add(entry) } }
    }

    private fun stopNavigationAndSelf(clearSavedRoute: Boolean) {
        rerouteJob?.cancel()
        rerouteJob = null
        tickCollectorJob?.cancel()
        tickCollectorJob = null
        rerouteNote = null
        _activeRoute.value = null
        coordinator?.shutdown()
        coordinator = null
        finishRideRecording()
        corridorExtractor?.close()
        corridorExtractor = null
        voiceGuidance?.shutdown()
        voiceGuidance = null
        if (clearSavedRoute) {
            activeRouteStore.clear()
        }
        _isRunning.value = false
        _isFreeRoam.value = false
        _currentSpeedKmh.value = 0
        _liveTick.value = null
        _statusSummary.value = "Idle"
        synchronized(wakeLockGuard) {
            wakeLockOwner = null
            wakeLock.onSessionInactive()
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        rerouteJob?.cancel()
        tickCollectorJob?.cancel()
        _activeRoute.value = null
        coordinator?.shutdown()
        coordinator = null
        finishRideRecording()
        corridorExtractor?.close()
        corridorExtractor = null
        voiceGuidance?.shutdown()
        voiceGuidance = null
        synchronized(wakeLockGuard) {
            wakeLockOwner = null
            wakeLock.onSessionInactive()
        }
        _isRunning.value = false
        _isFreeRoam.value = false
        _currentSpeedKmh.value = 0
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START_REPLAY = "com.radr.app.action.START_REPLAY"
        const val ACTION_START_LIVE = "com.radr.app.action.START_LIVE"
        const val ACTION_START_FREE_ROAM = "com.radr.app.action.START_FREE_ROAM"
        const val ACTION_STOP = "com.radr.app.action.STOP"
        const val ACTION_STOP_FREE_ROAM = "com.radr.app.action.STOP_FREE_ROAM"
        const val ACTION_UPDATE_THEME = "com.radr.app.action.UPDATE_THEME"
        const val EXTRA_RIDER_PROFILE = "extra_rider_profile"
        const val EXTRA_THEME_ID = "extra_theme_id"
        const val EXTRA_UNIT_SYSTEM = "extra_unit_system"
        const val EXTRA_HAPTICS_ENABLED = "extra_haptics_enabled"
        const val EXTRA_TTS_ENABLED = "extra_tts_enabled"

        private const val CHANNEL_ID = "radr_navigation"
        private const val NOTIFICATION_ID = 1001
        private const val FREE_ROAM_FIX_INTERVAL_MS = 1_000L
        private const val TAG = "NavigationService"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _isFreeRoam = MutableStateFlow(false)
        val isFreeRoam: StateFlow<Boolean> = _isFreeRoam.asStateFlow()

        private val _statusSummary = MutableStateFlow("Idle")
        val statusSummary: StateFlow<String> = _statusSummary.asStateFlow()

        private val _currentSpeedKmh = MutableStateFlow(0)
        val currentSpeedKmh: StateFlow<Int> = _currentSpeedKmh.asStateFlow()

        private val _liveTick = MutableStateFlow<NavTickPayload?>(null)
        val liveTick: StateFlow<NavTickPayload?> = _liveTick.asStateFlow()

        private val _activeRoute = MutableStateFlow<NavigationRoute?>(null)

        // The line being ridden, including reroutes, so the phone map redraws when the route changes.
        val activeRoute: StateFlow<NavigationRoute?> = _activeRoute.asStateFlow()

        private const val REROUTE_AFTER_MS = 4_000L
        private const val REROUTE_COOLDOWN_MS = 12_000L
        private const val REROUTING = "Off route - rerouting"
        private const val HEADING_MIN_SPEED_KMH = 8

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
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Unable to start NavigationService from current state", e)
                _statusSummary.value = "Open Radr to start navigation"
            }
        }

        fun startFreeRoam(
            context: Context,
            profile: RiderProfile,
            themeId: ThemeId,
            unitSystem: UnitSystem,
            hapticsEnabled: Boolean,
        ): Boolean {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                _statusSummary.value = "Fine location permission required for watch free-roam map"
                return false
            }
            val intent = Intent(context, NavigationService::class.java).apply {
                action = ACTION_START_FREE_ROAM
                putExtra(EXTRA_RIDER_PROFILE, profile.name)
                putExtra(EXTRA_THEME_ID, themeId.name)
                putExtra(EXTRA_UNIT_SYSTEM, unitSystem.name)
                putExtra(EXTRA_HAPTICS_ENABLED, hapticsEnabled)
            }
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
                true
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Unable to start NavigationService for free-roam", e)
                _statusSummary.value = "Open Radr to start watch free-roam map"
                false
            } catch (e: SecurityException) {
                Log.w(TAG, "Missing permission to start NavigationService for free-roam", e)
                _statusSummary.value = "Fine location permission required for watch free-roam map"
                false
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, NavigationService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun stopFreeRoam(context: Context) {
            val intent = Intent(context, NavigationService::class.java).apply {
                action = ACTION_STOP_FREE_ROAM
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
