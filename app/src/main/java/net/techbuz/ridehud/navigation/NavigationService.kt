package net.techbuz.ridehud.navigation

import android.Manifest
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
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import net.techbuz.ridehud.R
import net.techbuz.ridehud.appContainer
import net.techbuz.ridehud.data.map.corridor.PmtilesCorridorExtractor
import net.techbuz.ridehud.data.navigation.ActiveRouteStore
import net.techbuz.ridehud.data.navigation.PersistedActiveRoute
import net.techbuz.ridehud.data.navigation.ReplayLocationProvider
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.navigation.SavedGroupWay
import net.techbuz.ridehud.data.ridelog.RideRecorder
import net.techbuz.ridehud.data.settings.PositionRate
import net.techbuz.ridehud.data.settings.RideHudPreferencesRepository
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.data.settings.ThemeStudioReducer
import net.techbuz.ridehud.data.settings.ThemeStudioRepository
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RideLeft
import net.techbuz.ridehud.domain.navigation.RiderSafetyPolicy
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.after
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.i18n.UiText
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

// Foreground service (location type) owning active navigation, route persistence, and Sidecar publishing while locked.
class NavigationService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainScope = serviceScope + Dispatchers.Main.immediate
    private lateinit var activeRouteStore: ActiveRouteStore
    private lateinit var preferencesRepository: RideHudPreferencesRepository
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

    // Without what the group adds, and also while the rider has swiped the notification away.
    @Volatile private var latestContent: NavNotificationContent? = null

    // Shown instead of the generic off-route text so the next tick does not hide the reroute state.
    @Volatile private var rerouteNote: String? = null
    @Volatile private var rerouteNoteText: UiText? = null

    @Volatile
    private var latestStudio: ThemeStudioState? = null

    private val rideRecorder = RideRecorder()

    // Set while the directions are the shared route of a group ride.
    private var groupRouteId: String? = null
    private var groupSender: GroupPositionSender? = null
    private var groupSharingJob: Job? = null
    private var watchRiders: WatchRiderSender? = null
    private var watchRidersJob: Job? = null

    @Volatile
    private var positionRate = PositionRate.DEFAULT

    @Volatile
    private var riderLook = RiderLook.DEFAULT

    private fun localized(): Context = AppLocales.localizedContext(this)

    private fun setStatus(text: UiText) {
        setStatus(this, text)
    }

    private fun emitNotice(text: UiText) {
        _noticesText.tryEmit(text)
        _notices.tryEmit(text.resolve(localized()))
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocales.wrapContext(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        val container = applicationContext.appContainer
        activeRouteStore = ActiveRouteStore(applicationContext)
        preferencesRepository = container.settingsRepository
        themeStudioRepository = container.themeStudioRepository
        wakeLock = NavigationWakeLockController.forContext(applicationContext)
        notifications = RideNotifications(localized()).also { it.ensureChannels() }
        refreshForLocale(this)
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
        serviceScope.launch {
            preferencesRepository.settings.collect {
                positionRate = it.positionRate
                riderLook = it.riderLook
            }
        }
        // API 25-32 does not send onConfigurationChanged to services when the in-app language changes.
        serviceScope.launch {
            AppLocales.overrideTag.drop(1).collect { refreshNotificationForLocale() }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        AppLocales.syncFromSystem(this)
        refreshNotificationForLocale()
    }

    private fun refreshNotificationForLocale() {
        val localizedCtx = localized()
        notifications = RideNotifications(localizedCtx).also { it.ensureChannels() }
        voiceGuidance?.updateLocale(AppLocales.effectiveLocale(localizedCtx))
        refreshForLocale(localizedCtx)
        if (latestContent == null) return
        val latest = _liveTick.value
        val active = _activeRoute.value
        val refreshed = when {
            _isFreeRoam.value -> NavNotificationFormatter.freeRoam(localizedCtx)
            latest != null && active != null -> {
                val note = rerouteNoteText?.resolve(localizedCtx) ?: rerouteNote
                NavNotificationFormatter.ride(localizedCtx, latest, active.totalDistanceMeters, active.destinationLabel, note)
            }
            else -> NavNotificationFormatter.starting(localizedCtx)
        }
        latestContent = refreshed
        // One that the rider has swiped away stays away.
        if (shownContent != null) postOngoing(refreshed)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_STOP -> {
                when {
                    // A late tap must not delete the saved route of a ride that is about to start.
                    !_isRunning.value -> stopSelf(startId)
                    _isFreeRoam.value -> stopNavigationAndSelf(clearSavedRoute = false)
                    else -> endRide(coordinator, leavesGroup = !intent.getBooleanExtra(EXTRA_STAYS_IN_GROUP, false))
                }
                return START_NOT_STICKY
            }
            ACTION_LEAVE_GROUP -> {
                if (_isRunning.value) leaveGroup() else stopSelf(startId)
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
                    shownContent = null
                    return START_NOT_STICKY
                }
                if (voiceGuidance == null) {
                    // Voice was off in Settings when the ride began, and the rider now wants it for this ride.
                    voiceGuidance = VoiceGuidanceController(localized())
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
                    mainScope.launch { current.skipStop()?.let { emitNotice(UiText.literal(it)) } }
                }
                return START_NOT_STICKY
            }
            ACTION_ADD_STOP -> {
                val current = rerouter
                val stop = intent.stopExtra()
                if (current == null) {
                    if (_isRunning.value) emitNotice(UiText.of(R.string.nav_notice_replay_no_stop)) else stopSelf(startId)
                } else if (stop != null) {
                    mainScope.launch { emitNotice(UiText.literal(current.addStop(stop))) }
                }
                return START_NOT_STICKY
            }
            ACTION_STOP_FREE_ROAM -> {
                // Stop on the notification has to switch the feature off too, or opening RideHud starts it again.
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
                    setStatus(UiText.of(R.string.nav_status_perm_required_free_roam))
                    stopSelf()
                    return START_NOT_STICKY
                }
                try {
                    startForegroundNavigation(NavNotificationFormatter.freeRoam(localized()))
                } catch (_: SecurityException) {
                    setStatus(UiText.of(R.string.nav_status_perm_revoked))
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
                    setStatus(UiText.of(R.string.nav_status_perm_required))
                    activeRouteStore.clear()
                    stopSelf()
                    return START_NOT_STICKY
                }

                val route = activeRouteStore.load()?.toNavigationRoute()?.let { saved -> saved.resumedAt(saved.groupRouteId?.takeIf { useLiveGps }?.let(activeRouteStore::loadGroupWay)) }
                    ?: ReplayNavigationEngine.sampleRoute(profile)

                voiceMuted = false
                // Before the first notification, so it already offers Mute.
                voiceGuidance?.shutdown()
                voiceGuidance = if (ttsEnabled) VoiceGuidanceController(localized()) else null
                _voiceOn.value = ttsEnabled
                notificationGate.reset()
                notifications.cancelArrival()
                try {
                    startForegroundNavigation(NavNotificationFormatter.starting(localized()))
                } catch (_: SecurityException) {
                    // Permission revoked between UI check and service start (Gate G10).
                    setStatus(UiText.of(R.string.nav_status_perm_revoked))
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
        val sender = route.groupRouteId?.takeIf { useLiveGps }?.let { id ->
            container.groupDirections.positions?.let { GroupPositionSender(it, id, { container.groupDirections.plan(id) }, SystemClock::elapsedRealtime, ::hasFineLocationPermission) { positionRate.everyMs } }
        }
        val locationProvider = if (useLiveGps) {
            sender?.listenTo(container.liveLocations) ?: container.liveLocations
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
        val ridersOnWatch = route.groupRouteId?.takeIf { sender != null }?.let { id ->
            WatchRiderSender(container.groupDirections.riders(id), { riderLook }, ::hasFineLocationPermission, transport::sendRiders)
        }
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
            onStopRequested = { endRide(newCoordinator) },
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
                newCoordinator.sessionState.value?.let { ridersOnWatch?.send(it.sessionId) }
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
        groupRouteId = route.groupRouteId.takeIf { useLiveGps }?.also(container.groupDirections::onStarted)
        rerouteJob?.cancel()
        rerouteNote = null
        rerouteNoteText = null
        // Replays follow their own line, so only live rides can leave the route.
        rerouter = if (useLiveGps) rerouterFor(newCoordinator, engine, route, sid, sender) else null
        rerouteJob = rerouter?.let { mainScope.launch { it.follow() } }
        groupSender = sender
        groupSharingJob = sender?.let { mainScope.launch { shareWithGroup(it) } }
        watchRiders = ridersOnWatch
        watchRidersJob = ridersOnWatch?.let { serviceScope.launch { it.follow() } }

        tickCollectorJob?.cancel()
        tickCollectorJob = mainScope.launch {
            newCoordinator.latestTick.collect { tick ->
                // Idle only says that this session is being closed; showing it would wipe the arrival time and flash "Waiting for GPS".
                if (tick == null || tick.state == SessionState.IDLE) return@collect
                if (useLiveGps && !hasFineLocationPermission()) {
                    setStatus(UiText.of(R.string.nav_status_perm_revoked))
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
                    endRide(newCoordinator)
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
                val localizedCtx = localized()
                val summaryText = when (tick.state) {
                    SessionState.NAVIGATING -> if (tick.distanceToManeuverMeters != null) {
                        UiText.of(
                            R.string.nav_status_next_turn,
                            UiText.of(RideHudFormat.maneuverResId(tick.maneuverType, tick.maneuverModifier)),
                            UiText.Distance(tick.distanceToManeuverMeters, tick.unitSystem),
                            tick.roadName ?: UiText.of(R.string.nav_status_default_route),
                        )
                    } else {
                        UiText.of(R.string.nav_status_waiting_gps_fix, route.destinationLabel)
                    }
                    SessionState.OFF_ROUTE -> UiText.of(
                        R.string.nav_status_off_route,
                        rerouteNoteText ?: rerouteNote ?: UiText.of(R.string.nav_status_looking_for_route),
                    )
                    SessionState.ARRIVED -> UiText.of(R.string.nav_status_arrived, route.destinationLabel)
                    SessionState.GPS_UNAVAILABLE -> UiText.of(R.string.nav_status_gps_lost)
                    else -> UiText.of(R.string.nav_status_active)
                }
                setStatus(summaryText)
                val current = _activeRoute.value ?: route
                val note = rerouteNoteText?.resolve(localizedCtx) ?: rerouteNote
                updateNotification(NavNotificationFormatter.ride(localizedCtx, tick, current.totalDistanceMeters, current.destinationLabel, note))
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
        rerouteNoteText = null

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
        postOngoing(NavNotificationFormatter.freeRoam(localized()))
        setStatus(UiText.of(R.string.nav_status_free_roam_active))

        tickCollectorJob?.cancel()
        tickCollectorJob = mainScope.launch {
            newCoordinator.latestTick.collect { tick ->
                // Idle only says that this session is being closed; showing it would wipe the arrival time and flash "Waiting for GPS".
                if (tick == null || tick.state == SessionState.IDLE) return@collect
                if (!hasFineLocationPermission()) {
                    setStatus(UiText.of(R.string.nav_status_perm_revoked))
                    stopNavigationAndSelf(clearSavedRoute = false)
                    return@collect
                }
                _currentSpeedKmh.value = RiderSafetyPolicy.currentSpeedKmh(tick.speedKmh, newCoordinator.lastFixEpochMs, System.currentTimeMillis())
                _liveTick.value = tick
            }
        }
    }

    private suspend fun shareWithGroup(sender: GroupPositionSender) = coroutineScope {
        launch { sender.follow() }
        // Between two ticks too, because the notification must never say that nobody is told while they are.
        sender.sharing.dropWhile { it == null }.collect { latestContent?.let(::updateNotification) }
    }

    // First of all, so that no position is sent any more, whatever the rest has to wait for.
    private fun stopSharing() {
        groupSharingJob?.cancel()
        groupSharingJob = null
        groupSender?.stop()
        groupSender = null
        watchRidersJob?.cancel()
        watchRidersJob = null
        watchRiders?.stop(coordinator?.sessionState?.value?.sessionId)
        watchRiders = null
    }

    // At any speed and without a signal. The directions go on.
    private fun leaveGroup() {
        stopSharing()
        groupRouteId?.let(applicationContext.appContainer.groupDirections::onEnded)
        groupRouteId = null
        latestContent?.let(::updateNotification)
    }

    // Arriving and "End ride" on the phone, in the notification or on the watch. Only those two end the rider's part in a group ride.
    // Whoever has arrived has done so, however the directions end after that.
    private fun endRide(session: NavigationSessionCoordinator?, leavesGroup: Boolean = true) {
        ride.whileCurrent(session) {
            val directions = applicationContext.appContainer.groupDirections
            if (arrival.isRunning) groupSender?.arrive()
            stopSharing()
            when {
                arrival.isRunning -> groupRouteId?.let(directions::onArrived)
                leavesGroup -> groupRouteId?.let(directions::onEnded)
            }
            groupRouteId = null
        }
        finishActiveNavigation(session)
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
        sender: GroupPositionSender?,
    ): RideRerouter {
        val container = applicationContext.appContainer
        val group = route.groupRouteId?.let { id ->
            GroupWay(container.routingProvider, { container.groupDirections.plan(id) }, route, activeRouteStore.loadGroupWay(id) ?: SavedGroupWay(id), save = activeRouteStore::saveGroupWay)
        }
        if (group != null) engine.hasRiddenHalf = group::hasRiddenHalf
        sender?.way = group
        return RideRerouter(
            routing = container.routingProvider,
            group = group,
            progress = engine.progress,
            route = route,
            elapsedMs = SystemClock::elapsedRealtime,
            hasArrived = { arrival.isRunning },
            onNote = { note ->
                rerouteNote = note
            },
            replaceRoute = { found ->
                // The way back to the group is still the group's ride.
                val fresh = found.copy(groupRouteId = route.groupRouteId)
                val revision = if (coordinator === session) session.replaceRoute(fresh) else null
                if (revision != null) {
                    _activeRoute.value = fresh
                    activeRouteStore.save(PersistedActiveRoute.from(sessionId, revision, fresh, useLiveGps = true))
                }
                revision != null
            },
            context = applicationContext,
            onNoteText = { noteText ->
                rerouteNoteText = noteText
                if (noteText != null) setStatus(UiText.of(R.string.nav_status_off_route, noteText))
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
        latestContent = content
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
        val notification = buildOngoing(content)
        ServiceCompat.startForeground(this, RideNotifications.ONGOING_ID, notification, serviceType)
    }

    private fun updateNotification(content: NavNotificationContent) {
        latestContent = content
        if (notificationGate.shouldPost(withSharing(content))) postOngoing(content)
    }

    private fun postOngoing(content: NavNotificationContent) {
        shownContent = content
        notifications.post(buildOngoing(content))
    }

    private fun withSharing(content: NavNotificationContent) =
        NavNotificationFormatter.withSharing(localized(), content, groupSender?.sharing?.value, hasArrived = arrival.isRunning)

    private fun buildOngoing(content: NavNotificationContent) =
        notifications.ongoing(withSharing(content), voiceState(), promote = !content.isFreeRoam && notificationGate.mayPromote)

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
        stopSharing()
        groupRouteId = null
    }

    private fun stopNavigationAndSelf(clearSavedRoute: Boolean) {
        rerouteJob?.cancel()
        rerouteJob = null
        rerouter = null
        tickCollectorJob?.cancel()
        tickCollectorJob = null
        rerouteNote = null
        rerouteNoteText = null
        shownContent = null
        latestContent = null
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
        setStatus(UiText.of(R.string.nav_status_idle))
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
        setStatus(UiText.of(R.string.nav_status_idle))
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START_REPLAY = "net.techbuz.ridehud.action.START_REPLAY"
        const val ACTION_START_LIVE = "net.techbuz.ridehud.action.START_LIVE"
        const val ACTION_START_FREE_ROAM = "net.techbuz.ridehud.action.START_FREE_ROAM"
        const val ACTION_STOP = "net.techbuz.ridehud.action.STOP"
        const val ACTION_LEAVE_GROUP = "net.techbuz.ridehud.action.LEAVE_GROUP"
        const val ACTION_SKIP_STOP = "net.techbuz.ridehud.action.SKIP_STOP"
        const val ACTION_ADD_STOP = "net.techbuz.ridehud.action.ADD_STOP"
        const val ACTION_STOP_FREE_ROAM = "net.techbuz.ridehud.action.STOP_FREE_ROAM"
        const val ACTION_TOGGLE_VOICE = "net.techbuz.ridehud.action.TOGGLE_VOICE"
        const val ACTION_NOTIFICATION_DISMISSED = "net.techbuz.ridehud.action.NOTIFICATION_DISMISSED"
        const val ACTION_UPDATE_THEME = "net.techbuz.ridehud.action.UPDATE_THEME"
        const val EXTRA_RIDER_PROFILE = "extra_rider_profile"
        const val EXTRA_THEME_ID = "extra_theme_id"
        const val EXTRA_UNIT_SYSTEM = "extra_unit_system"
        const val EXTRA_HAPTICS_ENABLED = "extra_haptics_enabled"
        const val EXTRA_TTS_ENABLED = "extra_tts_enabled"
        const val EXTRA_STAYS_IN_GROUP = "extra_stays_in_group"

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

        private val _statusSummaryText = MutableStateFlow<UiText>(UiText.of(R.string.nav_status_idle))
        val statusSummaryText: StateFlow<UiText> = _statusSummaryText.asStateFlow()

        private val _statusSummary = MutableStateFlow("Idle")
        val statusSummary: StateFlow<String> = _statusSummary.asStateFlow()

        private fun setStatus(context: Context, text: UiText) {
            _statusSummaryText.value = text
            _statusSummary.value = text.resolve(AppLocales.localizedContext(context))
        }

        fun refreshForLocale(context: Context) {
            _statusSummary.value = _statusSummaryText.value.resolve(AppLocales.localizedContext(context))
        }

        private val _currentSpeedKmh = MutableStateFlow(0)
        val currentSpeedKmh: StateFlow<Int> = _currentSpeedKmh.asStateFlow()

        private val _liveTick = MutableStateFlow<NavTickPayload?>(null)
        val liveTick: StateFlow<NavTickPayload?> = _liveTick.asStateFlow()

        private val _activeRoute = MutableStateFlow<NavigationRoute?>(null)

        // The line being ridden, including reroutes, so the phone map redraws when the route changes.
        val activeRoute: StateFlow<NavigationRoute?> = _activeRoute.asStateFlow()

        // The stop the rider can skip, null when there is none left or the ride is a replay.
        private val _nextStop = MutableStateFlow<String?>(null)
        val nextStop: StateFlow<String?> = _nextStop.asStateFlow()

        private val _rideLeft = MutableStateFlow<RideLeft?>(null)
        val rideLeft: StateFlow<RideLeft?> = _rideLeft.asStateFlow()

        private val _voiceOn = MutableStateFlow(false)
        val voiceOn: StateFlow<Boolean> = _voiceOn.asStateFlow()

        private val _noticesText = MutableSharedFlow<UiText>(extraBufferCapacity = 4)
        val noticesText: SharedFlow<UiText> = _noticesText.asSharedFlow()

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
                setStatus(context, UiText.of(R.string.nav_status_open_ridehud))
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
                setStatus(context, UiText.of(R.string.nav_status_perm_required_free_roam))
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
                setStatus(context, UiText.of(R.string.nav_status_open_ridehud_free_roam))
                false
            } catch (e: SecurityException) {
                Log.w(TAG, "Missing permission to start NavigationService for free-roam", e)
                setStatus(context, UiText.of(R.string.nav_status_perm_required_free_roam))
                false
            }
        }

        // With [staysInGroup] only the directions end, for example to plan another place.
        fun stop(context: Context, staysInGroup: Boolean = false) {
            val intent = Intent(context, NavigationService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_STAYS_IN_GROUP, staysInGroup)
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
