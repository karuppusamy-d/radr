package net.techbuz.ridehud.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import net.techbuz.ridehud.BuildConfig
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.data.trips.request
import net.techbuz.ridehud.data.trips.TripTemplate
import net.techbuz.ridehud.R
import net.techbuz.ridehud.appContainer
import net.techbuz.ridehud.data.account.InvalidSessionException
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.ProFeature
import net.techbuz.ridehud.data.map.CoverageLevel
import net.techbuz.ridehud.data.map.InstalledRegion
import net.techbuz.ridehud.data.map.LineMapGaps
import net.techbuz.ridehud.data.map.MapBounds
import net.techbuz.ridehud.data.map.OfflineMapCoverage
import net.techbuz.ridehud.data.map.OfflineRegionStore
import net.techbuz.ridehud.data.map.catalog.BundledRegionCatalog
import net.techbuz.ridehud.data.map.catalog.RegionCatalog
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.map.catalog.RegionCatalogHttpException
import net.techbuz.ridehud.data.map.download.MapDownloadPrompt
import net.techbuz.ridehud.data.map.download.MapDownloadPromptPolicy
import net.techbuz.ridehud.data.map.download.MapPromptInputs
import net.techbuz.ridehud.data.map.download.RegionDownloadProgress
import net.techbuz.ridehud.data.map.online.NetworkState
import net.techbuz.ridehud.data.gpx.GpxTrip
import net.techbuz.ridehud.data.navigation.ActiveRouteStore
import net.techbuz.ridehud.data.navigation.NearbyPlace
import net.techbuz.ridehud.data.navigation.NearbyPlaces
import net.techbuz.ridehud.data.navigation.NearbyResult
import net.techbuz.ridehud.data.navigation.OnlineSearchException
import net.techbuz.ridehud.data.navigation.PersistedActiveRoute
import net.techbuz.ridehud.data.navigation.aheadOf
import net.techbuz.ridehud.data.settings.AppSeed
import net.techbuz.ridehud.data.settings.AppThemeMode
import net.techbuz.ridehud.data.settings.BasemapSourceType
import net.techbuz.ridehud.data.settings.BatterySaverDelay
import net.techbuz.ridehud.data.settings.BatterySaverLayout
import net.techbuz.ridehud.data.settings.DimMapMotion
import net.techbuz.ridehud.data.settings.PositionRate
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.data.settings.CustomBasemapConfig
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.MapLayerPreset
import net.techbuz.ridehud.data.settings.MapOverlay
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.data.settings.ThemeTarget
import net.techbuz.ridehud.data.share.SharedLocation
import net.techbuz.ridehud.data.share.SharedLocationParser
import net.techbuz.ridehud.domain.navigation.DROPPED_PIN
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.MAX_STOPS
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RiderSafetyPolicy
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.domain.navigation.on
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.i18n.UiText
import net.techbuz.ridehud.map.MapTap
import net.techbuz.ridehud.navigation.AudioTestState
import net.techbuz.ridehud.navigation.HelmetAudioTest
import net.techbuz.ridehud.navigation.NavigationService
import net.techbuz.ridehud.ui.i18n.joinWithAnd
import net.techbuz.ridehud.ui.i18n.labelRes
import net.techbuz.ridehud.ui.upgrade.mayAskForSupport
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SidecarCapabilities
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import okhttp3.Call
import java.io.File
import java.io.IOException

data class SearchState(
    val query: String = "",
    val results: List<SearchResult> = emptyList(),
    val isSearching: Boolean = false,
    val error: String? = null,
    // True while these results cover installed maps only and an online search could add more.
    val canSearchOnline: Boolean = false,
    // The pasted place behind the only result, which can bring its own start.
    val shared: SharedLocation.Place? = null,
)

// What fills the map view right now; regionNames lists the downloaded regions in it.
data class ViewCoverage(
    val level: CoverageLevel,
    val regionNames: List<String>,
    // Zoomed out, OpenFreeMap's highways are drawn over the regions too.
    val showsOnlineRoads: Boolean = false,
)

// The map draws nothing until it has this list. Drawing before the saved settings are known would send a rider with their own basemap to OpenFreeMap.
internal fun regionFilesOnceSettingsLoad(installed: Flow<List<InstalledRegion>?>, loadedSpec: Flow<MapRenderSpec?>): Flow<List<File>?> =
    combine(installed, loadedSpec) { list, spec -> if (spec == null) null else list?.map { it.file } }

// [gaps] is null until the maps along the route have been checked, and [checkedIds] are the regions they were checked with.
internal data class RouteMapCheck(val routeId: String?, val gaps: LineMapGaps? = null, val checkedIds: Set<String> = emptySet())

// Checks the maps along the planned route. A new route or a new download cancels the check that is running, and only a new route takes the last answer down.
@OptIn(ExperimentalCoroutinesApi::class)
internal fun routeMapCheck(
    route: Flow<NavigationRoute?>,
    installed: Flow<List<InstalledRegion>?>,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    isCovered: (GeoPoint) -> Boolean,
): Flow<RouteMapCheck> = route.distinctUntilChanged()
    .transformLatest { planned ->
        emit(RouteMapCheck(planned?.routeId))
        if (planned == null) return@transformLatest
        emitAll(
            installed.filterNotNull().mapLatest { regions ->
                // The block runs inside the collector until it first suspends, and a blocked collector never sees the next list.
                yield()
                val check = currentCoroutineContext()
                val gaps = LineMapGaps.along(planned.geometry) { point ->
                    check.ensureActive()
                    isCovered(point)
                }
                RouteMapCheck(planned.routeId, gaps, regions.mapNotNullTo(HashSet()) { it.regionId })
            },
        )
    }
    .flowOn(dispatcher)

// [routeId] is the planned route the prompt was made for.
data class MapPromptAnswer(val prompt: MapDownloadPrompt = MapDownloadPrompt.Hidden, val routeId: String? = null)

// One after another, so the most useful region gets the last free slot. Leaves out a region that a newer request took over.
// [starting] holds an id once per request, so a request that ends does not hide that another one is still waiting.
internal suspend fun startInOrder(
    entries: List<RegionCatalogEntry>,
    starting: MutableStateFlow<List<String>>,
    start: suspend (RegionCatalogEntry) -> Result<Unit>,
): List<Pair<RegionCatalogEntry, Result<Unit>>> {
    starting.update { ids -> ids + entries.map { it.regionId } }
    return entries.mapNotNull { entry ->
        try {
            entry to start(entry)
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            starting.update { it - entry.regionId }
        }
    }
}

// Which regions the rider chose on the card of which route. A new route asks again.
internal class RouteRegionPicks {
    private val _byRoute = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val byRoute: StateFlow<Map<String, Set<String>>> = _byRoute.asStateFlow()

    fun add(routeId: String, regionIds: List<String>) = _byRoute.update { it + (routeId to it[routeId].orEmpty() + regionIds) }

    fun drop(regionId: String) = _byRoute.update { picks -> picks.mapValues { it.value - regionId } }

    fun on(routeId: String?): Set<String> = _byRoute.value[routeId].orEmpty()
}

