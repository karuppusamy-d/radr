package net.techbuz.ridehud.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.map
import net.techbuz.ridehud.data.account.FirebaseAuthRestClient
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRouteState
import net.techbuz.ridehud.data.group.SharedTrip
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.data.trips.request
import net.techbuz.ridehud.domain.navigation.isDroppedPinLabel
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.account.SyncScope
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.ProFeature
import net.techbuz.ridehud.data.ridelog.RideJournal
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.settings.BatterySaverDelay
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.ThemeTarget
import net.techbuz.ridehud.data.share.OutgoingShare
import net.techbuz.ridehud.data.share.SharedLocation
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RiderSafetyPolicy
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.on
import net.techbuz.ridehud.navigation.NavigationService
import net.techbuz.ridehud.navigation.placeOf
import net.techbuz.ridehud.i18n.AppLanguage
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.map.MapLibreHudView
import net.techbuz.ridehud.ui.LibraryViewModel.Companion.toSummary
import net.techbuz.ridehud.ui.components.DialogText
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.explore.AttributionPill
import net.techbuz.ridehud.ui.explore.ExploreActions
import net.techbuz.ridehud.ui.explore.ExploreScreen
import net.techbuz.ridehud.ui.explore.ExploreUiState
import net.techbuz.ridehud.ui.explore.GroupOnMap
import net.techbuz.ridehud.ui.explore.MapLayerActions
import net.techbuz.ridehud.ui.explore.MapPromptActions
import net.techbuz.ridehud.ui.explore.PinUi
import net.techbuz.ridehud.ui.explore.PlaceCommands
import net.techbuz.ridehud.ui.explore.RideCommands
import net.techbuz.ridehud.ui.explore.ShareActions
import net.techbuz.ridehud.ui.explore.SharedRequest
import net.techbuz.ridehud.ui.explore.TripCommands
import net.techbuz.ridehud.ui.group.BlockedRidersRow
import net.techbuz.ridehud.ui.group.BlockedRidersSheet
import net.techbuz.ridehud.ui.group.GroupErrand
import net.techbuz.ridehud.ui.group.GroupPhone
import net.techbuz.ridehud.ui.group.GroupRideScreens
import net.techbuz.ridehud.ui.group.GroupRideViewModel
import net.techbuz.ridehud.ui.group.GroupScreen
import net.techbuz.ridehud.ui.group.RiderMotion
import net.techbuz.ridehud.ui.group.RiderMotionEffect
import net.techbuz.ridehud.ui.group.actions
import net.techbuz.ridehud.ui.group.cardText
import net.techbuz.ridehud.ui.group.line
import net.techbuz.ridehud.ui.group.pins
import net.techbuz.ridehud.ui.group.menuText
import net.techbuz.ridehud.ui.group.riderSpeedKmh
import net.techbuz.ridehud.ui.group.sharedRouteId
import net.techbuz.ridehud.ui.group.toOutgoingShare
import net.techbuz.ridehud.ui.group.toSharedTrip
import net.techbuz.ridehud.ui.ride.BatterySaverPolicy
import net.techbuz.ridehud.ui.ride.BatterySaverPromptDialog
import net.techbuz.ridehud.ui.ride.BatterySaverTone
import net.techbuz.ridehud.ui.ride.BrightTurnLatch
import net.techbuz.ridehud.ui.saved.JournalDraft
import net.techbuz.ridehud.ui.saved.afterSaving
import net.techbuz.ridehud.ui.saved.knownStart
import net.techbuz.ridehud.ui.saved.PackingActions
import net.techbuz.ridehud.ui.saved.SavedActions
import net.techbuz.ridehud.ui.saved.SavedScreen
import net.techbuz.ridehud.ui.saved.TemplateActions
import net.techbuz.ridehud.ui.saved.TemplateNameDialog
import net.techbuz.ridehud.ui.saved.SavedTab
import net.techbuz.ridehud.ui.saved.toTemplate
import net.techbuz.ridehud.ui.settings.AccountActions
import net.techbuz.ridehud.ui.settings.AccountScreen
import net.techbuz.ridehud.ui.settings.AuthGateScreen
import net.techbuz.ridehud.ui.settings.CustomBasemapsContent
import net.techbuz.ridehud.ui.settings.OfflineMapsActions
import net.techbuz.ridehud.ui.settings.OfflineMapsContent
import net.techbuz.ridehud.ui.settings.OfflineMapsUiState
import net.techbuz.ridehud.ui.settings.SettingsActions
import net.techbuz.ridehud.ui.settings.SettingsDiagnostics
import net.techbuz.ridehud.ui.settings.SettingsScreen
import net.techbuz.ridehud.ui.settings.SettingsSub
import net.techbuz.ridehud.ui.studio.StudioActions
import net.techbuz.ridehud.ui.studio.StudioDraft
import net.techbuz.ridehud.ui.studio.StudioScreen
import net.techbuz.ridehud.ui.studio.StudioUpgradeDialog
import net.techbuz.ridehud.ui.studio.WatchPresence
import net.techbuz.ridehud.ui.upgrade.SupportPromptDialog
import net.techbuz.ridehud.ui.upgrade.UpgradeDialog
import net.techbuz.ridehud.ui.i18n.joinWithAnd
import net.techbuz.ridehud.ui.i18n.planNameRes
import net.techbuz.ridehud.ui.upgrade.UpgradeUiState
import net.techbuz.ridehud.ui.upgrade.canEnterStudio
import net.techbuz.ridehud.core.protocol.UnitSystem
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import net.techbuz.ridehud.map.RiderMarker
import net.techbuz.ridehud.map.RiderPinStyle
import net.techbuz.ridehud.ui.group.GroupSeen
import net.techbuz.ridehud.ui.group.MapChoice
import net.techbuz.ridehud.ui.group.MapLook
import net.techbuz.ridehud.ui.group.MapPick

enum class RideHudTab(@StringRes val titleRes: Int, val icon: ImageVector) {
    EXPLORE(R.string.tab_explore, RideHudIcons.Map),
    SAVED(R.string.tab_saved, RideHudIcons.Bookmark),
    SETTINGS(R.string.tab_settings, RideHudIcons.Settings),
}

private const val WATCH_CHECK_MS = 5_000L

