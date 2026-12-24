package com.radr.app.di

import android.content.Context
import com.radr.app.BuildConfig
import com.radr.app.data.account.AccountRepository
import com.radr.app.data.account.FirebaseAuthRestClient
import com.radr.app.data.account.LocalFirstAccountRepository
import com.radr.app.data.account.accountDataStore
import com.radr.app.data.account.createProxySession
import com.radr.app.data.entitlement.EntitlementRepository
import com.radr.app.data.entitlement.EntitlementRepositoryFactory
import com.radr.app.data.map.InstalledRegionPack
import com.radr.app.data.map.OfflineRegionStore
import com.radr.app.data.map.catalog.CachingRegionCatalogClient
import com.radr.app.data.map.catalog.HttpRegionCatalogClient
import com.radr.app.data.map.catalog.RegionAuthHeadersProvider
import com.radr.app.data.map.catalog.RegionCatalogClient
import com.radr.app.data.map.download.RegionDownloadManager
import com.radr.app.data.map.routing.PmtilesRoutingProvider
import com.radr.app.data.map.search.PmtilesPlaceSearch
import com.radr.app.data.navigation.BackendProxyAuthHeaders
import com.radr.app.data.navigation.BackendProxyAuthProvider
import com.radr.app.data.navigation.BackendProxyConfig
import com.radr.app.data.navigation.ChainedOfflineGeocoder
import com.radr.app.data.navigation.FallbackRoutingProvider
import com.radr.app.data.navigation.NearbyPlaces
import com.radr.app.data.navigation.OfflineFirstGeocoder
import com.radr.app.data.navigation.SqliteGeocoder
import com.radr.app.data.navigation.StadiaPeliasGeocoder
import com.radr.app.data.navigation.StadiaValhallaRoutingProvider
import com.radr.app.data.navigation.ValhallaNativeRoutingProvider
import com.radr.app.data.pins.SavedPinsStore
import com.radr.app.data.ridelog.RideLogStore
import com.radr.app.data.settings.RadrPreferencesRepository
import com.radr.app.data.settings.ThemeStudioRepository
import com.radr.app.data.settings.ThemeTarget
import com.radr.app.domain.navigation.Geocoder
import com.radr.app.domain.navigation.RoutingProvider
import com.radr.app.navigation.NavigationService
import com.radr.app.sidecar.PhoneSidecarTransport
import com.radr.app.sidecar.SidecarStatePublisher
import com.radr.app.sidecar.WearablePhoneSidecarTransport
import com.radr.offline.valhalla.OfflineValhallaRouter
import com.radr.offline.valhalla.ValhallaTileSource
import com.radr.offline.valhalla.search.SqlitePlaceSearch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException

internal fun BackendProxyConfig.createRegionCatalogClient(): HttpRegionCatalogClient =
    HttpRegionCatalogClient(
        baseUrl = normalizedBaseUrl,
        // Custom attestation and purchase headers must stay on the configured origin.
        httpClient = OkHttpClient.Builder().followRedirects(false).build(),
        authHeaders = RegionAuthHeadersProvider { authProvider.getHeaders().toHeaderMap() },
    )

// M6B replaces this fallback with the repository member after checking the receipt owner.
private fun EntitlementRepository.purchaseHeaders(expectedSubject: String) = BackendProxyAuthHeaders()