internal fun startedMessage(context: Context, results: List<Pair<RegionCatalogEntry, Result<Unit>>>, wifiOnly: Boolean): String {
    val queued = results.filter { it.second.isSuccess }.map { it.first.displayName }
    val hint = if (wifiOnly) context.getString(R.string.vm_queued_wifi_only) else ""
    val problems = results.mapNotNull { (entry, result) ->
        val error = result.exceptionOrNull() ?: return@mapNotNull null
        if (error is RegionCatalogHttpException && error.statusCode == 404) {
            context.getString(R.string.vm_region_unavailable, entry.displayName)
        } else {
            error.message ?: context.getString(R.string.vm_region_start_failed, entry.displayName)
        }
    }
    val started = if (queued.isEmpty()) emptyList() else listOf(context.getString(R.string.vm_queued_region, joinWithAnd(context, queued), hint))
    return (started + problems.distinct()).joinToString("\n")
}

data class WatchLinkStatus(
    val checked: Boolean = false,
    val connected: Boolean = false,
    val nodeName: String? = null,
    // False when only a paired node was found and the RideHud capability has not replicated yet.
    val rideHudConfirmed: Boolean = false,
)

class RideHudAppViewModel(application: Application) : AndroidViewModel(application) {

    private val container = application.appContainer
    private fun localized(): Context = AppLocales.localizedContext(getApplication())
    private val settingsRepo = container.settingsRepository
    private val studioRepo = container.themeStudioRepository
    private val regionStore = container.offlineRegionStore
    private val catalogClient = container.regionCatalogClient
    private val downloadManager = container.regionDownloadManager
    private val activeRouteStore = ActiveRouteStore(application)
    private val geocoder = container.geocoder
    private val locationProvider = container.liveLocations

    private val locationGranted = MutableStateFlow(false)

    // Emits last-known GPS immediately on load and then streams live fixes so the map centers on the rider right away.
    @OptIn(ExperimentalCoroutinesApi::class)
    val currentFix: StateFlow<LocationFix?> = locationGranted
        .flatMapLatest { granted ->
            if (!granted) {
                flowOf(null)
            } else {
                flow<LocationFix?> {
                    runCatching { locationProvider.lastKnownLocation() }.getOrNull()?.let { emit(it) }
                    locationProvider.locationUpdates(IDLE_FIX_INTERVAL_MS).collect { emit(it) }
                }.catch { emit(null) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val settings: StateFlow<RideHudSettings> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, RideHudSettings())
    // False until DataStore has emitted once, so first-run UI (safety notice) never flashes for returning riders.
    val settingsLoaded: StateFlow<Boolean> = settingsRepo.settings.map { true }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    // Null until read, because the default is on and a rider who turned it off must never see the ride above their lock screen.
    val rideOnLockScreen: StateFlow<Boolean?> = settingsRepo.settings.map { it.rideOnLockScreen }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val studio: StateFlow<ThemeStudioState> = studioRepo.state.stateIn(viewModelScope, SharingStarted.Eagerly, ThemeStudioState())

    // Phone map uses its own independent theme tokens and custom basemap configuration. Null until the saved settings are read.
    private val loadedMapSpec: StateFlow<MapRenderSpec?> = combine(settingsRepo.settings, studio) { s, t ->
        MapRenderSpec(
            tokens = t.phoneActiveTokens,
            overlays = s.mapOverlays,
            baseStyle = s.mapBaseStyle,
            camera3d = s.camera3d,
            basemap = s.basemap,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val mapSpec: StateFlow<MapRenderSpec> = loadedMapSpec.filterNotNull().stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        MapRenderSpec(ThemeStudioState().phoneActiveTokens, emptySet(), MapBaseStyle.OLED_STEALTH, true),
    )

    // Null until the first disk read.
    private val installedRegions: StateFlow<List<InstalledRegion>?> = container.installedRegions.regions
    val regions: StateFlow<List<InstalledRegion>> = installedRegions.map { it.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val regionFiles: StateFlow<List<File>?> = regionFilesOnceSettingsLoad(installedRegions, loadedMapSpec)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val mapHttpClient: Call.Factory get() = container.mapHttpClient
    val network: StateFlow<NetworkState> = container.connectivity.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), NetworkState(online = true))
    // Region downloads need a verified account on the download server.
    val canDownloadRegions: StateFlow<Boolean> = container.proxySubject.map { it != null }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    val downloadServerConfigured: Boolean get() = catalogClient.isRemoteConfigured

    private val viewport = MutableStateFlow<Pair<MapBounds, Double>?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val viewCoverage: StateFlow<ViewCoverage?> = combine(viewport, installedRegions) { view, list -> view to list }
        .mapLatest { (view, list) ->
            if (view == null || list == null) return@mapLatest null
            val coverage = container.mapCoverage.coverageOf(view.first, view.second)
            ViewCoverage(
                level = coverage.level,
                regionNames = list.filter { it.file in coverage.files }.map { it.displayName }.distinct(),
                showsOnlineRoads = view.second < OfflineMapCoverage.TRUNK_ROADS_MIN_ZOOM,
            )
        }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val entitlement: StateFlow<EntitlementState> = container.entitlements.state
    private val _regionCatalog = MutableStateFlow(BundledRegionCatalog.catalog)
    val regionCatalog: StateFlow<RegionCatalog> = _regionCatalog.asStateFlow()
    private val _catalogLoading = MutableStateFlow(false)
    val catalogLoading: StateFlow<Boolean> = _catalogLoading.asStateFlow()
    val regionDownloads: StateFlow<Map<String, RegionDownloadProgress>> = downloadManager.downloads
    val wifiOnlyDownloads: StateFlow<Boolean> = downloadManager.wifiOnlyDownloads

    private val hiddenDownloadIds = MutableStateFlow<Set<String>>(emptySet())

    // Asked for, but not in the list of downloads until the server has answered.
    private val startingIds = MutableStateFlow<List<String>>(emptyList())

    private val routePicks = RouteRegionPicks()

    // Coverage only changes over kilometres, so GPS jitter must not reread tiles every second.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val riderCoverage = combine(
        currentFix.map { fix -> fix?.point?.let { GeoPoint(it.latitude.toGrid(), it.longitude.toGrid()) } }.distinctUntilChanged(),
        installedRegions,
    ) { point, list -> point to list }
        .mapLatest { (point, list) -> Triple(point, if (point == null || list == null) null else container.mapCoverage.covers(point), list) }
        .flowOn(Dispatchers.IO)

    // Covers both idle GPS movement and free roam so automatic map prompts never appear while moving.
    internal val riderMoving: StateFlow<Boolean> = combine(currentFix, NavigationService.currentSpeedKmh) { fix, serviceSpeed ->
        RiderSafetyPolicy.isMoving(fix, System.currentTimeMillis()) || RiderSafetyPolicy.isTextEntryLockedOut(serviceSpeed)
    }.distinctUntilChanged().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    // Guests cannot load the server's catalog, so they are offered the regions we are known to build.
    private val offeredRegions = combine(_regionCatalog, canDownloadRegions) { catalog, signedIn ->
        when {
            !catalogClient.isRemoteConfigured -> emptyList()
            catalog !== BundledRegionCatalog.catalog -> catalog.regions
            signedIn -> emptyList()
            else -> BundledRegionCatalog.downloadableRegions
        }
    }

    val isFreeRoamActive: StateFlow<Boolean> = NavigationService.isFreeRoam
    val isNavigating: StateFlow<Boolean> = combine(NavigationService.isRunning, NavigationService.isFreeRoam) { running, freeRoam ->
        running && !freeRoam
    }.stateIn(viewModelScope, SharingStarted.Eagerly, NavigationService.isRunning.value && !NavigationService.isFreeRoam.value)
    val liveTick: StateFlow<NavTickPayload?> = NavigationService.liveTick
    val statusSummary: StateFlow<String> = NavigationService.statusSummary
    val statusSummaryText: StateFlow<UiText> = NavigationService.statusSummaryText
    val isPassengerUnlocked: StateFlow<Boolean> = combine(isNavigating, NavigationService.passengerUnlocked) { navigating, passenger ->
        navigating && passenger
    }.stateIn(viewModelScope, SharingStarted.Eagerly, isNavigating.value && NavigationService.passengerUnlocked.value)
    val isMotionLocked: StateFlow<Boolean> = combine(
        isNavigating,
        NavigationService.currentSpeedKmh,
        settings,
        NavigationService.passengerUnlocked,
    ) { navigating, speed, s, passenger ->
        RiderSafetyPolicy.isRideLocked(navigating, speed, s.motionLockout, passenger)
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        RiderSafetyPolicy.isRideLocked(
            navigating = isNavigating.value,
            currentSpeedKmh = NavigationService.currentSpeedKmh.value,
            lockoutEnabled = settings.value.motionLockout,
            passengerUnlocked = NavigationService.passengerUnlocked.value,
        ),
    )

    fun setPassengerUnlocked(unlocked: Boolean) = NavigationService.setPassengerUnlocked(unlocked)

    private val planner = RoutePreviewPlanner(
        scope = viewModelScope,
        routing = container.routingProvider,
        entitlement = entitlement,
        preferredAvoid = { settings.value.routeAvoid },
        context = AppLocales.localizedContext(application),
        freshOrigin = ::freshOrigin,
    )
    val plan = planner.plan

    // Stays on after the first look, so coming back to the app finds the last answer instead of checking the route again.
    private val routeMaps: StateFlow<RouteMapCheck> = routeMapCheck(
        // A started ride keeps its plan, but nobody chooses a download while riding.
        route = combine(plan, isNavigating) { planned, navigating -> planned.route.takeUnless { navigating } },
        installed = installedRegions,
        isCovered = container.mapCoverage::covers,
    ).stateIn(viewModelScope, SharingStarted.Lazily, RouteMapCheck(null))

    val mapPrompt: StateFlow<MapPromptAnswer> = combine(
        combine(combine(riderCoverage, riderMoving, ::Pair), network, offeredRegions, ::Triple),
        combine(settings, settingsLoaded, entitlement, ::Triple),
        combine(regions, regionDownloads, combine(hiddenDownloadIds, startingIds, routePicks.byRoute, ::Triple), ::Triple),
        routeMaps,
    ) { (riderState, net, offered), (prefs, loaded, access), (installed, _, choices), route ->
        if (!loaded) return@combine MapPromptAnswer()
        val (rider, moving) = riderState
        val (point, covered, coveredBy) = rider
        // Read in the order a region moves through these three, so none slips between them.
        val starting = startingIds.value.toSet()
        val downloads = regionDownloads.value
        val finished = downloadManager.finishedIds.value
        val prompt = MapDownloadPromptPolicy.evaluate(
            MapPromptInputs(
                rider = point,
                // An answer for other regions than the installed ones is out of date.
                riderCovered = covered.takeIf { coveredBy == installed },
                riderMoving = moving,
                usesAutomaticMap = prefs.basemap.sourceType == BasemapSourceType.AUTOMATIC,
                suggestMaps = prefs.suggestMaps,
                snoozedUntilMs = prefs.mapPromptSnoozedUntilMs,
                online = net.online,
                offeredRegions = offered,
                installedBuildDates = installed.mapNotNull { r -> r.regionId?.let { it to r.buildDate.orEmpty() } }.toMap(),
                downloads = downloads,
                hiddenProgressIds = choices.first,
                entitlement = access,
                nowMs = System.currentTimeMillis(),
                routeShown = route.routeId != null,
                routeGaps = route.gaps,
                routeCheckedIds = route.checkedIds,
                startingIds = starting,
                finishedIds = finished,
                routePickedIds = routePicks.on(route.routeId),
            ),
        )
        MapPromptAnswer(prompt, route.routeId)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), MapPromptAnswer())

