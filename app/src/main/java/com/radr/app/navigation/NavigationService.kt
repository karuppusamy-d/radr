package com.radr.app.navigation

import android.Manifest
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.radr.app.appContainer
import com.radr.app.data.map.corridor.PmtilesCorridorExtractor
import com.radr.app.data.navigation.ActiveRouteStore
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
import com.radr.app.domain.navigation.RideLeft
import com.radr.app.domain.navigation.RiderSafetyPolicy
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.domain.navigation.after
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

// Foreground service (location type) owning active navigation, route persistence, and Sidecar publishing while locked.
class NavigationService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainScope = serviceScope + Dispatchers.Main.immediate
    private lateinit var activeRouteStore: ActiveRouteStore
    private lateinit var preferencesRepository: RadrPreferencesRepository
    private lateinit var themeStudioRepository: ThemeStudioRepository
    private lateinit var wakeLock: NavigationWakeLockController
    private val wakeLockGuard = Any()
    private var wakeLockOwner: NavigationSessionCoordinator? = null
    // Rides start, change and end on the main thread only.
    private val ride = RideSlot<NavigationSessionCoordinator>(mainScope)
    private var coordinator by ride::current
    private var savedSessionId: String? = null
    private var lastStartId = 0
    private var voiceGuidance: VoiceGuidanceController? = null
    private var corridorExtractor: PmtilesCorridorExtractor? = null
    private var rerouteJob: Job? = null
    private var rerouter: RideRerouter? = null
    private var tickCollectorJob: Job? = null

    private val arrival = ArrivalCountdown(mainScope)
    private lateinit var notifications: RideNotifications
    private val notificationGate = NavNotificationGate()

    // What the ongoing notification last showed, so Mute can redraw it between ticks.
    @Volatile private var shownContent: NavNotificationContent? = null
    @Volatile private var voiceMuted = false

    // Shown instead of the generic off-route text so the next tick does not hide the reroute state.
    @Volatile private var rerouteNote: String? = null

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
        notifications = RideNotifications(applicationContext).also { it.ensureChannels() }
        serviceScope.launch {
            themeStudioRepository.state.collect { studio ->
                latestStudio = studio
                coordinator?.syncTheme(studio.themeId)
                _activeTheme.value = studio.themeId
            }
        }
        serviceScope.launch {
            preferencesRepository.settings.map { it.unitSystem }.distinctUntilChanged().collect { coordinator?.syncUnits(it) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_STOP -> {
                when {
                    // A late tap must not delete the saved route of a ride that is about to start.
                    !_isRunning.value -> stopSelf(startId)
                    _isFreeRoam.value -> stopNavigationAndSelf(clearSavedRoute = false)
                    else -> finishActiveNavigation(coordinator)
                }
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_VOICE, ACTION_NOTIFICATION_DISMISSED -> {
                // A tap can arrive just after the ride ended, and must not bring its notification back.
                if (!_isRunning.value) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (intent.action == ACTION_NOTIFICATION_DISMISSED) {
                    notificationGate.onDismissed()
                    return START_NOT_STICKY
                }
                if (voiceGuidance == null) {
                    // Voice was off in Settings when the ride began, and the rider now wants it for this ride.
                    voiceGuidance = VoiceGuidanceController(applicationContext)
                    voiceMuted = false
                } else {
                    voiceMuted = !voiceMuted
                    if (voiceMuted) voiceGuidance?.silence()
                }
                _voiceOn.value = !voiceMuted
                shownContent?.let { postOngoing(it) }
                return START_NOT_STICKY
            }
            ACTION_SKIP_STOP -> {
                val current = rerouter
                if (current == null) {
                    if (!_isRunning.value) stopSelf(startId)
                } else {
                    mainScope.launch { current.skipStop()?.let(_notices::tryEmit) }
                }
                return START_NOT_STICKY
            }
            ACTION_ADD_STOP -> {
                val current = rerouter
                val stop = intent.stopExtra()
                if (current == null) {
                    if (_isRunning.value) _notices.tryEmit("A replay keeps its own route, so it cannot take a new stop.") else stopSelf(startId)
                } else if (stop != null) {
                    mainScope.launch { _notices.tryEmit(current.addStop(stop)) }
                }
                return START_NOT_STICKY
            }
            ACTION_STOP_FREE_ROAM -> {
                // Stop on the notification has to switch the feature off too, or opening Radr starts it again.
                val container = applicationContext.appContainer
                container.appScope.launch { runCatching { preferencesRepository.setWatchFreeRoamMap(false) } }
                when (watchMapStop(running = _isRunning.value, freeRoam = _isFreeRoam.value)) {
                    WatchMapStop.STOP_MAP -> stopNavigationAndSelf(clearSavedRoute = false)
                    WatchMapStop.KEEP_RIDE -> Unit
                    WatchMapStop.CLOSE_SERVICE -> stopSelf(startId)
                }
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
                    startForegroundNavigation(NavNotificationFormatter.freeRoam())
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

                voiceMuted = false
                // Before the first notification, so it already offers Mute.
                voiceGuidance?.shutdown()
                voiceGuidance = if (ttsEnabled) VoiceGuidanceController(applicationContext) else null
                _voiceOn.value = ttsEnabled
                notificationGate.reset()
                notifications.cancelArrival()
                try {
                    startForegroundNavigation(NavNotificationFormatter.starting())
                } catch (_: SecurityException) {
                    // Permission revoked between UI check and service start (Gate G10).
                    _statusSummary.value = "Location permission revoked"
                    activeRouteStore.clear()
                    stopSelf()
                    return START_NOT_STICKY
                }
                startNavigationSession(route, theme, units, haptics, useLiveGps)
                return START_NOT_STICKY
            }
            ACTION_UPDATE_THEME -> {
                val themeName = intent.getStringExtra(EXTRA_THEME_ID) ?: return START_NOT_STICKY
                val theme = runCatching { ThemeId.valueOf(themeName) }.getOrNull() ?: return START_NOT_STICKY
                coordinator?.updateTheme(theme)
                if (!_isRunning.value) stopSelf(startId)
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
        useLiveGps: Boolean,
    ) {
        tickCollectorJob?.cancel()
        tickCollectorJob = null
        coordinator?.shutdown()
        finishRideRecording()
        arrival.cancel()
        clearLiveState()
        // Only real GPS rides go into the ride log; replays are simulations.
        if (useLiveGps) rideRecorder.start(route.riderProfile, route.destinationLabel)
        val container = applicationContext.appContainer
        val locationProvider = if (useLiveGps) {
            container.liveLocations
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
        val transport = container.sidecarTransport
        corridorExtractor?.close()
        val extractor = PmtilesCorridorExtractor { center -> container.mapCoverage.bestFileFor(center) }
        corridorExtractor = extractor
        lateinit var newCoordinator: NavigationSessionCoordinator
        newCoordinator = NavigationSessionCoordinator(
            engine = engine,
            transport = transport,
            scope = serviceScope,
            onThemeChanged = { updatedTheme ->
                _activeTheme.value = updatedTheme
                serviceScope.launch { themeStudioRepository.selectFromWatch(updatedTheme.name) }
            },
            onStopRequested = { finishActiveNavigation(newCoordinator) },
            onThemeKeyRequested = { key -> serviceScope.launch { if (themeStudioRepository.selectFromWatch(key)) container.statePublisher.resendTheme(key) } },
            themeKeyValidator = { key ->
                latestStudio?.let { ThemeStudioReducer.find(it, key) != null } ?: (ThemeCatalog.builtIn(key) != null)
            },
            onHudStyleChanged = { style -> persistHudStyle(style) },
            onPrefsChanged = ::applyWatchPrefsUpdate,
            onPrefsApplied = { update -> afterWatchPrefsAcked(newCoordinator, update) },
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
        savedSessionId = sid
        activeRouteStore.save(PersistedActiveRoute.from(sid, routeRevision = 1, route = route, useLiveGps = useLiveGps))
        _activeRoute.value = route
        _isFreeRoam.value = false
        _isRunning.value = true
        rerouteJob?.cancel()
        rerouteNote = null
        // Replays follow their own line, so only live rides can leave the route.
        rerouter = if (useLiveGps) rerouterFor(newCoordinator, engine, route, sid) else null
        rerouteJob = rerouter?.let { mainScope.launch { it.follow() } }

        tickCollectorJob?.cancel()
        tickCollectorJob = mainScope.launch {
            newCoordinator.latestTick.collect { tick ->
                // Idle only says that this session is being closed; showing it would wipe the arrival time and flash "Waiting for GPS".
                if (tick == null || tick.state == SessionState.IDLE) return@collect
                if (useLiveGps && !hasFineLocationPermission()) {
                    _statusSummary.value = "Location permission revoked"
                    stopNavigationAndSelf(clearSavedRoute = true)
                    return@collect
                }
                _currentSpeedKmh.value = RiderSafetyPolicy.currentSpeedKmh(tick.speedKmh, newCoordinator.lastFixEpochMs, System.currentTimeMillis())
                val parked = arrival.isRunning
                // Read afresh, because no more ticks come once GPS is lost after arriving.
                val isMoving = {
                    val speed = newCoordinator.latestTick.value?.speedKmh ?: 0
                    RiderSafetyPolicy.isTextEntryLockedOut(RiderSafetyPolicy.currentSpeedKmh(speed, newCoordinator.lastFixEpochMs, System.currentTimeMillis()))
                }
                arrival.onState(tick.state, isMoving) {
                    notifications.postArrival(route.destinationLabel)
                    finishActiveNavigation(newCoordinator)
                }
                _liveTick.value = tick
                val progress = engine.progress.value
                _nextStop.value = if (useLiveGps) progress.remainingStops.firstOrNull()?.label else null
                _rideLeft.value = _rideLeft.value.after(progress)
                val lat = tick.latitude
                val lon = tick.longitude
                // Steps between the bike and the door are not part of the ride.
                if (lat != null && lon != null && !(parked && arrival.isRunning)) rideRecorder.onFix(GeoPoint(lat, lon))
                if (!voiceMuted) voiceGuidance?.onNavTick(tick)
                val summary = when (tick.state) {
                    SessionState.NAVIGATING -> if (tick.distanceToManeuverMeters != null) {
                        "${tick.maneuverType.name} in ${tick.distanceToManeuverMeters}m (${tick.roadName ?: "Route"})"
                    } else {
                        "Waiting for GPS fix (${route.destinationLabel})"
                    }
                    SessionState.OFF_ROUTE -> "Off route - ${rerouteNote ?: LOOKING_FOR_ROUTE}"
                    SessionState.ARRIVED -> "Arrived at ${route.destinationLabel}"
                    SessionState.GPS_UNAVAILABLE -> "GPS lost"
                    else -> "Radr navigation active"
                }
                _statusSummary.value = summary
                val current = _activeRoute.value ?: route
                updateNotification(NavNotificationFormatter.ride(tick, current.totalDistanceMeters, current.destinationLabel, rerouteNote))
            }
        }
    }

    private fun startFreeRoamSession(
        profile: RiderProfile,
        theme: ThemeId,
        units: UnitSystem,
        haptics: Boolean,
    ) {
        tickCollectorJob?.cancel()
        tickCollectorJob = null
        coordinator?.shutdown()
        finishRideRecording()
        arrival.cancel()
        clearLiveState()
        voiceGuidance?.shutdown()
        voiceGuidance = null
        rerouteJob?.cancel()
        rerouteJob = null
        rerouter = null
        rerouteNote = null

        val container = applicationContext.appContainer
        val locationProvider = container.liveLocations
        val idleEngine = ReplayNavigationEngine(locationProvider = locationProvider, scope = serviceScope)
        val transport = container.sidecarTransport
        corridorExtractor?.close()
        val extractor = PmtilesCorridorExtractor { center -> container.mapCoverage.bestFileFor(center) }
        corridorExtractor = extractor

        lateinit var newCoordinator: NavigationSessionCoordinator
        newCoordinator = NavigationSessionCoordinator(
            engine = idleEngine,
            transport = transport,
            scope = serviceScope,
            onThemeChanged = { updatedTheme ->
                _activeTheme.value = updatedTheme
                serviceScope.launch { themeStudioRepository.selectFromWatch(updatedTheme.name) }
            },
            onStopRequested = {
                serviceScope.launch { preferencesRepository.setWatchFreeRoamMap(false) }
                ride.whileCurrent(newCoordinator) { stopNavigationAndSelf(clearSavedRoute = false) }
            },
            onThemeKeyRequested = { key -> serviceScope.launch { if (themeStudioRepository.selectFromWatch(key)) container.statePublisher.resendTheme(key) } },
            themeKeyValidator = { key ->
                latestStudio?.let { ThemeStudioReducer.find(it, key) != null } ?: (ThemeCatalog.builtIn(key) != null)
            },
            onHudStyleChanged = { style -> persistHudStyle(style) },
            onPrefsChanged = ::applyWatchPrefsUpdate,
            onPrefsApplied = { update -> afterWatchPrefsAcked(newCoordinator, update) },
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
        // A ride that just ended leaves its last turn on the shared notification.
        postOngoing(NavNotificationFormatter.freeRoam())
        _statusSummary.value = "Watch Free-Roam Map active"

        tickCollectorJob?.cancel()
        tickCollectorJob = mainScope.launch {
            newCoordinator.latestTick.collect { tick ->
                // Idle only says that this session is being closed; showing it would wipe the arrival time and flash "Waiting for GPS".
                if (tick == null || tick.state == SessionState.IDLE) return@collect
                if (!hasFineLocationPermission()) {
                    _statusSummary.value = "Location permission revoked"
                    stopNavigationAndSelf(clearSavedRoute = false)
                    return@collect
                }
                _currentSpeedKmh.value = RiderSafetyPolicy.currentSpeedKmh(tick.speedKmh, newCoordinator.lastFixEpochMs, System.currentTimeMillis())
                _liveTick.value = tick
            }
        }
    }

    // Restores free-roam cleanly when ending a route from phone, notification, or watch while free-roam is enabled.
    private fun finishActiveNavigation(session: NavigationSessionCoordinator?) = ride.whileCurrent(
        session,
        load = { runCatching { preferencesRepository.settings.first() }.getOrNull() },
    ) { s ->
        if (s?.watchFreeRoamMap == true && hasFineLocationPermission()) {
            activeRouteStore.clearSession(savedSessionId)
            savedSessionId = null
            val theme = latestStudio?.themeId?.takeIf { it != ThemeId.UNKNOWN } ?: s.themeId
            startFreeRoamSession(
                profile = s.riderProfile,
                theme = theme,
                units = s.unitSystem,
                haptics = s.hapticsEnabled,
            )
        } else {
            stopNavigationAndSelf(clearSavedRoute = true)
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
    private fun afterWatchPrefsAcked(session: NavigationSessionCoordinator, update: WatchPrefsUpdate) {
        if (update.freeRoamMap == false && _isFreeRoam.value) {
            ride.whileCurrent(session) { stopNavigationAndSelf(clearSavedRoute = false) }
        }
    }

    private fun rerouterFor(
        session: NavigationSessionCoordinator,
        engine: ReplayNavigationEngine,
        route: NavigationRoute,
        sessionId: String,
    ): RideRerouter {
        return RideRerouter(
            routing = applicationContext.appContainer.routingProvider,
            progress = engine.progress,
            route = route,
            elapsedMs = SystemClock::elapsedRealtime,
            hasArrived = { arrival.isRunning },
            onNote = { note ->
                rerouteNote = note
                if (note != null) _statusSummary.value = "Off route - $note"
            },
            replaceRoute = { fresh ->
                val revision = if (coordinator === session) session.replaceRoute(fresh) else null
                if (revision != null) {
                    _activeRoute.value = fresh
                    activeRouteStore.save(PersistedActiveRoute.from(sessionId, revision, fresh, useLiveGps = true))
                }
                revision != null
            },
        )
    }

    private fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            applicationContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

    private fun startForegroundNavigation(content: NavNotificationContent) {
        shownContent = content
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
        val notification = buildOngoing(content)
        ServiceCompat.startForeground(this, RideNotifications.ONGOING_ID, notification, serviceType)
    }

    private fun updateNotification(content: NavNotificationContent) {
        if (notificationGate.shouldPost(content)) postOngoing(content)
    }

    private fun postOngoing(content: NavNotificationContent) {
        shownContent = content
        notifications.post(buildOngoing(content))
    }

    private fun buildOngoing(content: NavNotificationContent) =
        notifications.ongoing(content, voiceState(), promote = !content.isFreeRoam && notificationGate.mayPromote)

    private fun voiceState(): Boolean? = if (voiceGuidance != null) voiceMuted else null

    // Persists on the app scope because serviceScope is cancelled as the service stops.
    private fun finishRideRecording() {
        val entry = rideRecorder.finish(arrival.arrivedAtEpochMs ?: System.currentTimeMillis()) ?: return
        val container = applicationContext.appContainer
        container.appScope.launch { runCatching { container.rideLog.add(entry) } }
    }

    // Otherwise the next session shows the last turn and speed of this one until its first fix.
    private fun clearLiveState() {
        _currentSpeedKmh.value = 0
        _liveTick.value = null
        _nextStop.value = null
        _rideLeft.value = null
        _passengerUnlocked.value = false
    }

    private fun stopNavigationAndSelf(clearSavedRoute: Boolean) {
        rerouteJob?.cancel()
        rerouteJob = null
        rerouter = null
        tickCollectorJob?.cancel()
        tickCollectorJob = null
        rerouteNote = null
        shownContent = null
        _activeRoute.value = null
        coordinator?.shutdown()
        coordinator = null
        finishRideRecording()
        arrival.cancel()
        corridorExtractor?.close()
        corridorExtractor = null
        voiceGuidance?.shutdown()
        voiceGuidance = null
        if (clearSavedRoute) activeRouteStore.clearSession(savedSessionId)
        savedSessionId = null
        _isRunning.value = false
        _isFreeRoam.value = false
        clearLiveState()
        _statusSummary.value = "Idle"
        synchronized(wakeLockGuard) {
            wakeLockOwner = null
            wakeLock.onSessionInactive()
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        // A start that is already on its way keeps the service alive for the next ride.
        stopSelf(lastStartId)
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
        clearLiveState()
        _statusSummary.value = "Idle"
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START_REPLAY = "com.radr.app.action.START_REPLAY"
        const val ACTION_START_LIVE = "com.radr.app.action.START_LIVE"
        const val ACTION_START_FREE_ROAM = "com.radr.app.action.START_FREE_ROAM"
        const val ACTION_STOP = "com.radr.app.action.STOP"
        const val ACTION_SKIP_STOP = "com.radr.app.action.SKIP_STOP"
        const val ACTION_ADD_STOP = "com.radr.app.action.ADD_STOP"
        const val ACTION_STOP_FREE_ROAM = "com.radr.app.action.STOP_FREE_ROAM"
        const val ACTION_TOGGLE_VOICE = "com.radr.app.action.TOGGLE_VOICE"
        const val ACTION_NOTIFICATION_DISMISSED = "com.radr.app.action.NOTIFICATION_DISMISSED"
        const val ACTION_UPDATE_THEME = "com.radr.app.action.UPDATE_THEME"
        const val EXTRA_RIDER_PROFILE = "extra_rider_profile"
        const val EXTRA_THEME_ID = "extra_theme_id"
        const val EXTRA_UNIT_SYSTEM = "extra_unit_system"
        const val EXTRA_HAPTICS_ENABLED = "extra_haptics_enabled"
        const val EXTRA_TTS_ENABLED = "extra_tts_enabled"

        private const val EXTRA_STOP_LABEL = "extra_stop_label"
        private const val EXTRA_STOP_LATITUDE = "extra_stop_latitude"
        private const val EXTRA_STOP_LONGITUDE = "extra_stop_longitude"

        private fun Intent.stopExtra(): RouteStop? {
            val latitude = getDoubleExtra(EXTRA_STOP_LATITUDE, Double.NaN)
            val longitude = getDoubleExtra(EXTRA_STOP_LONGITUDE, Double.NaN)
            if (latitude.isNaN() || longitude.isNaN()) return null
            return RouteStop(GeoPoint(latitude, longitude), getStringExtra(EXTRA_STOP_LABEL).orEmpty())
        }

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

        private const val LOOKING_FOR_ROUTE = "looking for a new route"

        // The stop the rider can skip, null when there is none left or the ride is a replay.
        private val _nextStop = MutableStateFlow<String?>(null)
        val nextStop: StateFlow<String?> = _nextStop.asStateFlow()

        private val _rideLeft = MutableStateFlow<RideLeft?>(null)
        val rideLeft: StateFlow<RideLeft?> = _rideLeft.asStateFlow()

        private val _voiceOn = MutableStateFlow(false)
        val voiceOn: StateFlow<Boolean> = _voiceOn.asStateFlow()

        private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val notices: SharedFlow<String> = _notices.asSharedFlow()

        private val _activeTheme = MutableStateFlow<ThemeId?>(null)
        val activeTheme: StateFlow<ThemeId?> = _activeTheme.asStateFlow()

        // In-memory only: cleared whenever a ride starts, ends, or drops to free roam.
        private val _passengerUnlocked = MutableStateFlow(false)
        val passengerUnlocked: StateFlow<Boolean> = _passengerUnlocked.asStateFlow()

        fun setPassengerUnlocked(unlocked: Boolean) {
            _passengerUnlocked.value = unlocked && _isRunning.value && !_isFreeRoam.value
        }

        fun startNavigation(
            context: Context,
            route: NavigationRoute,
            themeId: ThemeId,
            unitSystem: UnitSystem,
            hapticsEnabled: Boolean,
            ttsEnabled: Boolean = false,
            useLiveGps: Boolean,
        ) {
            ActiveRouteStore(context).save(PersistedActiveRoute.from(route.routeId, 1, route, useLiveGps = useLiveGps))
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

        fun skipStop(context: Context) {
            context.startService(Intent(context, NavigationService::class.java).apply { action = ACTION_SKIP_STOP })
        }

        fun addStop(context: Context, stop: RouteStop) {
            context.startService(
                Intent(context, NavigationService::class.java).apply {
                    action = ACTION_ADD_STOP
                    putExtra(EXTRA_STOP_LABEL, stop.label)
                    putExtra(EXTRA_STOP_LATITUDE, stop.point.latitude)
                    putExtra(EXTRA_STOP_LONGITUDE, stop.point.longitude)
                },
            )
        }

        fun toggleVoice(context: Context) {
            context.startService(Intent(context, NavigationService::class.java).apply { action = ACTION_TOGGLE_VOICE })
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