// Manual DI root shared by the activity, view model, and NavigationService (one instance per process).
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settingsRepository = RadrPreferencesRepository(appContext)
    val themeStudioRepository = ThemeStudioRepository(appContext)
    val offlineRegionStore = OfflineRegionStore(appContext)
    val savedPins = SavedPinsStore(appContext)
    val rideLog = RideLogStore(appContext)
    private val firebaseAuth = FirebaseAuthRestClient(
        apiKey = BuildConfig.FIREBASE_WEB_API_KEY,
        googleWebClientId = BuildConfig.FIREBASE_GOOGLE_WEB_CLIENT_ID,
    )
    private val proxyUrl = BuildConfig.BACKEND_PROXY_URL.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    }
    private val proxySession = proxyUrl?.let { createProxySession(appContext, firebaseAuth) }
    val account: AccountRepository = LocalFirstAccountRepository(
        dataStore = appContext.accountDataStore,
        firebaseAuth = firebaseAuth,
        proxySession = proxySession,
    )
    val proxySubject: StateFlow<String?> = (proxySession?.subjects ?: flowOf(null))
        .stateIn(appScope, SharingStarted.Eagerly, null)
    val proxyAuth: BackendProxyAuthProvider = proxySession?.provider()
        ?: BackendProxyAuthProvider { throw IOException("Online access is unavailable in this build.") }
    val entitlements: EntitlementRepository = EntitlementRepositoryFactory.create(appContext)
    private val backendProxyConfig = proxySession?.let {
        BackendProxyConfig(baseUrl = proxyUrl.toString(), authProvider = it.provider(entitlements::purchaseHeaders))
    }
    val regionCatalogClient: RegionCatalogClient = CachingRegionCatalogClient(
        remote = backendProxyConfig?.createRegionCatalogClient(),
        cacheFile = File(File(appContext.filesDir, "regions"), "catalog_cache.json"),
    )
    val regionDownloadManager: RegionDownloadManager = RegionDownloadManager(
        context = appContext,
        store = offlineRegionStore,
        catalogClient = regionCatalogClient,
        entitlements = entitlements,
        settingsRepository = settingsRepository,
        scope = appScope,
    )
    val sidecarTransport: PhoneSidecarTransport by lazy { WearablePhoneSidecarTransport(appContext) }

    @Volatile
    private var preferredRegion: String? = null

    // The selected region first, then any other installed region that might cover the trip.
    fun regionFilesByPreference(): List<File> =
        offlineRegionStore.listRegions().sortedByDescending { it.fileName == preferredRegion }.map { it.file }

    fun activeValhallaTileSource(): ValhallaTileSource? =
        preferredInstalledPack()?.valhallaTilesFile
            ?.takeIf { it.isFile && it.length() > 0L }
            ?.let { ValhallaTileSource.extract(it) }

    fun activePlacesDbFile(): File? =
        preferredInstalledPack()?.placesDbFile
            ?.takeIf { it.isFile && it.length() > 0L }

    private fun preferredInstalledPack(): InstalledRegionPack? {
        preferredRegion?.let { preferred ->
            val id = OfflineRegionStore.extractPackRegionId(preferred) ?: preferred
            offlineRegionStore.getInstalledPack(id)?.let { return it }
        }
        return offlineRegionStore.listInstalledPacks().firstOrNull()
    }

    val offlineValhallaRouter = OfflineValhallaRouter(tileSource = ::activeValhallaTileSource)
    val sqlitePlaceSearch = SqlitePlaceSearch(databaseFile = ::activePlacesDbFile)

    private val stadiaKey = BuildConfig.STADIA_MAPS_API_KEY
    val routingProvider: RoutingProvider = FallbackRoutingProvider(
        online = when {
            stadiaKey.isNotBlank() -> StadiaValhallaRoutingProvider(stadiaKey)
            backendProxyConfig != null -> StadiaValhallaRoutingProvider(apiKey = "", proxyConfig = backendProxyConfig)
            else -> null
        },
        native = ValhallaNativeRoutingProvider(offlineValhallaRouter),
        pmtiles = PmtilesRoutingProvider(::regionFilesByPreference),
        entitlement = { entitlements.state.value },
    )
    private val offlineGeocoder: Geocoder = ChainedOfflineGeocoder(
        primary = SqliteGeocoder(sqlitePlaceSearch),
        fallback = PmtilesPlaceSearch(::regionFilesByPreference),
    )
    val nearbyPlaces = NearbyPlaces(sqlitePlaceSearch)
    val geocoder = OfflineFirstGeocoder(
        online = when {
            stadiaKey.isNotBlank() -> StadiaPeliasGeocoder(stadiaKey)
            backendProxyConfig != null -> StadiaPeliasGeocoder(apiKey = "", proxyConfig = backendProxyConfig)
            else -> null
        },
        offline = offlineGeocoder,
        bundled = StadiaPeliasGeocoder(apiKey = ""),
    )

    // Closes cached native Valhalla mmap and SQLite handles so replaced or deleted packs reload cleanly.
    fun invalidateOfflineEngines() {
        offlineValhallaRouter.close()
        sqlitePlaceSearch.close()
    }

    init {
        appScope.launch {
            settingsRepository.settings.map { it.activeRegionFileName }.distinctUntilChanged().collect { preferredRegion = it }
        }
        appScope.launch {
            regionDownloadManager.completedRegionIds.collect { invalidateOfflineEngines() }
        }
    }

    val statePublisher = SidecarStatePublisher(
        settings = settingsRepository.settings,
        themeStudio = themeStudioRepository.state,
        transport = { sidecarTransport },
        scope = appScope,
        isActiveSessionRunning = { NavigationService.isRunning.value },
        onWatchThemeSelected = { key -> themeStudioRepository.select(ThemeTarget.WATCH, key) },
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
    )
}
