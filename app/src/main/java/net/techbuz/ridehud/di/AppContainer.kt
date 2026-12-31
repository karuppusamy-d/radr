package net.techbuz.ridehud.di

import android.content.Context
import android.net.Uri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import net.techbuz.ridehud.BuildConfig
import net.techbuz.ridehud.data.trips.TripTemplateStore
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.account.AccountRepository
import net.techbuz.ridehud.data.account.FirebaseAuthRestClient
import net.techbuz.ridehud.data.account.LocalFirstAccountRepository
import net.techbuz.ridehud.data.account.accountDataStore
import net.techbuz.ridehud.data.account.createProxySession
import net.techbuz.ridehud.data.entitlement.EntitlementRepository
import net.techbuz.ridehud.data.entitlement.EntitlementRepositoryFactory
import net.techbuz.ridehud.data.entitlement.ProFeature
import net.techbuz.ridehud.data.group.GroupRideRepository
import net.techbuz.ridehud.data.group.GroupRideStore
import net.techbuz.ridehud.data.group.PhoneTime
import net.techbuz.ridehud.data.group.RideServerClient
import net.techbuz.ridehud.data.group.SharedRoutePlanner
import net.techbuz.ridehud.data.map.InstalledRegion
import net.techbuz.ridehud.data.map.InstalledRegions
import net.techbuz.ridehud.data.map.OfflineMapCoverage
import net.techbuz.ridehud.data.map.OfflineRegionStore
import net.techbuz.ridehud.data.map.catalog.CachingRegionCatalogClient
import net.techbuz.ridehud.data.map.catalog.HttpRegionCatalogClient
import net.techbuz.ridehud.data.map.catalog.RegionAuthHeadersProvider
import net.techbuz.ridehud.data.map.catalog.RegionCatalogClient
import net.techbuz.ridehud.data.map.download.RegionDownloadManager
import net.techbuz.ridehud.data.map.online.ConnectivityMonitor
import net.techbuz.ridehud.data.map.online.OpenFreeMapTiles
import net.techbuz.ridehud.data.map.routing.PmtilesRoutingProvider
import net.techbuz.ridehud.data.map.search.InstalledPlacesSearch
import net.techbuz.ridehud.data.map.search.PmtilesPlaceSearch
import net.techbuz.ridehud.data.navigation.BackendProxyAuthProvider
import net.techbuz.ridehud.data.navigation.BackendProxyConfig
import net.techbuz.ridehud.data.navigation.ChainedOfflineGeocoder
import net.techbuz.ridehud.data.navigation.FallbackRoutingProvider
import net.techbuz.ridehud.data.navigation.FusedLocationProviderAdapter
import net.techbuz.ridehud.data.navigation.NearbyPlaces
import net.techbuz.ridehud.data.navigation.OfflineFirstGeocoder
import net.techbuz.ridehud.data.navigation.OnlineTrial
import net.techbuz.ridehud.data.navigation.PreferencesUsedUpTrialStore
import net.techbuz.ridehud.data.navigation.SqliteGeocoder
import net.techbuz.ridehud.data.navigation.StadiaPeliasGeocoder
import net.techbuz.ridehud.data.navigation.StadiaValhallaRoutingProvider
import net.techbuz.ridehud.data.navigation.ValhallaNativeRoutingProvider
import net.techbuz.ridehud.data.packing.PackingListStore
import net.techbuz.ridehud.data.pins.SavedPinsStore
import net.techbuz.ridehud.data.ridelog.RideLogStore
import net.techbuz.ridehud.data.settings.RideHudPreferencesRepository
import net.techbuz.ridehud.data.share.SharedLocation
import net.techbuz.ridehud.data.settings.ThemeStudioRepository
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.Geocoder
import net.techbuz.ridehud.domain.navigation.LocationProvider
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.navigation.GroupDirections
import net.techbuz.ridehud.navigation.GroupRideDirections
import net.techbuz.ridehud.navigation.NavigationService
import net.techbuz.ridehud.sidecar.PhoneSidecarTransport
import net.techbuz.ridehud.sidecar.SidecarStatePublisher
import net.techbuz.ridehud.sidecar.WearablePhoneSidecarTransport
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.offline.valhalla.LatLon
import net.techbuz.ridehud.offline.valhalla.OfflineValhallaRouter
import net.techbuz.ridehud.offline.valhalla.ValhallaTileSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException

