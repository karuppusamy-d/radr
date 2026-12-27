package com.radr.app.di

import android.content.Context
import android.net.Uri
import com.radr.app.BuildConfig
import com.radr.app.data.trips.TripTemplateStore
import com.radr.app.R
import com.radr.app.data.account.AccountRepository
import com.radr.app.data.account.FirebaseAuthRestClient
import com.radr.app.data.account.LocalFirstAccountRepository
import com.radr.app.data.account.accountDataStore
import com.radr.app.data.account.createProxySession
import com.radr.app.data.entitlement.EntitlementRepository
import com.radr.app.data.entitlement.EntitlementRepositoryFactory
import com.radr.app.data.map.InstalledRegion
import com.radr.app.data.map.InstalledRegions
import com.radr.app.data.map.OfflineMapCoverage
import com.radr.app.data.map.OfflineRegionStore
import com.radr.app.data.map.catalog.CachingRegionCatalogClient
import com.radr.app.data.map.catalog.HttpRegionCatalogClient
import com.radr.app.data.map.catalog.RegionAuthHeadersProvider
import com.radr.app.data.map.catalog.RegionCatalogClient
import com.radr.app.data.map.download.RegionDownloadManager
import com.radr.app.data.map.online.ConnectivityMonitor
import com.radr.app.data.map.online.OpenFreeMapTiles
import com.radr.app.data.map.routing.PmtilesRoutingProvider
import com.radr.app.data.map.search.InstalledPlacesSearch
import com.radr.app.data.map.search.PmtilesPlaceSearch
import com.radr.app.data.navigation.BackendProxyAuthHeaders
import com.radr.app.data.navigation.BackendProxyAuthProvider
import com.radr.app.data.navigation.BackendProxyConfig
import com.radr.app.data.navigation.ChainedOfflineGeocoder
import com.radr.app.data.navigation.FallbackRoutingProvider
import com.radr.app.data.navigation.FusedLocationProviderAdapter
import com.radr.app.data.navigation.NearbyPlaces
import com.radr.app.data.navigation.OfflineFirstGeocoder
import com.radr.app.data.navigation.OnlineTrial
import com.radr.app.data.navigation.PreferencesUsedUpTrialStore
import com.radr.app.data.navigation.SqliteGeocoder
import com.radr.app.data.navigation.StadiaPeliasGeocoder
import com.radr.app.data.navigation.StadiaValhallaRoutingProvider
import com.radr.app.data.navigation.ValhallaNativeRoutingProvider
import com.radr.app.data.packing.PackingListStore
import com.radr.app.data.pins.SavedPinsStore
import com.radr.app.data.ridelog.RideLogStore
import com.radr.app.data.settings.RadrPreferencesRepository
import com.radr.app.data.share.SharedLocation
import com.radr.app.data.settings.ThemeStudioRepository
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.Geocoder
import com.radr.app.domain.navigation.LocationProvider
import com.radr.app.domain.navigation.RoutingProvider
import com.radr.app.i18n.AppLocales
import com.radr.app.navigation.NavigationService
import com.radr.app.sidecar.PhoneSidecarTransport
import com.radr.app.sidecar.SidecarStatePublisher
import com.radr.app.sidecar.WearablePhoneSidecarTransport
import com.radr.core.protocol.UnitSystem
import com.radr.offline.valhalla.LatLon
import com.radr.offline.valhalla.OfflineValhallaRouter
import com.radr.offline.valhalla.ValhallaTileSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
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

// M6B replaces this fallback with the repository member after checking the receipt owner.
private fun EntitlementRepository.purchaseHeaders(expectedSubject: String) = BackendProxyAuthHeaders()

// Manual DI root shared by the activity, view model, and NavigationService (one instance per process).
class AppContainer(
    context: Context,
    val liveLocations: LocationProvider = FusedLocationProviderAdapter(context.applicationContext),
    sidecar: PhoneSidecarTransport? = null,
    routing: RoutingProvider? = null,
    onlinePlaces: Geocoder? = null,
) {
    private val appContext = context.applicationContext

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settingsRepository = RadrPreferencesRepository(appContext)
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
    private val firebaseAuth = FirebaseAuthRestClient(
        apiKey = BuildConfig.FIREBASE_WEB_API_KEY,
        googleWebClientId = BuildConfig.FIREBASE_GOOGLE_WEB_CLIENT_ID,
        localeProvider = currentLanguageCode,
        context = appContext,
    )
    private val proxyUrl = BuildConfig.BACKEND_PROXY_URL.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    }
    private val proxySession = proxyUrl?.let { createProxySession(appContext, firebaseAuth) }
    val account: AccountRepository = LocalFirstAccountRepository(
        dataStore = appContext.accountDataStore,
        firebaseAuth = firebaseAuth,
        proxySession = proxySession,
        context = appContext,
    )
    val proxySubject: StateFlow<String?> = (proxySession?.subjects ?: flowOf(null))
        .stateIn(appScope, SharingStarted.Eagerly, null)
    val proxyAuth: BackendProxyAuthProvider = proxySession?.provider()
        ?: BackendProxyAuthProvider {
            throw IOException(AppLocales.localizedContext(appContext).getString(R.string.proxy_online_unavailable))
        }
    val entitlements: EntitlementRepository = EntitlementRepositoryFactory.create(appContext)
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
    val routingProvider: RoutingProvider = routing ?: FallbackRoutingProvider(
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
    private val offlineGeocoder: Geocoder = ChainedOfflineGeocoder(
        primary = SqliteGeocoder(
            searchPlaces = installedPlaces::search,
            contextProvider = { appContext },
            unitSystemProvider = { latestUnitSystem },
        ),
        fallback = pmtilesPlaces,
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