@Composable
fun RideHudApp(
    app: RideHudAppViewModel,
    library: LibraryViewModel,
    group: GroupRideViewModel,
    isDarkTheme: Boolean = true,
    systemDarkTheme: Boolean = true,
    upgrade: UpgradeUiState = UpgradeUiState(),
    batterySaverActive: Boolean = false,
    batterySaverTone: BatterySaverTone = BatterySaverTone.DIMMED,
    brightLatch: BrightTurnLatch = BrightTurnLatch(),
    onStatusBarDarkIconsChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val settings by app.settings.collectAsStateWithLifecycle()
    val settingsLoaded by app.settingsLoaded.collectAsStateWithLifecycle()
    val studio by app.studio.collectAsStateWithLifecycle()
    val regions by app.regions.collectAsStateWithLifecycle()
    val regionFiles by app.regionFiles.collectAsStateWithLifecycle()
    val viewCoverage by app.viewCoverage.collectAsStateWithLifecycle()
    val network by app.network.collectAsStateWithLifecycle()
    val mapPrompt by app.mapPrompt.collectAsStateWithLifecycle()
    val canDownloadRegions by app.canDownloadRegions.collectAsStateWithLifecycle()
    val entitlement by app.entitlement.collectAsStateWithLifecycle()
    val regionCatalog by app.regionCatalog.collectAsStateWithLifecycle()
    val catalogLoading by app.catalogLoading.collectAsStateWithLifecycle()
    val regionDownloads by app.regionDownloads.collectAsStateWithLifecycle()
    val wifiOnlyDownloads by app.wifiOnlyDownloads.collectAsStateWithLifecycle()
    val mapSpec by app.mapSpec.collectAsStateWithLifecycle()
    val isNavigating by app.isNavigating.collectAsStateWithLifecycle()
    val isFreeRoamActive by app.isFreeRoamActive.collectAsStateWithLifecycle()
    val tick by app.liveTick.collectAsStateWithLifecycle()
    val statusText by app.statusSummaryText.collectAsStateWithLifecycle()
    val status = statusText.asString()
    val overrideTag by AppLocales.overrideTag.collectAsStateWithLifecycle()
    val currentLanguage = remember(overrideTag, context) {
        AppLanguage.fromTag(overrideTag ?: AppLocales.currentOverrideTag(context))
    }
    val plan by app.plan.collectAsStateWithLifecycle()
    val search by app.search.collectAsStateWithLifecycle()
    val place by app.place.collectAsStateWithLifecycle()
    val nearby by app.nearby.collectAsStateWithLifecycle()
    val choosingStop by app.choosingStop.collectAsStateWithLifecycle()
    val supportPrompt by app.supportPrompt.collectAsStateWithLifecycle()
    val audioTest by app.audioTest.collectAsStateWithLifecycle()
    val voiceOn by app.voiceOn.collectAsStateWithLifecycle()
    val motionLocked by app.isMotionLocked.collectAsStateWithLifecycle()
    val passengerUnlocked by app.isPassengerUnlocked.collectAsStateWithLifecycle()
    val rideHasMoved by app.rideHasMoved.collectAsStateWithLifecycle()
    val recoverable by app.recoverableRoute.collectAsStateWithLifecycle()
    val rideRoute by app.rideRoute.collectAsStateWithLifecycle()
    val editorStop by app.editorStop.collectAsStateWithLifecycle()
    val currentFix by app.currentFix.collectAsStateWithLifecycle()
    val watchLink by app.watchLink.collectAsStateWithLifecycle()
    val pins by library.pins.collectAsStateWithLifecycle()
    val placeLists by library.placeLists.collectAsStateWithLifecycle()
    val homePin by library.homePin.collectAsStateWithLifecycle()
    val workPin by library.workPin.collectAsStateWithLifecycle()
    val rides by library.rides.collectAsStateWithLifecycle()
    val templates by library.templates.collectAsStateWithLifecycle()
    val packingLists by library.packingLists.collectAsStateWithLifecycle()
    val ridesDroppedThrough by library.ridesDroppedThrough.collectAsStateWithLifecycle()
    val account by library.account.collectAsStateWithLifecycle()
    val accountLoaded by library.accountLoaded.collectAsStateWithLifecycle()
    val accountSummary = remember(account, overrideTag, context) { account.toSummary(context) }
    val accountStatus by library.accountStatus.collectAsStateWithLifecycle()
    val accountStatusIsInfo by library.accountStatusIsInfo.collectAsStateWithLifecycle()
    val accountBusy by library.busy.collectAsStateWithLifecycle()
    val pendingVerification by library.pendingVerification.collectAsStateWithLifecycle()
    val passwordReset by library.passwordReset.collectAsStateWithLifecycle()
    val incoming by app.incomingLocation.collectAsStateWithLifecycle()
    val incomingGpx by library.incomingGpx.collectAsStateWithLifecycle()
    val nextStop by app.nextStop.collectAsStateWithLifecycle()
    val openAccountPending by library.openAccountPending.collectAsStateWithLifecycle()
    val groupUi by group.ui.collectAsStateWithLifecycle()
    val riderMoving by app.riderMoving.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableStateOf(RideHudTab.EXPLORE) }
    var settingsSub by rememberSaveable { mutableStateOf<SettingsSub?>(null) }
    var savedTab by rememberSaveable { mutableStateOf(SavedTab.PLACES) }
    // Kept here, so looking at another tab does not lose a note being written.
    var journalDraft by rememberSaveable(stateSaver = JournalDraft.Saver) { mutableStateOf<JournalDraft?>(null) }
    var exploreSearchOpen by rememberSaveable { mutableStateOf(false) }
    var sharedRequest by rememberSaveable { mutableStateOf<SharedRequest?>(null) }
    var showSafety by rememberSaveable { mutableStateOf(false) }
    var showPlans by rememberSaveable { mutableStateOf(false) }
    var savingTemplate by rememberSaveable { mutableStateOf(false) }
    val play = entitlement.channel == DistributionChannel.PLAY
    val openPlans: (() -> Unit)? = if (play) ({ showPlans = true }) else null
    val mayAddTemplate = entitlement.mayAddTemplate(templates.templates.size)
    var showStudioUpgradeDialog by rememberSaveable { mutableStateOf(false) }
    // Kept here, so looking at another tab does not lose the colours being edited.
    var studioDraft by rememberSaveable(stateSaver = StudioDraft.Saver) { mutableStateOf<StudioDraft?>(null) }
    var showLocationSettingsDialog by rememberSaveable { mutableStateOf(false) }
    var rideNotificationPrompted by rememberSaveable { mutableStateOf(false) }
    var pendingStart by remember { mutableStateOf<Pair<NavigationRoute, Boolean>?>(null) }
    var permissionState by remember { mutableStateOf(readPhonePermissionState(context)) }
    val activity = remember(context) { findActivity(context) }
    val snackbar = remember { SnackbarHostState() }
    var lockedPromptTick by remember { mutableIntStateOf(0) }

    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) { merge(app.messages, library.messages, group.messages.map { it.resolve(context) }).collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(Unit) { group.created.collect { trip -> if (app.plan.value.toSharedTrip() == trip) app.clearPlan() } }
    LaunchedEffect(Unit) { app.lockedPrompts.collect { lockedPromptTick += 1 } }
    LaunchedEffect(Unit) {
        // Undo only covers the last change, so a newer one replaces the offer.
        app.tripChangesText.collectLatest { change ->
            val answer = snackbar.showSnackbar(
                change.resolve(context),
                actionLabel = resources.getString(R.string.app_undo).takeIf { app.canUndoTrip },
                duration = SnackbarDuration.Long,
            )
            if (answer == SnackbarResult.ActionPerformed) app.undoTrip()
        }
    }
    LaunchedEffect(openAccountPending) {
        if (openAccountPending) {
            tab = RideHudTab.SETTINGS
            settingsSub = SettingsSub.ACCOUNT
            library.consumeOpenAccountRequest()
        }
    }
    // Theme Studio and Map layers say whether the watch is in range, and nothing announces that while the app is open.
    LifecycleResumeEffect(Unit) {
        val checks = scope.launch {
            while (true) {
                app.refreshWatchLink()
                delay(WATCH_CHECK_MS)
            }
        }
        onPauseOrDispose { checks.cancel() }
    }
    LaunchedEffect(settingsSub) {
        if (settingsSub == SettingsSub.OFFLINE_MAPS) app.refreshRegions()
    }

    fun fineLocationRationale(): Boolean =
        activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.ACCESS_FINE_LOCATION)

    fun notificationRationale(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            activity != null &&
            ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val pending = pendingStart
        pendingStart = null
        // Re-read actual grant state so a notification-only prompt never resets fine location to false.
        val updated = readPhonePermissionState(context)
        permissionState = updated
        app.onLocationPermission(updated.fineLocationGranted)
        val locationRequested = results.containsKey(Manifest.permission.ACCESS_FINE_LOCATION)
        when {
            pending != null && updated.fineLocationGranted -> {
                app.startRide(pending.first, pending.second)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !updated.notificationsGranted) {
                    app.notify(resources.getString(R.string.app_notifications_off_notice))
                }
            }
            pending != null -> {
                if (resolvePermissionAction(false, true, fineLocationRationale()) == PermissionAction.OPEN_SETTINGS) {
                    showLocationSettingsDialog = true
                } else {
                    app.notify(resources.getString(R.string.app_location_required_notice))
                }
            }
            locationRequested && !updated.fineLocationGranted -> {
                app.notify(resources.getString(R.string.app_location_required_notice))
            }
        }
    }
    val pmtilesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(app::importRegion) }
    val customBasemapPmtilesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(app::importCustomBasemapPmtiles)
    }
    val gpxLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(library::importGpx) }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        uri?.let(library::exportPendingRide)
    }

    fun launchPermissions(perms: List<String>, fromRideStart: Boolean = false) {
        if (perms.isEmpty()) return
        if (Manifest.permission.ACCESS_FINE_LOCATION in perms) app.markLocationPermissionPrompted()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && Manifest.permission.POST_NOTIFICATIONS in perms) {
            app.markNotificationPermissionPrompted()
            if (shouldMarkRideNotificationPrompted(Build.VERSION.SDK_INT, fromRideStart, perms)) {
                rideNotificationPrompted = true
            }
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    fun requestLocationPermission() {
        val latest = readPhonePermissionState(context)
        permissionState = latest
        app.onLocationPermission(latest.fineLocationGranted)
        when (resolvePermissionAction(latest.fineLocationGranted, settings.locationPermissionPrompted, fineLocationRationale())) {
            PermissionAction.REQUEST_SYSTEM -> launchPermissions(
                listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
            PermissionAction.OPEN_SETTINGS -> showLocationSettingsDialog = true
            PermissionAction.NONE -> Unit
        }
    }

    fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val latest = readPhonePermissionState(context)
        permissionState = latest
        when (resolvePermissionAction(latest.notificationsGranted, settings.notificationPermissionPrompted, notificationRationale())) {
            PermissionAction.REQUEST_SYSTEM -> launchPermissions(listOf(Manifest.permission.POST_NOTIFICATIONS))
            PermissionAction.OPEN_SETTINGS -> openAppDetailsSettings(context)
            PermissionAction.NONE -> Unit
        }
    }

    // The foreground service is location-typed even for replays, and notifications keep ride status visible.
    fun startWithPermission(route: NavigationRoute, useLiveGps: Boolean) {
        // A replan only previews a route, so it must not ask for ride permissions.
        if (app.replanIfUnavailable(route)) return
        val latest = readPhonePermissionState(context)
        permissionState = latest
        app.onLocationPermission(latest.fineLocationGranted)
        val missing = rideStartPermissions(Build.VERSION.SDK_INT, latest, rideNotificationPrompted)
        if (missing.isEmpty()) {
            app.startRide(route, useLiveGps)
            return
        }
        if (!latest.fineLocationGranted &&
            resolvePermissionAction(false, settings.locationPermissionPrompted, fineLocationRationale()) == PermissionAction.OPEN_SETTINGS
        ) {
            showLocationSettingsDialog = true
            return
        }
        pendingStart = route to useLiveGps
        launchPermissions(missing, fromRideStart = true)
    }

    val startPlanned by rememberUpdatedState { route: NavigationRoute -> startWithPermission(route, true) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        // Android refuses to start a ride from the background, so the finished route waits on the map instead.
        app.readyToStart.collect { route -> if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) startPlanned(route) }
    }

    fun copyText(text: String, isSecret: Boolean = false) {
        val clip = ClipData.newPlainText("RideHud", text)
        // Keeps the keyboard and Android's own confirmation from showing it.
        if (isSecret) clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
        // Newer Android versions show their own confirmation.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) app.notify(resources.getString(R.string.app_copied))
    }

    LifecycleResumeEffect(Unit) {
        val latest = readPhonePermissionState(context)
        permissionState = latest
        app.onLocationPermission(latest.fineLocationGranted)
        onPauseOrDispose { }
    }
    // Ask once after the safety notice and auth gate for missing location and notification permissions.
    var askedStartupPermissions by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(settingsLoaded, settings.safetyNoticeAccepted, accountLoaded, account.authGateCompleted) {
        if (!settingsLoaded || !settings.safetyNoticeAccepted || !accountLoaded || !account.authGateCompleted || askedStartupPermissions) {
            return@LaunchedEffect
        }
        askedStartupPermissions = true
        val latest = readPhonePermissionState(context)
        permissionState = latest
        app.onLocationPermission(latest.fineLocationGranted)
        val startupMissing = requiredStartupPermissions(
            sdkInt = Build.VERSION.SDK_INT,
            state = latest,
            locationPrompted = settings.locationPermissionPrompted,
            notificationPrompted = settings.notificationPermissionPrompted,
        )
        launchPermissions(startupMissing)
    }

    fun openTab(target: RideHudTab) {
        tab = target
        if (target != RideHudTab.SETTINGS) settingsSub = null
    }

    fun openSettings(sub: SettingsSub?) {
        tab = RideHudTab.SETTINGS
        settingsSub = sub
    }

    fun useTheme(target: ThemeTarget, key: String) {
        if (target == ThemeTarget.PHONE) app.setBaseStyle(MapBaseStyle.OLED_STEALTH)
        app.selectTheme(target, key)
    }

    fun importGpx() = gpxLauncher.launch(arrayOf("application/gpx+xml", "application/xml", "text/xml", "application/octet-stream"))

    val regionSignIn = rememberRegionSignIn(signedIn = canDownloadRegions, onSignInScreen = settingsSub == SettingsSub.ACCOUNT) { regionIds, routeId ->
        app.downloadRegionsById(regionIds, routeId)
        openTab(RideHudTab.EXPLORE)
    }

    fun downloadRegions(entries: List<RegionCatalogEntry>, routeId: String? = null) {
        if (canDownloadRegions || !app.downloadServerConfigured) {
            app.downloadRegions(entries, routeId)
        } else {
            regionSignIn.ask(entries.map { it.regionId }, routeId)
        }
    }

    LaunchedEffect(tab) {
        if (tab != RideHudTab.EXPLORE && batterySaverActive) app.exitBatterySaver()
    }

    var batterySaverPromptDismissedForRide by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isNavigating) {
        if (!isNavigating) batterySaverPromptDismissedForRide = false
    }

    // Gate first-ride setup on actual movement (including movement observed while locked) so it never pops up at a later traffic stop.
    val actuallyMoving = RiderSafetyPolicy.isTextEntryLockedOut(tick?.speedKmh ?: 0) ||
        RiderSafetyPolicy.isMoving(currentFix, System.currentTimeMillis())
    LaunchedEffect(actuallyMoving) {
        if (isNavigating && actuallyMoving) {
            batterySaverPromptDismissedForRide = true
        }
    }

    val showAuthGate = settingsLoaded && settings.safetyNoticeAccepted && accountLoaded && !account.authGateCompleted
    val showBatterySaverPrompt = !showAuthGate && !showSafety && !regionSignIn.isAsking && !showLocationSettingsDialog &&
        !showPlans && !showStudioUpgradeDialog && tab == RideHudTab.EXPLORE && !exploreSearchOpen && !batterySaverActive &&
        BatterySaverPolicy.shouldShowFirstRidePrompt(
            settingsLoaded = settingsLoaded,
            safetyNoticeAccepted = settings.safetyNoticeAccepted,
            prompted = settings.batterySaverPrompted,
            dismissedForRide = rideHasMoved || batterySaverPromptDismissedForRide,
            isNavigating = isNavigating,
            isLocked = false,
            isMoving = actuallyMoving,
        )
    val useDarkStatusBarIcons = shouldUseDarkStatusBarIcons(
        onExploreMapSurface = !showAuthGate && tab == RideHudTab.EXPLORE && !exploreSearchOpen,
        appDarkTheme = isDarkTheme,
        mapSpec = mapSpec,
    )
    LaunchedEffect(useDarkStatusBarIcons) {
        onStatusBarDarkIconsChanged(useDarkStatusBarIcons)
    }

    // Show the login/guest gate once after the safety notice on fresh installs.
    if (showAuthGate) {
        AuthGateScreen(
            firebaseConfigured = account.firebaseConfigured,
            googleSignInConfigured = account.googleSignInConfigured,
            pendingVerification = pendingVerification,
            passwordReset = passwordReset,
            status = accountStatus,
            statusIsInfo = accountStatusIsInfo,
            busy = accountBusy,
            onSignInWithGoogle = { library.signInWithGoogle(context) },
            onSignIn = library::signInWithEmailPassword,
            onSignUp = library::signUpWithEmailPassword,
            onResendVerification = library::resendVerificationEmail,
            onCheckVerification = library::checkEmailVerification,
            onApplyVerificationCode = library::applyEmailVerificationCode,
            onCancelVerification = library::cancelEmailVerification,
            onOpenPasswordReset = library::openPasswordReset,
            onClosePasswordReset = library::closePasswordReset,
            onSendPasswordReset = library::sendPasswordReset,
            onVerifyPasswordResetCode = library::verifyPasswordResetCode,
            onConfirmPasswordReset = library::confirmPasswordReset,
            onContinueAsGuest = library::continueAsGuest,
        )
        return
    }

    // A share that arrives before the first-run notice waits behind it.
    val shareChecks = if (settingsLoaded && settings.safetyNoticeAccepted && accountLoaded) {
        // Null until checked, so a place is never planned before it is known whether that costs a request.
        var usesTrial by remember(incoming, incomingGpx, entitlement, account) { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(incoming, incomingGpx, entitlement, account) { usesTrial = app.routeUsesTrial() }
        ShareChecks(
            locked = motionLocked,
            ready = usesTrial != null,
            usesTrial = usesTrial == true,
        )
    } else {
        null
    }
    val activeIncomingStep = shareChecks?.let { incomingStep(incoming, it.locked, isNavigating, it.ready, it.usesTrial) } ?: IncomingStep.NONE
    // One question at a time.
    val asksAboutGpx = incoming == null && incomingGpx != null && shareChecks?.mayAsk == true
    val showGroupRide = shareChecks != null && (groupUi.screen != GroupScreen.NONE || groupUi.asksToLeave)
    val coversApp = shareChecks != null && groupUi.screen != GroupScreen.NONE
    val blockingUiOpen = isBlockingUiOpen(
        showSafety = showSafety,
        showSignInToDownload = regionSignIn.isAsking,
        showLocationSettingsDialog = showLocationSettingsDialog,
        showPlans = showPlans,
        savingTemplate = savingTemplate,
        showStudioUpgradeDialog = showStudioUpgradeDialog,
        showBatterySaverPrompt = showBatterySaverPrompt,
        showSupportPrompt = supportPrompt,
        incomingStep = activeIncomingStep,
        asksAboutGpx = asksAboutGpx,
        showGroupRide = showGroupRide,
    )

    BackHandler(enabled = tab != RideHudTab.EXPLORE || settingsSub != null) {
        if (settingsSub != null) settingsSub = null else openTab(RideHudTab.EXPLORE)
    }

    val listNameById = remember(placeLists, context, overrideTag) { placeLists.associate { it.id to it.displayName(context) } }
    val pinUis = pins.map { pin ->
        PinUi(
            id = pin.id,
            label = pin.label,
            subtitle = String.format(Locale.US, "%.4f, %.4f", pin.latitude, pin.longitude),
            point = pin.point,
            role = pin.role,
            listName = listNameById[pin.listId],
        )
    }
    val homePinUi = homePin?.let { pin ->
        PinUi(pin.id, pin.label, String.format(Locale.US, "%.4f, %.4f", pin.latitude, pin.longitude), pin.point, pin.role, listNameById[pin.listId])
    }
    val workPinUi = workPin?.let { pin ->
        PinUi(pin.id, pin.label, String.format(Locale.US, "%.4f, %.4f", pin.latitude, pin.longitude), pin.point, pin.role, listNameById[pin.listId])
    }
    val watch = WatchPresence.of(watchLink, studio)
    val showProBadgeForStudio = play && !entitlement.canEnterStudio(settings.studioHonorUnlocked)
    // The tabs would take the room an open sheet needs, and Back leads out of each of them.
    val hideBottomBar = tab == RideHudTab.EXPLORE && (isNavigating || plan.destination != null || plan.isLocating || place != null || nearby != null)

    val groupState = groupUi.ride
    // Not in the map's view of the ride: what follows the shared route, also after a reroute.
    val groupDirectionsId = rideRoute?.groupRouteId?.takeIf { isNavigating && it == (groupState as? GroupRideState.InRide)?.sharedRouteId }
    val rideLeft by NavigationService.rideLeft.collectAsStateWithLifecycle()
    val groupRide = groupState as? GroupRideState.InRide
    val groupShared = (groupRide?.route as? GroupRouteState.Ready)?.shared
    // Not read here, because it changes with every position and would draw the whole screen again.
    val groupSeen = remember(group) { group.seen }.collectAsStateWithLifecycle(GroupSeen())
    LaunchedEffect(permissionState.fineLocationGranted) { group.onPreciseLocation(permissionState.fineLocationGranted) }
    val groupPlace = remember(groupShared, groupRide?.regroup, groupDirectionsId, rideRoute, rideLeft, currentFix) {
        val route = rideRoute
        when {
            groupShared == null -> null
            // Other directions, such as those to the meeting point, say nothing about the line.
            isNavigating -> if (groupDirectionsId == null || route == null) null else groupShared.placeOf(route, rideLeft.on(route).meters)
            else -> currentFix?.let { groupShared.placeOf(it.point) }
        }
    }
    val groupLine by remember(groupRide, groupPlace, groupDirectionsId != null) {
        derivedStateOf { groupRide?.takeIf { groupDirectionsId != null }?.line(groupPlace, groupSeen.value.live) }
    }
    val groupSharing by remember(groupSeen) { derivedStateOf { groupSeen.value.sharing } }
    val groupPins = remember(groupRide, context) { { groupRide?.pins(groupSeen.value.live, context).orEmpty() } }
    val rideTogether: ((SharedTrip, String?, List<GeoPoint>) -> Unit)? = if (groupUi.isAvailable) {
        { trip, name, line -> if (app.mayUseControls()) group.rideTogether(trip, name, line) }
    } else {
        null
    }

    Scaffold(
        modifier = if (coversApp) Modifier.clearAndSetSemantics {} else Modifier,
        // Explore places its own snackbar above whichever sheet is open.
        snackbarHost = { if (tab != RideHudTab.EXPLORE && !coversApp) SnackbarHost(snackbar) },
        bottomBar = {
            if (!hideBottomBar) {
                RideHudNavigationBar(tab) { item ->
                    // Re-tapping Settings pops back to its root, like a standard M3 tab.
                    if (item == RideHudTab.SETTINGS && tab == RideHudTab.SETTINGS) settingsSub = null
                    openTab(item)
                }
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            // Explore stays composed under the other tabs so the MapLibre view and its camera survive tab switches.
            Box(modifier = if (tab == RideHudTab.EXPLORE) Modifier.fillMaxSize() else Modifier.fillMaxSize().clearAndSetSemantics {}) {
                ExploreScreen(
                    state = ExploreUiState(
                        settings = settings,
                        spec = mapSpec,
                        studio = studio,
                        watch = watch,
                        showProBadgeForStudio = showProBadgeForStudio,
                        entitlement = entitlement,
                        regionFiles = regionFiles,
                        viewCoverage = viewCoverage,
                        network = network,
                        mapPrompt = mapPrompt.prompt,
                        mapPromptRouteId = mapPrompt.routeId,
                        mapHttpClient = app.mapHttpClient,
                        plan = plan,
                        place = place,
                        isPlaceSaved = library.isSaved(place?.point),
                        nearby = nearby,
                        choosingStop = choosingStop,
                        editorStop = editorStop,
                        voiceOn = voiceOn,
                        isNavigating = isNavigating,
                        isFreeRoamActive = isFreeRoamActive,
                        rideRoute = rideRoute,
                        nextStop = nextStop,
                        tick = tick,
                        status = status,
                        pins = pinUis,
                        placeLists = placeLists,
                        homePin = homePinUi,
                        workPin = workPinUi,
                        account = accountSummary,
                        recoverable = recoverable,
                        isMotionLocked = motionLocked,
                        isPassengerUnlocked = passengerUnlocked,
                        lockedPromptTick = lockedPromptTick,
                        search = search,
                        currentFix = currentFix,
                        permissionState = permissionState,
                        sharedRequest = sharedRequest,
                        batterySaverActive = batterySaverActive,
                        batterySaverTone = batterySaverTone,
                        brightLatch = brightLatch,
                        batterySaverHudAccentHex = studio.activeTokens.hudAccent,
                        blockingUiOpen = blockingUiOpen,
                        onExploreTab = tab == RideHudTab.EXPLORE,
                        group = groupUi.cardText?.let {
                            GroupOnMap(it, groupUi.menuText ?: it, canLeave = groupState is GroupRideState.InRide || groupState is GroupRideState.Asked, directionsAreShared = groupDirectionsId != null,
                                line = groupLine, pins = groupPins.takeIf { groupDirectionsId != null } ?: { emptyList() },
                                sharing = groupSharing)
                        },
                    ),
                    actions = ExploreActions(
                        place = PlaceCommands(
                            onMapTap = { tap -> app.onMapTap(tap, pins.map { RouteStop(it.point, it.label) }) },
                            onMapLongPress = app::onMapLongPress,
                            onOpen = app::openPlace,
                            onClose = app::closePlace,
                            withLocated = app::withLocatedPlace,
                            onDirections = app::directionsToPlace,
                            onAddStop = app::addPlaceAsStop,
                            onGoInstead = app::goToPlaceInstead,
                            onSave = { label, point, listId, role -> library.savePin(label = label, point = point, listId = listId, role = role) },
                            onCopyCoordinates = { point -> copyText(OutgoingShare.coordinates(point)) },
                            onOpenNearby = app::openNearby,
                            onCloseNearby = app::closeNearby,
                        ),
                        trip = TripCommands(
                            onClear = app::closeTrip,
                            onLeave = app::leaveDirections,
                            onProfile = app::setRiderProfile,
                            onRideStyle = app::setRideStyle,
                            onAvoid = app::setRouteAvoid,
                            onOpenPlans = openPlans,
                            onPlanFromHere = app::planFromHere,
                            onChooseStop = app::chooseStop,
                            onFindStop = app::findStop,
                            onEditorStopHandled = app::clearEditorStop,
                            onRemoveStop = app::removeStop,
                            onEdit = app::editTrip,
                            onReverse = app::reverseTrip,
                            onSaveTemplate = {
                                when {
                                    mayAddTemplate -> if (app.mayUseControls()) savingTemplate = true
                                    play -> showPlans = true
                                    else -> library.notifyTemplatesFull()
                                }
                            },
                            templateNeedsPro = play && !mayAddTemplate,
                            onStart = { live -> plan.route?.let { startWithPermission(it, live) } },
                            onRideTogether = rideTogether?.let { share ->
                                { plan.toSharedTrip()?.let { share(it, plan.label?.takeUnless(::isDroppedPinLabel), plan.route?.takeUnless { plan.isRouting }?.geometry.orEmpty()) } }
                            },
                        ),
                        ride = RideCommands(
                            onEnd = app::endRide,
                            onSkipStop = app::skipStop,
                            onVoice = app::toggleVoice,
                            onEnterDim = app::enterBatterySaver,
                            onExitDim = app::exitBatterySaver,
                            onPassengerUnlock = app::setPassengerUnlocked,
                        ),
                        share = ShareActions(
                            onSend = { if (!shareText(context, it)) app.notify(resources.getString(R.string.app_no_share_app)) },
                            onCopy = { copyText(it.message(context)) },
                            onSendText = { title, text -> if (!shareText(context, title, text)) app.notify(resources.getString(R.string.app_no_share_app)) },
                            onCopyText = ::copyText,
                            onSendGpx = { trip -> scope.launch { if (!shareGpx(context, trip)) app.notify(resources.getString(R.string.app_gpx_send_failed)) } },
                        ),
                        layers = MapLayerActions(
                            onSelectTheme = ::useTheme,
                            onToggleCamera = { app.setCamera3d(!settings.camera3d) },
                            onToggleOverlay = app::toggleOverlay,
                            onApplyPreset = app::applyPreset,
                            onMirrorHazards = app::setMirrorHazards,
                            onOpenBasemaps = { openSettings(SettingsSub.BASEMAPS) },
                            onOpenStudio = { openSettings(SettingsSub.STUDIO) },
                        ),
                        mapPrompt = MapPromptActions(
                            onDownload = { downloadRegions(it, routeId = mapPrompt.routeId) },
                            onNotNow = app::snoozeMapPrompt,
                            onNeverAsk = app::stopMapPrompts,
                            onManageMaps = { openSettings(SettingsSub.OFFLINE_MAPS) },
                            onOpenPlans = openPlans,
                            onCancelDownload = app::cancelRegionDownload,
                            onResumeDownload = { id -> app.resumeRegionDownload(id, regionCatalog.regions.firstOrNull { it.regionId == id }) },
                            onHideDownload = app::hideDownloadProgress,
                        ),
                        onOpenAccount = { openSettings(SettingsSub.ACCOUNT) },
                        onMapViewport = app::onMapViewport,
                        onOpenSavedPlaces = {
                            savedTab = SavedTab.PLACES
                            // A journal with nothing new in it must not cover the places the rider asked for.
                            if (rides.none { it.id == journalDraft?.rideId && journalDraft?.changes(it) == true }) journalDraft = null
                            openTab(RideHudTab.SAVED)
                        },
                        onSearchQuery = app::search,
                        onSearchOnline = app::searchOnline,
                        onSearchResult = app::openSearchResult,
                        onClearSearch = app::clearSearch,
                        onPin = { pin -> app.openSaved(pin.point, pin.label) },
                        onSharedRequestHandled = { sharedRequest = null },
                        onResumeRecovered = { recoverable?.let { startWithPermission(it.toNavigationRoute(), it.useLiveGps) } },
                        onDiscardRecovered = app::discardRecovered,
                        onRequestLocationPermission = ::requestLocationPermission,
                        onRequestNotificationPermission = ::requestNotificationPermission,
                        onSearchOverlayVisibilityChanged = { exploreSearchOpen = it },
                        onOpenGroup = group::open,
                        onLeaveGroup = { group.askToLeave(true) },
                    ),
                    snackbar = { if (tab == RideHudTab.EXPLORE && !coversApp) SnackbarHost(snackbar) },
                    contentPadding = innerPadding,
                )
            }

            if (tab != RideHudTab.EXPLORE) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    when (tab) {
                        RideHudTab.SAVED -> SavedScreen(
                            tab = savedTab,
                            pins = pins,
                            placeLists = placeLists,
                            homePin = homePin,
                            workPin = workPin,
                            rides = rides,
                            units = settings.unitSystem,
                            syncLabel = if (account.isSignedIn || account.isGuest) {
                                account.syncBadge(context)
                            } else {
                                stringResource(R.string.account_badge_local_only)
                            },
                            actions = SavedActions(
                                onTab = { savedTab = it },
                                onOpenPin = { pin ->
                                    app.openSaved(pin.point, pin.label)
                                    openTab(RideHudTab.EXPLORE)
                                },
                                onRouteToPin = { pin ->
                                    app.planRouteTo(pin.point, pin.label)
                                    openTab(RideHudTab.EXPLORE)
                                },
                                onSetPinRole = library::setPinRole,
                                onMovePinToList = library::movePinToList,
                                onCreateList = library::createList,
                                onDeleteList = library::deleteList,
                                onRemovePin = library::removePin,
                                onDropPin = { openTab(RideHudTab.EXPLORE) },
                                onImportGpx = ::importGpx,
                                onExportRide = { id -> library.prepareExport(id)?.let(exportLauncher::launch) },
                                onRemoveRide = { if (app.mayUseControls()) library.removeRide(it) },
                                onOpenAccount = { openSettings(SettingsSub.ACCOUNT) },
                                onRecapSeen = app::offerSupport,
                                templates = TemplateActions(
                                    onPlan = { if (app.openTemplate(it)) openTab(RideHudTab.EXPLORE) },
                                    onRename = { id, name -> if (app.mayUseControls()) library.renameTemplate(id, name) },
                                    onDuplicate = { if (app.mayUseControls()) library.duplicateTemplate(it) },
                                    onDelete = { if (app.mayUseControls()) library.removeTemplate(it) },
                                    onOpenPlans = openPlans,
                                    onRideTogether = rideTogether?.let { share ->
                                        { template -> share(template.request(entitlement, settings.riderProfile) { SharedPoint(it).title() }.toSharedTrip(), template.name, emptyList()) }
                                    },
                                ),
                                packing = PackingActions(
                                    onAdd = { kind, label -> if (app.mayUseControls()) library.editPacking { add(kind, label) } },
                                    onRename = { kind, id, label -> if (app.mayUseControls()) library.editPacking { rename(kind, id, label) } },
                                    onRemove = { kind, id -> if (app.mayUseControls()) library.editPacking { remove(kind, id) } },
                                    onCheck = { kind, id, checked -> if (app.mayUseControls()) library.editPacking { setChecked(kind, id, checked) } },
                                    onUncheckAll = { kind -> if (app.mayUseControls()) library.editPacking { uncheckAll(kind) } },
                                    onReset = { kind -> if (app.mayUseControls()) library.editPacking { reset(kind) } },
                                    onUsed = app::offerSupport,
                                ),
                                onJournalDraft = { journalDraft = it },
                                onSaveJournal = { draft ->
                                    if (app.mayUseControls()) library.saveJournal(draft.rideId, RideJournal.cleanNote(draft.note), draft.allTags) {
                                        journalDraft = journalDraft.afterSaving(draft)
                                        app.offerSupport()
                                    }
                                },
                            ),
                            contentPadding = innerPadding,
                            ridesDroppedThrough = ridesDroppedThrough,
                            journalDraft = journalDraft,
                            packingLists = packingLists,
                            templates = templates.templates,
                            entitlement = entitlement,
                            locked = motionLocked,
                        )
                        RideHudTab.SETTINGS -> SettingsScreen(
                            sub = settingsSub,
                            settings = settings,
                            isDarkTheme = isDarkTheme,
                            account = accountSummary,
                            watchLink = watchLink,
                            diagnostics = SettingsDiagnostics(
                                liveTicks = tick?.sequenceNumber ?: 0L,
                                durableSnapshots = app.publishCount(),
                                cloudEvents = account.lastSyncEpochMs?.let {
                                    stringResource(R.string.app_cloud_events_last, RideHudFormat.clock(context, it))
                                } ?: stringResource(R.string.app_cloud_events_none),
                                regionCount = regions.size,
                                phoneThemeLabel = studio.phoneActiveTokens.label,
                                watchThemeLabel = studio.activeTokens.label,
                                showProBadgeForStudio = showProBadgeForStudio,
                                planName = stringResource(entitlement.tier.planNameRes()),
                            ),
                            actions = SettingsActions(
                                onOpenSub = { settingsSub = it },
                                onBack = { settingsSub = null },
                                onOpenStudio = { openSettings(SettingsSub.STUDIO) },
                                onOpenPlans = openPlans,
                                onImportGpx = ::importGpx,
                                onShowSafetyNotice = { showSafety = true },
                                onForceResync = app::forceWatchResync,
                                onRefreshWatch = app::refreshWatchLink,
                                onThemeMode = { mode -> app.setThemeMode(mode, systemDarkTheme) },
                                onSeed = app::setSeed,
                                onProfile = app::setRiderProfile,
                                onUnits = app::setUnitSystem,
                                onTts = app::setTts,
                                onMotionLockout = app::setMotionLockout,
                                onKeepScreenOn = app::setKeepScreenOn,
                                onRideOnLockScreen = app::setRideOnLockScreen,
                                onBatterySaverDelay = app::setBatterySaverDelay,
                                onBatterySaverLayout = app::setBatterySaverLayout,
                                onDimMapMotion = app::setDimMapMotion,
                                onPositionRate = app::setPositionRate.takeIf { groupUi.isAvailable },
                                onRiderLook = app::setRiderLook,
                                onHaptics = app::setHaptics,
                                onMirrorHazards = app::setMirrorHazards,
                                onWatchFreeRoamMap = { enabled ->
                                    if (enabled && !permissionState.fineLocationGranted) {
                                        requestLocationPermission()
                                    }
                                    app.setWatchFreeRoamMap(enabled)
                                },
                                onDeveloperReplay = app::setDeveloperReplayEnabled,
                                onHudStyle = app::setHudStyle,
                                onCamera3d = app::setCamera3d,
                                onRequestLocationPermission = ::requestLocationPermission,
                                onRequestNotificationPermission = ::requestNotificationPermission,
                                onOpenBatterySettings = { openBatteryOptimizationSettings(context) },
                                onLanguage = { language -> AppLocales.apply(context, language, activity) },
                                onVoiceTest = app::testHelmetAudio,
                            ),
                            contentPadding = innerPadding,
                            permissionState = permissionState,
                            currentLanguage = currentLanguage,
                            voiceTest = audioTest,
                            accountContent = {
                                val savedPlacesText = pluralStringResource(R.plurals.app_saved_places_count, pins.size, pins.size)
                                val savedListsText = pluralStringResource(R.plurals.app_saved_lists_count, placeLists.size, placeLists.size)
                                val unitsLabel = stringResource(
                                    if (settings.unitSystem == UnitSystem.IMPERIAL) R.string.settings_units_imperial else R.string.settings_units_metric,
                                )
                                AccountScreen(
                                    account = account,
                                    pendingVerification = pendingVerification,
                                    passwordReset = passwordReset,
                                    scopeDetails = mapOf(
                                        SyncScope.SAVED_PINS_ROUTES to stringResource(R.string.app_scope_saved_detail, savedPlacesText, savedListsText),
                                        SyncScope.THEMES_LAYERS to stringResource(
                                            R.string.app_scope_themes_detail,
                                            studio.phoneActiveTokens.label,
                                            studio.activeTokens.label,
                                        ),
                                        SyncScope.RIDER_WATCH_PREFS to stringResource(
                                            R.string.app_scope_prefs_detail,
                                            RideHudFormat.hudStyle(context, settings.hudStyle),
                                            unitsLabel,
                                        ),
                                        SyncScope.RIDE_HISTORY to stringResource(R.string.app_scope_rides_detail),
                                    ),
                                    status = accountStatus,
                                    statusIsInfo = accountStatusIsInfo,
                                    busy = accountBusy,
                                    actions = AccountActions(
                                        onSignInWithGoogle = { library.signInWithGoogle(context) },
                                        onSignInEmailPassword = library::signInWithEmailPassword,
                                        onSignUpEmailPassword = library::signUpWithEmailPassword,
                                        onResendVerification = library::resendVerificationEmail,
                                        onCheckVerification = library::checkEmailVerification,
                                        onApplyVerificationCode = library::applyEmailVerificationCode,
                                        onCancelVerification = library::cancelEmailVerification,
                                        onOpenPasswordReset = library::openPasswordReset,
                                        onClosePasswordReset = library::closePasswordReset,
                                        onSendPasswordReset = library::sendPasswordReset,
                                        onVerifyPasswordResetCode = library::verifyPasswordResetCode,
                                        onConfirmPasswordReset = library::confirmPasswordReset,
                                        onContinueAsGuest = library::continueAsGuest,
                                        onSignOut = library::signOut,
                                        onDeleteAccount = library::deleteAccount,
                                        onDeleteAccountWithGoogle = { library.deleteAccountWithGoogle(context) },
                                        onClearStatus = library::clearAccountStatus,
                                        onSyncNow = library::syncNow,
                                        onAutoSync = library::setAutoSync,
                                        onScope = library::setScope,
                                    ),
                                    groupContent = { if (groupUi.isAvailable) BlockedRidersRow(group::openBlockedRiders) },
                                )
                            },
                            offlineMapsContent = {
                                OfflineMapsContent(
                                    state = OfflineMapsUiState(
                                        regions = regions,
                                        catalog = regionCatalog,
                                        catalogLoading = catalogLoading,
                                        downloads = regionDownloads,
                                        entitlement = entitlement,
                                        wifiOnlyDownloads = wifiOnlyDownloads,
                                        suggestMaps = settings.suggestMaps,
                                        mapPromptSnoozedUntilMs = settings.mapPromptSnoozedUntilMs,
                                    ),
                                    actions = OfflineMapsActions(
                                        onDeleteRegion = app::deleteRegion,
                                        onImportRegion = { pmtilesLauncher.launch(arrayOf("application/octet-stream", "application/vnd.pmtiles", "*/*")) },
                                        onRefreshCatalog = app::refreshCatalog,
                                        onDownloadRegion = { downloadRegions(listOf(it)) },
                                        onPauseDownload = app::pauseRegionDownload,
                                        onResumeDownload = app::resumeRegionDownload,
                                        onOpenPlans = openPlans,
                                        onRetryDownload = app::retryRegionDownload,
                                        onCancelDownload = app::cancelRegionDownload,
                                        onWifiOnlyDownloads = app::setWifiOnlyDownloads,
                                        onSuggestMaps = app::setSuggestMaps,
                                    ),
                                )
                            },
                            basemapsContent = {
                                CustomBasemapsContent(
                                    basemap = settings.basemap,
                                    onApply = app::setBasemap,
                                    onImportCustomPmtiles = {
                                        customBasemapPmtilesLauncher.launch(arrayOf("application/octet-stream", "application/vnd.pmtiles", "*/*"))
                                    },
                                    onOpenOfflineMaps = { openSettings(SettingsSub.OFFLINE_MAPS) },
                                )
                            },
                            studioContent = {
                                StudioScreen(
                                    studio = studio,
                                    watch = watch,
                                    baseStyle = settings.mapBaseStyle,
                                    hudStyle = settings.hudStyle,
                                    canEdit = entitlement.canEnterStudio(settings.studioHonorUnlocked),
                                    draft = studioDraft,
                                    actions = StudioActions(
                                        onUse = ::useTheme,
                                        onUseBoth = { key ->
                                            app.setBaseStyle(MapBaseStyle.OLED_STEALTH)
                                            app.selectThemeOnBoth(key)
                                        },
                                        onSaveNew = { draft, name, onSaved ->
                                            if (draft.target == ThemeTarget.PHONE) app.setBaseStyle(MapBaseStyle.OLED_STEALTH)
                                            app.saveNewTheme(draft.tokens, name, draft.target, onSaved)
                                        },
                                        onSaveChanges = { draft, onSaved -> app.saveThemeChanges(draft.tokens, onSaved) },
                                        onDelete = app::deleteCustomTheme,
                                        onAskToUpgrade = { showStudioUpgradeDialog = true },
                                        onDraft = { studioDraft = it },
                                    ),
                                    contentPadding = innerPadding,
                                    onBack = { settingsSub = null },
                                )
                            },
                        )
                        RideHudTab.EXPLORE -> Unit
                    }
                }
            }
        }
    }

    // Leaving the account or the maps brings the group's page back. A download can ask the rider to sign in on the way.
    LaunchedEffect(groupUi.away, tab, settingsSub) {
        val isThere = tab == RideHudTab.SETTINGS && when (groupUi.away) {
            GroupErrand.ACCOUNT -> settingsSub == SettingsSub.ACCOUNT
            else -> settingsSub == SettingsSub.OFFLINE_MAPS || settingsSub == SettingsSub.ACCOUNT
        }
        if (groupUi.away != null && !isThere) group.comeBack()
    }
    // Only for the time the page is open, because outside directions nothing else remembers it.
    var groupPassenger by remember(groupUi.isOpen) { mutableStateOf(false) }
    val groupLocked = if (isNavigating) motionLocked else riderMoving && settings.motionLockout && !groupPassenger
    val groupMoving = riderMoving || actuallyMoving
    val groupMotion = RiderMotion(
        speedKmh = riderSpeedKmh(tick, isNavigating, currentFix, System.currentTimeMillis()),
        hasDirections = isNavigating,
        isLocked = groupLocked,
        canLock = settings.motionLockout && !(if (isNavigating) passengerUnlocked else groupPassenger),
    )
    RiderMotionEffect(groupMotion, group::onMotion, group::onHidden)
    if (shareChecks != null) {
        GroupRideScreens(
            ui = groupUi,
            phone = GroupPhone(
                units = settings.unitSystem,
                isLocked = groupLocked,
                isMoving = groupMoving,
                position = currentFix?.point,
                directionsRouteId = groupDirectionsId,
                line = groupPlace,
                regions = regionCatalog.regions.filter { entry -> regions.none { it.regionId == entry.regionId } },
                loadingRegions = regionDownloads.values.filter { it.isActive }.mapTo(HashSet()) { it.regionId },
                sellsPlans = play,
                hasPreciseLocation = permissionState.fineLocationGranted,
                riderLook = settings.riderLook,
                positionRate = settings.positionRate,
            ),
            actions = group.actions().copy(
                onRiderLook = app::setRiderLook,
                onPositionRate = app::setPositionRate,
                onDownloadMap = { downloadRegions(listOf(it)) },
                onManageMaps = {
                    openSettings(SettingsSub.OFFLINE_MAPS)
                    group.goAway(GroupErrand.MAPS)
                },
                onOpenPlans = { openPlans?.invoke() },
                onShareTrip = {
                    val trip = groupUi.create?.trip?.toOutgoingShare()
                    if (trip != null && !shareText(context, trip)) app.notify(resources.getString(R.string.app_no_share_app))
                },
                onSignIn = {
                    openSettings(SettingsSub.ACCOUNT)
                    group.goAway(GroupErrand.ACCOUNT)
                },
                onSendLink = { link -> if (!shareText(context, resources.getString(R.string.group_card_title), link)) app.notify(resources.getString(R.string.app_no_share_app)) },
                onCopyLink = { copyText(it, isSecret = true) },
                onStartRiding = {
                    if (groupShared != null) {
                        val route = groupShared.route
                        app.clearPlan()
                        group.close()
                        openTab(RideHudTab.EXPLORE)
                        startWithPermission(route.copy(groupRouteId = route.routeId), true)
                    }
                },
                onDirectionsTo = {
                    group.close()
                    openTab(RideHudTab.EXPLORE)
                    app.planRouteTo(it.point, it.label.ifBlank { null }, startNow = true)
                },
                onLeaveAndEndRide = { group.leaveAndEndDirections(app::stopRide) },
                onReport = { reference, name ->
                    if (!reportRider(context, name, reference)) app.notify(resources.getString(R.string.group_report_no_mail, FirebaseAuthRestClient.SUPPORT_EMAIL))
                },
                onPassenger = { if (isNavigating) app.setPassengerUnlocked(true) else groupPassenger = true },
                onAllowLocation = ::requestLocationPermission,
            ),
            seen = { groupSeen.value },
            routeMap = { shared, use, modifier ->
                val pick = use as? MapPick
                val choice = use as? MapChoice
                val route = shared?.route
                Box(modifier) {
                    MapLibreHudView(
                        regionFiles = regionFiles,
                        spec = if (choice == null) mapSpec else mapSpec.copy(camera3d = false),
                        routeGeometry = choice?.line ?: route?.geometry.orEmpty(),
                        destinationPin = route?.geometry?.last(),
                        savedPins = emptyList(),
                        stopPins = route?.stops.orEmpty().map { it.point },
                        resultPins = choice?.pins.orEmpty(),
                        selectedPin = if (use == null) shared?.meetingPoint?.point else choice?.chosen ?: pick?.chosen,
                        onMapClick = choice?.onTap ?: pick?.let { { tap -> it.onTap(tap.place?.point ?: tap.point, tap.place?.name ?: tap.roadName) } },
                        onUserPannedMap = { choice?.onMoved?.invoke() },
                        rider = if (use is MapLook || choice != null) currentFix?.let { RiderMarker(it.point, it.bearingDegrees) } else null,
                        riderPins = groupPins.takeIf { use is MapLook } ?: { emptyList() },
                        riderPinStyle = RiderPinStyle(settings.riderLook),
                        followRider = false,
                        focus = choice?.aim?.at ?: (use as? MapLook)?.at.orEmpty(),
                        focusRequests = choice?.aim?.request ?: 0,
                        keepsView = choice != null,
                        cameraPadding = PaddingValues(top = 24.dp, bottom = 24.dp),
                        onMapLongClick = {},
                        httpClient = app.mapHttpClient,
                        overOtherMap = true,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(Modifier.align(Alignment.BottomStart).padding(8.dp)) { AttributionPill(settings.basemap.attributionLabel(emptyList())) }
                }
            },
            snackbar = { SnackbarHost(snackbar) },
        )
    }

    val blockedRiders by group.blockedRiders.collectAsStateWithLifecycle()
    blockedRiders?.let { BlockedRidersSheet(it, group::unblock, group::openBlockedRiders, group::closeBlockedRiders) }

    if (shareChecks != null) {
        IncomingLocationHandler(
            shared = incoming,
            step = activeIncomingStep,
            actions = IncomingLocationActions(
                onOpen = { shared ->
                    openTab(RideHudTab.EXPLORE)
                    when (shared) {
                        is SharedLocation.Place -> {
                            if (isNavigating) app.stopRide()
                            app.planShared(shared)
                            sharedRequest = SharedRequest.PLAN
                        }
                        is SharedLocation.Named -> {
                            app.clearPlan()
                            app.search(shared.query)
                            sharedRequest = SharedRequest.SEARCH
                        }
                        else -> Unit
                    }
                },
                onSave = { library.savePin(label = it.title(), point = it.point) },
                onNotify = app::notify,
                onDone = app::consumeIncomingLocation,
            ),
        )
        if (incoming == null) {
            IncomingGpxHandler(
                document = incomingGpx,
                checks = shareChecks,
                navigating = isNavigating,
                onPlan = { trip ->
                    openTab(RideHudTab.EXPLORE)
                    if (isNavigating) app.stopRide()
                    app.planGpx(trip)
                    sharedRequest = SharedRequest.PLAN
                },
                onSave = library::savePlacesFrom,
                onNotify = app::notify,
                onDone = library::consumeIncomingGpx,
            )
        }
    }

    if ((settingsLoaded && !settings.safetyNoticeAccepted) || showSafety) {
        AlertDialog(
            onDismissRequest = { if (settings.safetyNoticeAccepted) showSafety = false },
            title = { Text(stringResource(R.string.app_safety_dialog_title)) },
            text = { DialogText(stringResource(R.string.app_safety_dialog_body)) },
            confirmButton = {
                Button(onClick = {
                    showSafety = false
                    if (!settings.safetyNoticeAccepted) app.acceptSafetyNotice()
                }) { Text(stringResource(R.string.app_safety_dialog_confirm)) }
            },
        )
    }
    if (regionSignIn.isAsking && regionSignIn.regionIds.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { regionSignIn.isAsking = false },
            title = { Text(stringResource(R.string.app_sign_in_download_title)) },
            text = { DialogText(stringResource(R.string.app_sign_in_download_body, joinWithAnd(context, regionSignIn.regionIds.map(app::regionName)))) },
            confirmButton = {
                Button(onClick = {
                    openSettings(SettingsSub.ACCOUNT)
                    regionSignIn.isAsking = false
                }) { Text(stringResource(R.string.app_sign_in_download_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { regionSignIn.isAsking = false }) { Text(stringResource(R.string.app_sign_in_download_dismiss)) }
            },
        )
    }
    LaunchedEffect(motionLocked, plan.destination == null) {
        if (motionLocked || plan.destination == null) savingTemplate = false
    }
    if (savingTemplate) {
        val start = plan.knownStart(stringResource(R.string.trip_reverse_start_label))
        TemplateNameDialog(
            title = stringResource(R.string.template_save),
            initialName = plan.label?.takeUnless(::isDroppedPinLabel).orEmpty(),
            fixedStartText = plan.start?.let { stringResource(R.string.template_fixed_start, it.title()) }
                ?: start?.let { stringResource(R.string.template_fixed_start_here) },
            startsFixed = plan.start != null,
            onSave = { name, fixed ->
                savingTemplate = false
                if (app.mayUseControls()) plan.toTemplate(name, start.takeIf { fixed })?.let(library::saveTemplate)
            },
            onDismiss = { savingTemplate = false },
        )
    }
    if (showStudioUpgradeDialog && entitlement.hasAccess(ProFeature.THEME_STUDIO)) {
        LaunchedEffect(Unit) {
            showPlans = false
            showStudioUpgradeDialog = false
            openSettings(SettingsSub.STUDIO)
        }
    } else if (showPlans && play) {
        UpgradeDialog(entitlement, upgrade, onDismiss = { showPlans = false })
    } else if (showStudioUpgradeDialog) {
        StudioUpgradeDialog(
            onDismiss = { showStudioUpgradeDialog = false },
            onUpgrade = openPlans,
            onContinueWithoutUpgrading = {
                showStudioUpgradeDialog = false
                app.unlockStudioHonor()
                openSettings(SettingsSub.STUDIO)
            },
        )
    } else if (supportPrompt) {
        SupportPromptDialog(
            onSeePro = {
                app.closeSupportPrompt()
                showPlans = true
            },
            onContinueFree = app::continueFree,
            onDismiss = app::closeSupportPrompt,
        )
    }
    if (showLocationSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showLocationSettingsDialog = false },
            title = { Text(stringResource(R.string.app_location_settings_title)) },
            text = { DialogText(stringResource(R.string.app_location_settings_body)) },
            confirmButton = {
                Button(onClick = {
                    showLocationSettingsDialog = false
                    openAppDetailsSettings(context)
                }) { Text(stringResource(R.string.app_location_settings_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showLocationSettingsDialog = false }) { Text(stringResource(R.string.common_cancel)) }
            },
        )
    }
    if (showBatterySaverPrompt) {
        BatterySaverPromptDialog(
            initialLayout = settings.batterySaverLayout,
            onTurnOn = { delay, layout -> app.completeBatterySaverPrompt(delay, layout) },
            onNotNow = { app.completeBatterySaverPrompt(BatterySaverDelay.OFF, settings.batterySaverLayout) },
        )
    }
}

@Composable
internal fun RideHudNavigationBar(tab: RideHudTab, onTab: (RideHudTab) -> Unit) {
    NavigationBar {
        RideHudTab.entries.forEach { item ->
            NavigationBarItem(
                selected = tab == item,
                onClick = { onTab(item) },
                icon = { Icon(item.icon, contentDescription = null) },
                label = { Text(stringResource(item.titleRes)) },
            )
        }
    }
}

internal fun isBlockingUiOpen(
    showSafety: Boolean = false,
    showSignInToDownload: Boolean = false,
    showLocationSettingsDialog: Boolean = false,
    showPlans: Boolean = false,
    savingTemplate: Boolean = false,
    showStudioUpgradeDialog: Boolean = false,
    showBatterySaverPrompt: Boolean = false,
    showSupportPrompt: Boolean = false,
    incomingStep: IncomingStep = IncomingStep.NONE,
    asksAboutGpx: Boolean = false,
    showGroupRide: Boolean = false,
): Boolean = showSafety || showSignInToDownload || showLocationSettingsDialog ||
    showPlans || savingTemplate || showStudioUpgradeDialog || showBatterySaverPrompt || showSupportPrompt || incomingStep.showsDialog() || asksAboutGpx || showGroupRide