    private val _search = MutableStateFlow(SearchState())
    val search: StateFlow<SearchState> = _search.asStateFlow()

    private val _recoverable = MutableStateFlow(if (!NavigationService.isRunning.value) activeRouteStore.load() else null)
    val recoverableRoute: StateFlow<PersistedActiveRoute?> = _recoverable.asStateFlow()

    private val _watchLink = MutableStateFlow(WatchLinkStatus())
    val watchLink: StateFlow<WatchLinkStatus> = _watchLink.asStateFlow()

    private val _rideRoute = MutableStateFlow<NavigationRoute?>(null)

    private val _batterySaverRequested = MutableStateFlow(false)
    val batterySaverActive: StateFlow<Boolean> = combine(isNavigating, _batterySaverRequested) { riding, requested ->
        riding && requested
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    // Latches true once a ride reaches moving speed (even while locked) so the first-ride setup popup never interrupts a traffic stop.
    private val _rideHasMoved = MutableStateFlow(false)
    val rideHasMoved: StateFlow<Boolean> = _rideHasMoved.asStateFlow()

    // Reloaded from the service's snapshot when the activity is recreated mid-ride.
    private val startedRoute: Flow<NavigationRoute?> = combine(NavigationService.activeRoute, _rideRoute, isNavigating) { live, cached, running ->
        if (!running) null else live ?: cached ?: activeRouteStore.load()?.toNavigationRoute()
    }.flowOn(Dispatchers.IO)

    // The route being ridden, with only the stops still ahead, as after a reroute.
    val rideRoute: StateFlow<NavigationRoute?> = combine(startedRoute, NavigationService.rideLeft) { ride, left -> ride?.copy(stops = left.on(ride).stops) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _lockedPrompts = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val lockedPrompts: SharedFlow<Unit> = _lockedPrompts.asSharedFlow()

    private fun notifyLocked() {
        if (isMotionLocked.value) _lockedPrompts.tryEmit(Unit)
    }

    // For screens without the unlock card of Explore. Says why nothing happened.
    fun mayUseControls(): Boolean {
        if (isMotionLocked.value) notify(localized().getString(R.string.ride_locked_while_riding))
        return !isMotionLocked.value
    }

    private var searchJob: Job? = null

    // The text already sent online, so pressing Search twice does not use up a second request.
    private var onlineQuery: String? = null

    init {
        rememberWatchTheme()
        viewModelScope.launch { NavigationService.noticesText.collect { notify(it.resolve(localized())) } }
        // Clear any manual or idle Battery Saver state as soon as a ride stops so the next ride starts normally.
        viewModelScope.launch {
            combine(isNavigating, NavigationService.currentSpeedKmh) { riding, speed -> riding to speed }
                .collect { (riding, speed) ->
                    if (!riding) {
                        _batterySaverRequested.value = false
                        _rideHasMoved.value = false
                    } else if (RiderSafetyPolicy.isTextEntryLockedOut(speed)) {
                        _rideHasMoved.value = true
                    }
                }
        }
        // The catalog needs an account, so it is worth asking again as soon as the rider signs in.
        viewModelScope.launch { container.proxySubject.collect { refreshCatalog() } }
        viewModelScope.launch {
            downloadManager.completedRegionIds.collect { regionId ->
                hiddenDownloadIds.update { it - regionId }
                val installed = container.reloadInstalledRegions().firstOrNull { it.regionId == regionId }
                if (installed != null) notify(localized().getString(R.string.vm_region_ready_offline, installed.displayName))
            }
        }
    }

    fun notify(message: String) {
        _messages.tryEmit(message)
    }

    private val openPlace = OpenPlace(viewModelScope, { geocoder.locate(it) }) { result, failure ->
        notify(localized().getString(R.string.vm_could_not_open_place, result.title, onlineProblem(failure)))
    }
    val place: StateFlow<SelectedPlace?> = openPlace.shown

    private val _nearby = MutableStateFlow<NearbyState?>(null)
    val nearby: StateFlow<NearbyState?> = _nearby.asStateFlow()
    private var nearbyJob: Job? = null

    // The next search result becomes a stop straight away instead of opening its sheet.
    private val _choosingStop = MutableStateFlow(false)
    val choosingStop: StateFlow<Boolean> = _choosingStop.asStateFlow()

    // Routes planned by the Start button, which ride off as soon as they are ready.
    private val _readyToStart = MutableSharedFlow<NavigationRoute>(extraBufferCapacity = 1)
    val readyToStart: SharedFlow<NavigationRoute> = _readyToStart.asSharedFlow()

    val tripChanges: SharedFlow<String> = planner.tripChanges
    val tripChangesText: SharedFlow<UiText> = planner.tripChangesText
    val canUndoTrip: Boolean get() = planner.canUndo

    fun undoTrip() = if (plan.value.isAddingStop) notify(localized().getString(R.string.vm_still_adding_stop)) else planner.undo()

    private val _supportPrompt = MutableStateFlow(false)
    val supportPrompt: StateFlow<Boolean> = _supportPrompt.asStateFlow()

    // Only in memory, so a rider who closes the popup without an answer has peace until they open the app again.
    private var askedForSupport = false

    // Called by the free features only once the rider has what they asked for.
    fun offerSupport() {
        if (!mayAskForSupport(entitlement.value, settings.value, settingsLoaded.value, isNavigating.value, askedForSupport)) return
        askedForSupport = true
        _supportPrompt.value = true
    }

    fun closeSupportPrompt() {
        _supportPrompt.value = false
    }

    fun continueFree() {
        closeSupportPrompt()
        launch { settingsRepo.setSupportPromptAnswered() }
    }

    // Counts how often the rider set off, whatever the lockout setting says.
    private var setOffs = 0

    // Below everything it uses: with a ride already moving, it runs at once.
    init {
        // Here and not on the screen, which stops watching while the phone is locked or shows another app.
        viewModelScope.launch {
            NavigationService.currentSpeedKmh.map(RiderSafetyPolicy::isTextEntryLockedOut).distinctUntilChanged().collect { if (it) setOffs += 1 }
        }
        viewModelScope.launch {
            isMotionLocked.collect { if (it) clearForRiding() }
        }
        viewModelScope.launch {
            isNavigating.collect { if (it) closeSupportPrompt() }
        }
    }

    // A rider who sets off needs the next turn and the ride bar back, not the place they were reading about. A stop they just added still arrives.
    private fun clearForRiding() {
        openPlace.hide()
        closeNearby()
        _choosingStop.value = false
    }

    fun planRouteTo(point: GeoPoint, label: String? = null, startNow: Boolean = false) {
        if (isMotionLocked.value) {
            notifyLocked()
            return
        }
        closeSheets()
        if (isNavigating.value) return replaceRide(point, label, setOffs)
        planner.planRoute(point, label, settings.value.riderProfile, onResult = { startWhenReady(it, startNow) })
    }

    // The ride ends only once the new route is there, so a rider without a signal keeps the one they have. [tappedAt] is what [setOffs] was when they asked.
    private fun replaceRide(point: GeoPoint, label: String?, tappedAt: Int) {
        val ctx = localized()
        val place = label ?: ctx.getString(R.string.vm_new_place)
        // Losing the next turn while moving is worse than asking again at the next halt.
        if (setOffs != tappedAt) return notify(ctx.getString(R.string.vm_kept_ride))
        notify(ctx.getString(R.string.vm_finding_route_keep_ride, place))
        planner.planRoute(point, label, settings.value.riderProfile, onResult = { found ->
            when {
                !isNavigating.value -> Unit
                found.isFailure -> keepRide(ctx.getString(R.string.vm_no_route_keep_ride, place))
                setOffs != tappedAt -> keepRide(ctx.getString(R.string.vm_kept_ride))
                else -> stopRide()
            }
        })
    }

    private fun keepRide(reason: String) {
        planner.clear()
        notify(reason)
    }

    private fun startWhenReady(route: Result<NavigationRoute>, startNow: Boolean) {
        if (startNow) route.onSuccess(_readyToStart::tryEmit)
    }

    private fun closeSheets() {
        openPlace.show(null)
        closeNearby()
        _choosingStop.value = false
        clearSearch()
    }

    fun openPlace(selected: SelectedPlace) {
        if (isMotionLocked.value) {
            notifyLocked()
            return
        }
        if (!selected.fromSearch) leaveSearch()
        openPlace.show(selected)
        val point = selected.point ?: return
        if (selected.area != null || selected.type == AREA_TYPE) return
        launch {
            val area = container.placeAreas(point)
            openPlace.update { if (it.point == point && area != null && it.name != area && area !in it.detail) it.copy(area = area) else it }
        }
    }

    fun onMapTap(tap: MapTap, saved: List<RouteStop>) {
        val opened = tap.toSelectedPlace(localized(), tripPlaces(), saved, _nearby.value?.results.orEmpty())
        if (opened != null) return openPlace(opened)
        leaveSearch()
        closePlace()
    }

    // Later the results would fill a new search with old words. They stay for Back, and for a rider who had to set off, because an online search costs a request.
    private fun leaveSearch() {
        if (place.value?.fromSearch == true) clearSearch()
    }

    fun onMapLongPress(tap: MapTap) = openPlace(tap.toDroppedPin(localized()))

    // Stops then destination, of the ride if there is one.
    private fun tripPlaces(): List<RouteStop> {
        val ride = rideRoute.value
        if (ride != null) return ride.stops + listOfNotNull(ride.geometry.lastOrNull()?.let { RouteStop(it, ride.destinationLabel) })
        val trip = plan.value
        return trip.stops + listOfNotNull(trip.destination?.let { RouteStop(it, trip.label.orEmpty()) })
    }

    fun closePlace() = openPlace.close()

    fun withLocatedPlace(use: (SelectedPlace) -> Unit) = openPlace.withPosition(use = use)

    fun directionsToPlace(startNow: Boolean) = withLocatedPlace { planRouteTo(it.point!!, it.name, startNow) }

    fun addPlaceAsStop() = openPlace.withPosition(runsAfterHide = true) { selected ->
        closeSheets()
        addStop(RouteStop(selected.point!!, selected.name))
    }

    fun goToPlaceInstead() {
        val tappedAt = setOffs
        withLocatedPlace { selected ->
            closeSheets()
            if (isNavigating.value) replaceRide(selected.point!!, selected.name, tappedAt) else planner.goInstead(selected.point!!, selected.name)
        }
    }

    // Tells the rider when the trip already has the place.
    private fun isRepeated(stop: RouteStop): Boolean {
        val trip = tripPlaces()
        val repeated = tripRole(SelectedPlace(stop.label, stop.point), trip.dropLast(1), trip.lastOrNull()) != TripRole.None
        if (repeated) notify(localized().getString(R.string.nav_notice_already_on_trip, stop.label))
        return repeated
    }

    private fun addStop(stop: RouteStop) {
        when {
            isRepeated(stop) -> Unit
            isNavigating.value -> NavigationService.addStop(getApplication(), stop)
            plan.value.isAddingStop -> notify(localized().getString(R.string.vm_still_adding_stop))
            else -> planner.addStop(stop.label) { stop.point }
        }
    }

    fun chooseStop(choosing: Boolean) {
        _choosingStop.value = choosing
    }

    fun removeStop(index: Int) {
        closePlace()
        planner.removeStop(index)
    }

    fun editTrip(places: List<RouteStop>) = planner.editTrip(places)

    fun setRouteAvoid(avoid: RouteAvoid) {
        launch { settingsRepo.setRouteAvoid(avoid) }
        planner.changeAvoid(avoid)
    }

    private val helmetAudioTest = HelmetAudioTest(viewModelScope)
    val audioTest: StateFlow<AudioTestState> = helmetAudioTest.state

    // The voice of a ride and the sample must never speak over each other.
    fun testHelmetAudio(play: Boolean) {
        val moving = RiderSafetyPolicy.isMoving(currentFix.value, System.currentTimeMillis()) ||
            RiderSafetyPolicy.isTextEntryLockedOut(NavigationService.currentSpeedKmh.value)
        when {
            !play -> helmetAudioTest.stop()
            isNavigating.value || moving -> notify(localized().getString(R.string.settings_audio_test_parked_only))
            else -> helmetAudioTest.play(localized(), settings.value.unitSystem)
        }
    }

    val voiceOn: StateFlow<Boolean> = NavigationService.voiceOn

    fun toggleVoice() = NavigationService.toggleVoice(getApplication())

    val nextStop: StateFlow<String?> = NavigationService.nextStop

    fun skipStop() = NavigationService.skipStop(getApplication())

    val incomingLocation: StateFlow<SharedLocation?> = container.incomingLocation.asStateFlow()

    fun consumeIncomingLocation() {
        container.incomingLocation.value = null
    }

    fun planFromHere() = planner.planFromHere()

    // Debug builds with their own map key go online without the monthly limit.
    suspend fun routeUsesTrial(): Boolean =
        BuildConfig.STADIA_MAPS_API_KEY.isBlank() && !entitlement.value.hasAccess(ProFeature.ONLINE_STADIA_ROUTING) &&
            withContext(Dispatchers.IO) { container.onlineTrial.hasRequestsLeft() }

    fun planShared(place: SharedLocation.Place) {
        closeSheets()
        val stops = place.stops.map { RouteStop(it.point, it.title()) }
        planner.planRoute(place.destination.point, place.destination.label, settings.value.riderProfile, start = place.start, stops = stops.take(MAX_STOPS))
        leftOutStops(localized(), place)?.let(::notify)
    }

    fun planGpx(trip: GpxTrip) {
        closeSheets()
        planner.planRoute(trip.destination.point, trip.destination.label, settings.value.riderProfile, stops = trip.stops, skipFirstStopIfNear = true)
    }

    // Plans the trip again and says what could not be kept. False leaves the rider where they are.
    fun openTemplate(template: TripTemplate): Boolean {
        if (!mayUseControls()) return false
        val ctx = localized()
        if (isNavigating.value) {
            notify(ctx.getString(R.string.template_end_ride))
            return false
        }
        closeSheets()
        val trip = template.request(entitlement.value, settings.value.riderProfile) { SharedPoint(it).title() }
        planner.planTemplate(trip)
        when {
            trip.hasUnknownOption -> notify(ctx.getString(R.string.template_option_unknown))
            trip.unavailableStyle != null -> notify(ctx.getString(R.string.template_style_unavailable, ctx.getString(trip.unavailableStyle.labelRes()), ctx.getString(trip.style.labelRes())))
        }
        return true
    }

    fun openSearchResult(result: SearchResult) {
        if (isMotionLocked.value) {
            notifyLocked()
            return
        }
        if (_choosingStop.value) {
            _choosingStop.value = false
            if (isNavigating.value || result.point != null) {
                launch { locateForStop(result)?.let { addStop(RouteStop(it, result.title)) } }
            } else {
                planner.addStop(result.title) { locateForStop(result)?.takeUnless { isRepeated(RouteStop(it, result.title)) } }
            }
            return
        }
        _search.value.shared?.let { shared ->
            closeSheets()
            if (isNavigating.value) stopRide()
            return planShared(shared)
        }
        openPlace(result.toSelectedPlace(fromSearch = true))
    }

    // For the stop editor, which plans nothing until the rider taps Done.
    private val editorLookup = EditorStopLookup(viewModelScope, ::locateForStop)
    val editorStop: StateFlow<EditorStop?> = editorLookup.stop

    fun findStop(result: SearchResult) = editorLookup.find(result)

    fun clearEditorStop() {
        // A lookup that is called off never gets to clear the search it came from.
        if (editorStop.value is EditorStop.Finding) clearSearch()
        editorLookup.clear()
    }

    fun openSaved(point: GeoPoint, label: String) {
        if (isMotionLocked.value) {
            notifyLocked()
            return
        }
        if (_choosingStop.value) {
            _choosingStop.value = false
            addStop(RouteStop(point, label))
        } else {
            openPlace(SelectedPlace(label, point))
        }
    }

    private suspend fun locateForStop(result: SearchResult): GeoPoint? {
        val shown = _search.value
        return geocoder.locate(result)
            // Cleared only now, so a rider whose lookup fails can tap the same result without paying for another search.
            .onSuccess { if (_search.value == shown) clearSearch() }
            .onFailure { notify(localized().getString(R.string.vm_could_not_add_stop, result.title, onlineProblem(it))) }
            .getOrNull()
    }

    fun setRideStyle(style: RideStyle) = planner.changeStyle(style)

    fun onLocationPermission(granted: Boolean) {
        locationGranted.value = granted
        if (granted) reconcileFreeRoam()
    }

    // Reconciles the persisted free-roam toggle with the live service once the phone is visible and location is granted.
    private fun reconcileFreeRoam() {
        val s = settings.value
        if (!s.watchFreeRoamMap || !locationGranted.value || NavigationService.isRunning.value) return
        NavigationService.startFreeRoam(
            context = getApplication(),
            profile = s.riderProfile,
            themeId = studio.value.themeId,
            unitSystem = s.unitSystem,
            hapticsEnabled = s.hapticsEnabled,
        )
    }

    private suspend fun freshOrigin(): GeoPoint? = freshFix()?.point

    private suspend fun freshFix(): LocationFix? {
        val live = currentFix.value
        if (live != null && System.currentTimeMillis() - live.timestampEpochMs <= FRESH_FIX_MAX_AGE_MS) return live
        if (!locationGranted.value) return null
        return runCatching { locationProvider.currentLocation() }.getOrNull()
    }

    fun clearPlan() = planner.clear()

    // Set while the rider looks at a trip they reversed, so the support popup waits until they are done with it.
    private var reversedTrip = false

    fun reverseTrip() {
        if (isMotionLocked.value) return notifyLocked()
        closePlace()
        planner.reverse(localized().getString(R.string.trip_reverse_start_label)) { reversedTrip = true }
    }

    fun closeTrip() {
        planner.clear()
        askAfterReversing()
    }

    private fun askAfterReversing() {
        if (reversedTrip) offerSupport()
        reversedTrip = false
    }

    // Back from a new route returns to the place it was planned to, so a rider can pick something else to do with it.
    fun leaveDirections() {
        val trip = plan.value
        planner.clear()
        askAfterReversing()
        val end = trip.destination
        if (end != null && trip.stops.isEmpty() && trip.start == null) {
            openPlace(SelectedPlace(trip.label ?: localized().getString(R.string.place_dropped_pin), end))
        }
    }

    fun setRiderProfile(profile: RiderProfile) {
        launch { settingsRepo.setRiderProfile(profile) }
        planner.changeProfile(profile)
    }

    // Runs on every typing pause, so it only looks in installed maps.
    fun search(query: String) = startSearch(query) { text, words ->
        delay(SEARCH_DEBOUNCE_MS)
        searchState(text, geocoder.search(words, searchFocus())).copy(canSearchOnline = geocoder.hasOnline)
    }

    // Runs only when the rider asks for it, because each request counts toward the monthly allowance.
    fun searchOnline(query: String) {
        if (!geocoder.hasOnline || query.trim() == onlineQuery) return
        startSearch(query) { text, words ->
            onlineQuery = text
            val answer = geocoder.searchOnline(words, searchFocus())
            if (answer.failure != null) onlineQuery = null
            val state = searchState(text, answer.places).copy(canSearchOnline = answer.failure != null)
            answer.failure?.let { state.copy(error = localized().getString(R.string.vm_search_online_fallback, onlineProblem(it))) } ?: state
        }
    }

    // With a route open, what is near the road ahead matters more than what is near the rider.
    fun openNearby(kind: NearbyPlace) {
        nearbyJob?.cancel()
        val ride = rideRoute.value
        val line = ride?.let { aheadOf(it.geometry, NavigationService.rideLeft.value.on(it).meters) } ?: plan.value.route?.geometry
        val along = line != null && line.size >= 2
        closePlace()
        if (isMotionLocked.value) {
            _nearby.value = null
            notifyLocked()
            return
        }
        _nearby.value = NearbyState(kind, along)
        nearbyJob = viewModelScope.launch {
            val found = if (along) {
                container.nearbyPlaces.findAlong(kind, line.orEmpty())
            } else {
                // Distances from an old location look current, so get a new fix first when the last one is stale.
                container.nearbyPlaces.find(kind, locate = ::freshFix).map { places -> places.map { NearbyResult(it) } }
            }
            _nearby.value = found.fold(
                onSuccess = { NearbyState(kind, along, isSearching = false, results = it) },
                onFailure = { NearbyState(kind, along, isSearching = false, error = it.message) },
            )
        }
    }

    fun closeNearby() {
        nearbyJob?.cancel()
        _nearby.value = null
    }

    private fun startSearch(query: String, find: suspend (text: String, words: String) -> SearchState) {
        val trimmed = query.trim()
        searchJob?.cancel()
        onlineQuery = null
        if (isMotionLocked.value) {
            notifyLocked()
            return
        }
        if (trimmed.length < 2) {
            _search.value = SearchState(query = trimmed)
            return
        }
        // Pasted coordinates and map links need no lookup, and must not use up an online search.
        val pasted = SharedLocationParser.parse(trimmed)
        pastedResult(localized(), trimmed, pasted)?.let {
            _search.value = it
            return
        }
        val words = searchWords(trimmed, pasted)
        _search.value = _search.value.copy(query = trimmed, isSearching = true, error = null, shared = null)
        searchJob = viewModelScope.launch { _search.value = find(trimmed, words) }
    }

    private fun searchState(query: String, places: Result<List<SearchResult>>) = places.fold(
        onSuccess = { SearchState(query = query, results = it) },
        onFailure = {
            val ctx = localized()
            SearchState(query = query, error = ctx.getString(R.string.vm_search_failed, it.message ?: ctx.getString(R.string.vm_offline)))
        },
    )

    private suspend fun searchFocus(): GeoPoint? =
        currentFix.value?.point ?: runCatching { locationProvider.lastKnownLocation()?.point }.getOrNull()

    private fun onlineProblem(failure: Throwable): String = when (failure) {
        is OnlineSearchException, is InvalidSessionException -> failure.message.orEmpty()
        else -> localized().getString(R.string.vm_online_search_unavailable)
    }

    fun clearSearch() {
        searchJob?.cancel()
        onlineQuery = null
        _search.value = SearchState()
    }

    fun replanIfUnavailable(route: NavigationRoute): Boolean {
        // The leader's subscription covers the style of a shared route, and another route would not be the group's.
        if (route.groupRouteId != null) return false
        val needsNewPlan = planner.replanIfUnavailable(route) {
            if (_recoverable.value?.routeId == route.routeId) discardRecovered()
        }
        if (needsNewPlan) {
            val ctx = localized()
            notify(ctx.getString(if (route.geometry.isEmpty()) R.string.vm_select_destination else R.string.vm_style_unavailable_balanced))
        }
        return needsNewPlan
    }

    // A ride started away from its first point is off route at once, so a shared start is compared with the rider first.
    fun startRide(route: NavigationRoute, useLiveGps: Boolean) {
        if (replanIfUnavailable(route)) return
        val start = plan.value.takeIf { it.route == route }?.start?.point
        if (!useLiveGps || start == null) return launchRide(route, useLiveGps)
        launch {
            val step = sharedStartStep(start, freshFix(), System.currentTimeMillis())
            if (plan.value.route != route) return@launch
            when (step) {
                SharedStartStep.START -> launchRide(route, useLiveGps)
                SharedStartStep.WAIT_FOR_GPS -> notify(localized().getString(R.string.vm_waiting_for_position))
                SharedStartStep.PLAN_FROM_HERE -> {
                    planFromHere()
                    notify(localized().getString(R.string.vm_started_from_here))
                }
            }
        }
    }

    private fun launchRide(route: NavigationRoute, useLiveGps: Boolean) {
        val s = settings.value
        helmetAudioTest.stop()
        _recoverable.value = null
        _rideRoute.value = route
        closeSheets()
        reversedTrip = false
        clearPlan()
        NavigationService.startNavigation(
            context = getApplication(),
            route = route,
            themeId = studio.value.themeId,
            unitSystem = s.unitSystem,
            hapticsEnabled = s.hapticsEnabled,
            ttsEnabled = s.ttsEnabled,
            useLiveGps = useLiveGps,
        )
    }

    // To plan something else. NavigationService handles restoring free-roam automatically when watchFreeRoamMap is enabled.
    fun stopRide() = NavigationService.stop(getApplication(), staysInGroup = true)

    // The rider's own "End ride", which also takes them out of a group ride.
    fun endRide() = NavigationService.stop(getApplication())

    fun setWatchFreeRoamMap(enabled: Boolean) {
        launch {
            settingsRepo.setWatchFreeRoamMap(enabled)
            if (enabled) {
                if (!isNavigating.value && locationGranted.value) {
                    val s = settings.value
                    val started = NavigationService.startFreeRoam(
                        context = getApplication(),
                        profile = s.riderProfile,
                        themeId = studio.value.themeId,
                        unitSystem = s.unitSystem,
                        hapticsEnabled = s.hapticsEnabled,
                    )
                    if (!started) {
                        notify(localized().getString(R.string.vm_free_roam_start_failed))
                    }
                } else if (!locationGranted.value) {
                    notify(localized().getString(R.string.vm_free_roam_permission))
                }
            } else if (NavigationService.isFreeRoam.value) {
                NavigationService.stopFreeRoam(getApplication())
            }
        }
    }

    fun setDeveloperReplayEnabled(enabled: Boolean) = launch {
        settingsRepo.setDeveloperReplayEnabled(enabled)
        notify(localized().getString(if (enabled) R.string.vm_replay_enabled else R.string.vm_replay_hidden))
    }

    fun unlockStudioHonor() = launch {
        settingsRepo.setStudioHonorUnlocked(true)
    }

    fun setBasemap(config: CustomBasemapConfig) = launch {
        settingsRepo.setBasemap(config)
        val ctx = localized()
        notify(ctx.getString(R.string.vm_basemap_set, config.sourceType.displayTitle(ctx)))
    }

    fun importCustomBasemapPmtiles(uri: Uri) {
        notify(localized().getString(R.string.vm_importing_custom_pmtiles))
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { regionStore.importFromUri(getApplication(), uri) }
            result.onSuccess { imported ->
                container.reloadInstalledRegions()
                settingsRepo.setBasemap(
                    settings.value.basemap.copy(
                        sourceType = BasemapSourceType.CUSTOM_PMTILES,
                        customPmtilesPath = imported.file.absolutePath,
                    ),
                )
                notify(localized().getString(R.string.vm_using_custom_pmtiles, imported.fileName))
            }.onFailure { err ->
                val ctx = localized()
                notify(ctx.getString(R.string.vm_import_failed, err.message ?: ctx.getString(R.string.vm_invalid_file)))
            }
        }
    }

    fun discardRecovered() {
        activeRouteStore.clear()
        _recoverable.value = null
    }

    fun acceptSafetyNotice() = launch { settingsRepo.setSafetyNoticeAccepted(true) }
    fun markLocationPermissionPrompted() = launch { settingsRepo.setLocationPermissionPrompted(true) }
    fun markNotificationPermissionPrompted() = launch { settingsRepo.setNotificationPermissionPrompted(true) }
    fun setThemeMode(mode: AppThemeMode, systemDark: Boolean) = launch {
        settingsRepo.setThemeMode(mode)
        studioRepo.syncPhoneAtlasWithDarkMode(mode.isDark(systemDark))
    }
    fun syncResolvedDarkTheme(isDark: Boolean) = launch {
        studioRepo.syncPhoneAtlasWithDarkMode(isDark)
    }
    fun setDarkTheme(dark: Boolean) = launch {
        settingsRepo.setDarkTheme(dark)
        studioRepo.syncPhoneAtlasWithDarkMode(dark)
    }
    fun setSeed(seed: AppSeed) = launch { settingsRepo.setSeed(seed) }
    fun setUnitSystem(units: UnitSystem) = launch { settingsRepo.setUnitSystem(units) }
    fun setHaptics(enabled: Boolean) = launch { settingsRepo.setHapticsEnabled(enabled) }
    fun setTts(enabled: Boolean) = launch { settingsRepo.setTtsEnabled(enabled) }
    fun setKeepScreenOn(enabled: Boolean) = launch { settingsRepo.setKeepScreenOn(enabled) }
    fun setRideOnLockScreen(enabled: Boolean) = launch { settingsRepo.setRideOnLockScreen(enabled) }
    fun setBatterySaverDelay(delay: BatterySaverDelay) = launch { settingsRepo.setBatterySaverDelay(delay) }
    fun setBatterySaverLayout(layout: BatterySaverLayout) = launch { settingsRepo.setBatterySaverLayout(layout) }
    fun setDimMapMotion(motion: DimMapMotion) = launch { settingsRepo.setDimMapMotion(motion) }

    fun setPositionRate(rate: PositionRate) = launch { settingsRepo.setPositionRate(rate) }

    fun setRiderLook(look: RiderLook) = launch { settingsRepo.setRiderLook(look) }
    fun completeBatterySaverPrompt(delay: BatterySaverDelay, layout: BatterySaverLayout) = launch {
        settingsRepo.completeBatterySaverPrompt(delay, layout)
    }
    fun enterBatterySaver() {
        if (isNavigating.value) _batterySaverRequested.value = true
    }
    fun exitBatterySaver() {
        _batterySaverRequested.value = false
    }
    fun setHudStyle(style: WatchHudStyle) = launch { settingsRepo.setHudStyle(style) }
    // One 3D switch drives both the phone camera and the watch chase camera, as in the prototype.
    fun setCamera3d(enabled: Boolean) = launch {
        settingsRepo.setCamera3d(enabled)
        if (settings.value.hudStyle != WatchHudStyle.TURN_ONLY) {
            settingsRepo.setHudStyle(if (enabled) WatchHudStyle.CHASE_RADAR_3D else WatchHudStyle.CHASE_RADAR_2D)
        }
    }
    fun toggleOverlay(overlay: MapOverlay) = launch { settingsRepo.toggleOverlay(overlay) }
    fun setBaseStyle(style: MapBaseStyle) = launch { settingsRepo.setBaseStyle(style) }
    fun applyPreset(preset: MapLayerPreset) = launch { settingsRepo.applyPreset(preset) }
    fun setMirrorHazards(enabled: Boolean) = launch { settingsRepo.setMirrorHazards(enabled) }
    fun setMotionLockout(enabled: Boolean) = launch { settingsRepo.setMotionLockout(enabled) }

    fun selectTheme(target: ThemeTarget, key: String) = launch { studioRepo.select(target, key) }
    fun selectThemeOnBoth(key: String) = launch { if (studioRepo.selectBoth(key)) notify(localized().getString(R.string.vm_used_on_both)) }
    fun deleteCustomTheme(key: String) = launch { studioRepo.deleteCustom(key) }

    fun saveNewTheme(tokens: ThemeTokens, name: String, useOn: ThemeTarget?, onSaved: () -> Unit) =
        saveTheme(name.trim(), onSaved) { studioRepo.saveNew(tokens, name, useOn) }

    fun saveThemeChanges(tokens: ThemeTokens, onSaved: () -> Unit) = saveTheme(tokens.label, onSaved) { studioRepo.saveChanges(tokens) }

    private fun saveTheme(label: String, onSaved: () -> Unit, save: suspend () -> Boolean) = launch {
        val saved = try {
            save()
        } catch (_: IOException) {
            false
        }
        if (saved) onSaved()
        val ctx = localized()
        notify(if (saved) ctx.getString(R.string.vm_theme_saved, label) else ctx.getString(R.string.vm_theme_save_failed))
    }

    fun refreshRegions() {
        viewModelScope.launch(Dispatchers.IO) { container.installedRegions.refresh() }
    }

    fun onMapViewport(bounds: MapBounds, zoom: Double) {
        viewport.value = bounds to zoom
    }

    fun setSuggestMaps(enabled: Boolean) = launch { settingsRepo.setSuggestMaps(enabled) }

    fun snoozeMapPrompt() = launch {
        settingsRepo.snoozeMapPrompt(System.currentTimeMillis() + MapDownloadPromptPolicy.SNOOZE_MS)
        notify(localized().getString(R.string.vm_prompt_snoozed))
    }

    fun stopMapPrompts() = launch {
        settingsRepo.setSuggestMaps(false)
        notify(localized().getString(R.string.vm_prompt_disabled))
    }

    fun hideDownloadProgress(regionId: String) {
        hiddenDownloadIds.update { it + regionId }
        notify(localized().getString(R.string.vm_prompt_hidden))
    }

    fun refreshCatalog() {
        viewModelScope.launch {
            _catalogLoading.value = true
            catalogClient.fetchCatalog()
                .onSuccess { _regionCatalog.value = it }
                .onFailure { err ->
                    val ctx = localized()
                    notify(ctx.getString(R.string.vm_catalog_refresh_failed, err.message ?: ctx.getString(R.string.vm_offline)))
                }
            _catalogLoading.value = false
        }
    }

    fun regionName(regionId: String): String =
        (_regionCatalog.value.regions + BundledRegionCatalog.catalog.regions).firstOrNull { it.regionId == regionId }?.displayName ?: regionId

    // Used right after sign-in, when the catalog on screen can still be the bundled one.
    fun downloadRegionsById(regionIds: List<String>, routeId: String?) {
        val known = _regionCatalog.value.regions + BundledRegionCatalog.catalog.regions
        downloadRegions(regionIds.mapNotNull { id -> known.firstOrNull { it.regionId == id } }, routeId)
    }

    // [routeId] is the planned route on whose card the rider chose them, or null anywhere else.
    fun downloadRegions(entries: List<RegionCatalogEntry>, routeId: String?) {
        val ids = entries.map { it.regionId }
        hiddenDownloadIds.update { it - ids.toSet() }
        // Before the start, so the route is not asked about once more in between.
        if (routeId != null) routePicks.add(routeId, ids)
        viewModelScope.launch {
            val results = startInOrder(entries, startingIds, downloadManager::enqueueCatalogEntry)
            if (results.isNotEmpty()) notify(startedMessage(localized(), results, wifiOnlyDownloads.value))
        }
    }

    fun pauseRegionDownload(regionId: String) {
        downloadManager.pauseDownload(regionId)
    }

    fun resumeRegionDownload(regionId: String, entry: RegionCatalogEntry?) {
        viewModelScope.launch {
            downloadManager.resumeOrRetry(regionId, entry)
                .onFailure { err -> notify(err.message ?: localized().getString(R.string.vm_region_resume_failed, entry?.displayName ?: regionId)) }
        }
    }

    fun retryRegionDownload(regionId: String, entry: RegionCatalogEntry?) {
        viewModelScope.launch {
            downloadManager.resumeOrRetry(regionId, entry)
                .onFailure { err -> notify(err.message ?: localized().getString(R.string.vm_region_retry_failed, entry?.displayName ?: regionId)) }
        }
    }

    fun cancelRegionDownload(regionId: String) {
        routePicks.drop(regionId)
        downloadManager.cancelDownload(regionId)
    }

    fun setWifiOnlyDownloads(enabled: Boolean) {
        downloadManager.setWifiOnly(enabled)
    }

    fun importRegion(uri: Uri) {
        notify(localized().getString(R.string.vm_importing_pmtiles))
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) { regionStore.importFromUri(getApplication(), uri) }
            result.onSuccess { imported ->
                container.reloadInstalledRegions()
                notify(localized().getString(R.string.vm_imported_file, imported.fileName))
            }.onFailure { err ->
                val ctx = localized()
                notify(ctx.getString(R.string.vm_import_failed, err.message ?: ctx.getString(R.string.vm_invalid_file)))
            }
        }
    }

    fun deleteRegion(fileName: String) {
        val packId = OfflineRegionStore.extractPackRegionId(fileName)
        if (packId != null) {
            cancelRegionDownload(packId)
        }
        viewModelScope.launch {
            withContext(Dispatchers.IO) { regionStore.deleteRegion(fileName) }
            container.reloadInstalledRegions()
        }
    }

    fun refreshWatchLink() {
        viewModelScope.launch { checkWatchLink() }
    }

    private suspend fun checkWatchLink(): WatchLinkStatus {
        val app = getApplication<Application>()
        val rideHudNodes = runCatching {
            Wearable.getCapabilityClient(app)
                .getCapability(SidecarCapabilities.WATCH, CapabilityClient.FILTER_REACHABLE)
                .await()
                .nodes
        }.getOrDefault(emptySet())
        // Mirrors the transport fallback: GMS capability replication can lag on emulators and fresh installs.
        val nodes = rideHudNodes.ifEmpty { runCatching { Wearable.getNodeClient(app).connectedNodes.await() }.getOrDefault(emptyList()) }
        val node = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
        val link = WatchLinkStatus(
            checked = true,
            connected = node != null,
            nodeName = node?.displayName,
            rideHudConfirmed = node != null && rideHudNodes.isNotEmpty(),
        )
        _watchLink.value = link
        return link
    }

    private fun rememberWatchTheme() = launch { rememberShownTheme(_watchLink, studioRepo.state, ::checkWatchLink, studioRepo::markShownOnWatch) }

    fun forceWatchResync() {
        viewModelScope.launch {
            container.statePublisher.republish()
            notify(localized().getString(R.string.vm_watch_resynced))
        }
    }

    fun publishCount(): Int = container.statePublisher.publishCount

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    private fun Double.toGrid(): Double = Math.round(this / COVERAGE_GRID_DEG) * COVERAGE_GRID_DEG

    companion object {
        const val SEARCH_DEBOUNCE_MS = 350L
        private const val IDLE_FIX_INTERVAL_MS = 2_000L
        private const val COVERAGE_GRID_DEG = 0.01
        private const val FRESH_FIX_MAX_AGE_MS = 30_000L
    }
}
