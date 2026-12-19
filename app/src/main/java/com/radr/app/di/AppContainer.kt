package com.radr.app.di

import android.content.Context
import com.radr.app.BuildConfig
import com.radr.app.data.account.AccountRepository
import com.radr.app.data.account.LocalFirstAccountRepository
import com.radr.app.data.entitlement.EntitlementRepository
import com.radr.app.data.entitlement.EntitlementRepositoryFactory
import com.radr.app.data.map.OfflineRegionStore
import com.radr.app.data.map.routing.PmtilesRoutingProvider
import com.radr.app.data.map.search.PmtilesPlaceSearch
import com.radr.app.data.navigation.FallbackRoutingProvider
import com.radr.app.data.navigation.OfflineFirstGeocoder
import com.radr.app.data.navigation.StadiaPeliasGeocoder
import com.radr.app.data.navigation.StadiaValhallaRoutingProvider
import com.radr.app.data.pins.SavedPinsStore
import com.radr.app.data.ridelog.RideLogStore
import com.radr.app.data.settings.RadrPreferencesRepository
import com.radr.app.data.settings.ThemeStudioRepository
import com.radr.app.domain.navigation.Geocoder
import com.radr.app.domain.navigation.RoutingProvider
import com.radr.app.sidecar.PhoneSidecarTransport
import com.radr.app.sidecar.SidecarStatePublisher
import com.radr.app.sidecar.WearablePhoneSidecarTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

// Manual DI root shared by the activity, view model, and NavigationService (one instance per process).
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val settingsRepository = RadrPreferencesRepository(appContext)
    val themeStudioRepository = ThemeStudioRepository(appContext)
    val offlineRegionStore = OfflineRegionStore(appContext)
    val savedPins = SavedPinsStore(appContext)
    val rideLog = RideLogStore(appContext)
    val account: AccountRepository = LocalFirstAccountRepository(appContext)
    val entitlements: EntitlementRepository = EntitlementRepositoryFactory.create(appContext)
    val sidecarTransport: PhoneSidecarTransport by lazy { WearablePhoneSidecarTransport(appContext) }

    @Volatile
    private var preferredRegion: String? = null

    // The selected region first, then any other installed region that might cover the trip.
    fun regionFilesByPreference(): List<File> =
        offlineRegionStore.listRegions().sortedByDescending { it.fileName == preferredRegion }.map { it.file }

    private val stadiaKey = BuildConfig.STADIA_MAPS_API_KEY
    val routingProvider: RoutingProvider = FallbackRoutingProvider(
        online = stadiaKey.takeIf { it.isNotBlank() }?.let { StadiaValhallaRoutingProvider(it) },
        offline = PmtilesRoutingProvider(::regionFilesByPreference),
    )
    val geocoder: Geocoder = OfflineFirstGeocoder(
        online = stadiaKey.takeIf { it.isNotBlank() }?.let { StadiaPeliasGeocoder(it) },
        offline = PmtilesPlaceSearch(::regionFilesByPreference),
        bundled = StadiaPeliasGeocoder(apiKey = ""),
    )

    init {
        appScope.launch {
            settingsRepository.settings.map { it.activeRegionFileName }.distinctUntilChanged().collect { preferredRegion = it }
        }
    }

    val statePublisher = SidecarStatePublisher(
        settings = settingsRepository.settings,
        themeStudio = themeStudioRepository.state,
        transport = { sidecarTransport },
        scope = appScope,
    )
}