private const val MAP_REQUESTS_PER_HOST = 20

internal fun BackendProxyConfig.createRegionCatalogClient(context: Context? = null): HttpRegionCatalogClient =
    HttpRegionCatalogClient(
        baseUrl = normalizedBaseUrl,
        // Custom attestation and purchase headers must stay on the configured origin.
        httpClient = OkHttpClient.Builder().followRedirects(false).build(),
        authHeaders = RegionAuthHeadersProvider { authProvider.getHeaders().toHeaderMap() },
        context = context,
    )

// Manual DI root shared by the activity, view model, and NavigationService (one instance per process).
class AppContainer(
    context: Context,
    val liveLocations: LocationProvider = FusedLocationProviderAdapter(context.applicationContext),
    sidecar: PhoneSidecarTransport? = null,
    routing: RoutingProvider? = null,
    onlinePlaces: Geocoder? = null,
    groupDirections: GroupDirections? = null,
) {
    val appContext: Context = context.applicationContext

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settingsRepository = RideHudPreferencesRepository(appContext)
    val themeStudioRepository = ThemeStudioRepository(appContext)
    val offlineRegionStore = OfflineRegionStore(appContext)
    val savedPins = SavedPinsStore(appContext)
    val rideLog = RideLogStore(appContext)
    val packingLists = PackingListStore(appContext)

    @Volatile
    private var latestUnitSystem: UnitSystem = UnitSystem.METRIC

    private val currentLanguageCode: () -> String = {
        AppLocales.preferredLanguageCode(appContext)
    }

    // Held in memory until the rider can look at it; a share is not worth keeping past a restart.
    val incomingLocation = MutableStateFlow<SharedLocation?>(null)

    // A GPX file another app sent; its permission lasts only as long as the screen it opened.
    val incomingGpx = MutableStateFlow<Uri?>(null)
    private val proxyUrl = BuildConfig.BACKEND_PROXY_URL.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    }
    private val firebaseAuth = FirebaseAuthRestClient(
        apiKey = BuildConfig.FIREBASE_WEB_API_KEY,
        googleWebClientId = BuildConfig.FIREBASE_GOOGLE_WEB_CLIENT_ID,
        localeProvider = currentLanguageCode,
        context = appContext,
        // The foss build never uses the backend, so it has nothing to delete there.
        deleteAccountUrl = proxyUrl?.takeIf { BuildConfig.DISTRIBUTION_CHANNEL == "play" }?.newBuilder()?.addPathSegments("v1/account/delete")?.build()?.toString(),
    )
    private val proxySession = proxyUrl?.let { createProxySession(appContext, firebaseAuth) }
    val account: AccountRepository = LocalFirstAccountRepository(
        dataStore = appContext.accountDataStore,
        firebaseAuth = firebaseAuth,
        proxySession = proxySession,
        context = appContext,
        beforeSignOut = ::leaveGroupRide,
        afterDeletion = { groupRides.forgetBlockedNames() },
    )
    val proxySubject: StateFlow<String?> = (proxySession?.subjects ?: flowOf(null))
        .stateIn(appScope, SharingStarted.Eagerly, null)
    val proxyAuth: BackendProxyAuthProvider = proxySession?.provider()
        ?: BackendProxyAuthProvider {
            throw IOException(AppLocales.localizedContext(appContext).getString(R.string.proxy_online_unavailable))
        }
    val entitlements: EntitlementRepository = EntitlementRepositoryFactory.create(appContext, proxySubject, proxyAuth, appScope)
    val tripTemplates = TripTemplateStore(appContext) { entitlements.state.value }
    val onlineTrial = OnlineTrial(
        store = PreferencesUsedUpTrialStore(lazy { appContext.getSharedPreferences("online_trial", Context.MODE_PRIVATE) }),
        account = { proxySession?.subjects?.first() },
    )
    private val backendProxyConfig = proxySession?.let {
        BackendProxyConfig(baseUrl = proxyUrl.toString(), authProvider = it.provider(entitlements::purchaseHeaders), trial = onlineTrial)
    }
    val regionCatalogClient: RegionCatalogClient = CachingRegionCatalogClient(
        remote = backendProxyConfig?.createRegionCatalogClient(appContext),
        cacheFile = File(File(appContext.filesDir, "regions"), "catalog_cache.json"),
        context = appContext,
    )
    val regionDownloadManager: RegionDownloadManager = RegionDownloadManager(
        context = appContext,
        store = offlineRegionStore,
        catalogClient = regionCatalogClient,
        entitlements = entitlements,
        settingsRepository = settingsRepository,
        scope = appScope,
    )
    val sidecarTransport: PhoneSidecarTransport by lazy { sidecar ?: WearablePhoneSidecarTransport(appContext) }

    val installedRegions = InstalledRegions(offlineRegionStore)
    val mapCoverage = OfflineMapCoverage(installedRegions::files)
    val connectivity = ConnectivityMonitor(appContext)

    // MapLibre's own client, plus the gate that keeps tiles inside downloaded regions off the network.
    val mapHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply { maxRequestsPerHost = MAP_REQUESTS_PER_HOST })
            .addInterceptor(OpenFreeMapTiles(mapCoverage::coversTile))
            .build()
    }

    private fun regionsHoldingAll(points: List<GeoPoint>): List<InstalledRegion> {
        val files = points.map { mapCoverage.filesCovering(it).toSet() }.reduce(Set<File>::intersect)
        return installedRegions.current().filter { it.file in files }
    }

    // Each call names its own region, so the router needs no default one.
    val offlineValhallaRouter = OfflineValhallaRouter(tileSource = { null })
    private val installedPlaces = InstalledPlacesSearch(
        databaseFiles = { installedRegions.current().mapNotNull { it.placesDbFile } },
    )
    private val pmtilesRouting = PmtilesRoutingProvider(mapCoverage, installedRegions::files, context = appContext)
    private val pmtilesPlaces = PmtilesPlaceSearch(
        sharedCoverage = mapCoverage,
        regionFiles = installedRegions::files,
        contextProvider = { appContext },
        unitSystemProvider = { latestUnitSystem },
    )

    private val stadiaKey = BuildConfig.STADIA_MAPS_API_KEY
    private val fallbackRouting = FallbackRoutingProvider(
        online = when {
            stadiaKey.isNotBlank() -> StadiaValhallaRoutingProvider(
                apiKey = stadiaKey,
                languageProvider = currentLanguageCode,
                unitSystemProvider = { latestUnitSystem },
                context = appContext,
            )
            backendProxyConfig != null -> StadiaValhallaRoutingProvider(
                apiKey = "",
                proxyConfig = backendProxyConfig,
                languageProvider = currentLanguageCode,
                unitSystemProvider = { latestUnitSystem },
                context = appContext,
            )
            else -> null
        },
        native = ValhallaNativeRoutingProvider(
            router = offlineValhallaRouter,
            tileSourcesFor = { points ->
                regionsHoldingAll(points).mapNotNull { it.valhallaTilesFile }.map(ValhallaTileSource::extract)
            },
            languageProvider = currentLanguageCode,
            unitSystemProvider = { latestUnitSystem },
            context = appContext,
        ),
        pmtiles = pmtilesRouting,
        entitlement = { entitlements.state.value },
    )
    val routingProvider: RoutingProvider = routing ?: fallbackRouting
    private val offlineGeocoder: Geocoder = ChainedOfflineGeocoder(
        primary = SqliteGeocoder(
            searchPlaces = installedPlaces::search,
            contextProvider = { appContext },
            unitSystemProvider = { latestUnitSystem },
        ),
        fallback = pmtilesPlaces,
    )
    // For a list that shows every place by itself, also those with the same name, and measures the distance from somewhere else.
    val placesOnPhone: Geocoder = SqliteGeocoder(
        searchPlaces = { query, focus, limit -> installedPlaces.search(query, focus, limit).map { found -> found.map { it.copy(distanceMeters = null) } } },
        limit = 15,
        contextProvider = { appContext },
    )
    val placeAreas: suspend (GeoPoint) -> String? = { installedPlaces.areaAt(LatLon(it.latitude, it.longitude)) }
    val nearbyPlaces = NearbyPlaces(
        nearest = installedPlaces::nearest,
        contextProvider = { appContext },
        unitSystemProvider = { latestUnitSystem },
    )
    val geocoder = OfflineFirstGeocoder(
        online = when {
            onlinePlaces != null -> onlinePlaces
            stadiaKey.isNotBlank() -> StadiaPeliasGeocoder(
                apiKey = stadiaKey,
                languageProvider = currentLanguageCode,
                context = appContext,
            )
            backendProxyConfig != null -> StadiaPeliasGeocoder(
                apiKey = "",
                proxyConfig = backendProxyConfig,
                languageProvider = currentLanguageCode,
                context = appContext,
            )
            else -> null
        },
        offline = offlineGeocoder,
        bundled = StadiaPeliasGeocoder(apiKey = "", languageProvider = currentLanguageCode, context = appContext),
    )

    private val isRiding = combine(NavigationService.isRunning, NavigationService.isFreeRoam) { isRunning, isFreeRoam -> isRunning && !isFreeRoam }

    // Without the proxy session, as in the FOSS build, or with the build switch off it answers that group rides are not available.
    internal val groupRides = GroupRideRepository(
        server = proxySession?.takeIf { BuildConfig.GROUP_RIDES_ENABLED }?.let {
            RideServerClient.create(
                baseUrl = proxyUrl.toString().trimEnd('/'),
                auth = it.provider(),
                leaderAuth = it.provider(entitlements::purchaseHeaders),
                isOnline = connectivity::isOnline,
            )
        },
        store = GroupRideStore(appContext),
        planner = SharedRoutePlanner(fallbackRouting, isCovered = mapCoverage::covers),
        accounts = proxySession?.rideAccounts ?: flowOf(null),
        isActive = combine(ProcessLifecycleOwner.get().lifecycle.currentStateFlow, isRiding) { app, isRiding -> isRiding || app.isAtLeast(Lifecycle.State.STARTED) },
        network = connectivity.state,
        mayLead = { entitlements.state.value.hasAccess(ProFeature.GROUP_RIDE_LEADING) },
        scope = appScope,
        time = PhoneTime(appContext),
    )

    val groupDirections: GroupDirections = groupDirections ?: GroupRideDirections(groupRides, appScope)

    // A link that was opened, until the join screen takes it. Only in memory, because whoever has it can ask to join.
    val incomingInvite = MutableStateFlow<String?>(null)

    private suspend fun leaveGroupRide() = groupRides.leaveBeforeSignOut()

    // Closes cached Valhalla, SQLite and tile readers so added, replaced or deleted regions load cleanly.
    suspend fun reloadInstalledRegions(): List<InstalledRegion> = withContext(Dispatchers.IO) {
        val regions = installedRegions.refresh()
        offlineValhallaRouter.close()
        installedPlaces.close()
        pmtilesRouting.reset()
        pmtilesPlaces.reset()
        mapCoverage.releaseRemoved()
        regions
    }

    init {
        appScope.launch(Dispatchers.IO) { installedRegions.current() }
        appScope.launch {
            settingsRepository.settings.map { it.unitSystem }.distinctUntilChanged().collect { latestUnitSystem = it }
        }
        appScope.launch {
            regionDownloadManager.completedRegionIds.collect { reloadInstalledRegions() }
        }
    }

    val statePublisher = SidecarStatePublisher(
        settings = settingsRepository.settings,
        themeStudio = themeStudioRepository.state,
        transport = { sidecarTransport },
        scope = appScope,
        isActiveSessionRunning = { NavigationService.isRunning.value },
        onWatchThemeSelected = { key -> themeStudioRepository.selectFromWatch(key) },
        onWatchHudStyleSelected = { style ->
            settingsRepository.setHudStyle(style)
            true
        },
        onWatchPrefsUpdated = { update ->
            // Validate free-roam FGS eligibility before persisting any fields in a combined request.
            if (update.freeRoamMap == true && !NavigationService.isRunning.value) {
                val s = settingsRepository.settings.first()
                val t = themeStudioRepository.state.first()
                val started = NavigationService.startFreeRoam(
                    context = appContext,
                    profile = s.riderProfile,
                    themeId = t.themeId,
                    unitSystem = update.unitSystem ?: s.unitSystem,
                    hapticsEnabled = update.hapticsEnabled ?: s.hapticsEnabled,
                )
                if (!started) {
                    return@SidecarStatePublisher "open_phone_for_free_roam"
                }
            }
            settingsRepository.applyWatchPrefs(
                unitSystem = update.unitSystem,
                hapticsEnabled = update.hapticsEnabled,
                mirrorHazards = update.mirrorHazards,
                watchFreeRoamMap = update.freeRoamMap,
            )
            if (update.freeRoamMap == false && NavigationService.isFreeRoam.value) {
                NavigationService.stopFreeRoam(appContext)
            }
            null
        },
        languageTag = AppLocales.overrideTag,
    )
}
