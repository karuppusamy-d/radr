package com.radr.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radr.app.data.account.SyncScope
import com.radr.app.data.entitlement.DistributionChannel
import com.radr.app.data.entitlement.ProFeature
import com.radr.app.data.map.catalog.RegionCatalogEntry
import com.radr.app.data.settings.BatterySaverDelay
import com.radr.app.data.settings.MapBaseStyle
import com.radr.app.data.settings.ThemeTarget
import com.radr.app.data.share.OutgoingShare
import com.radr.app.data.share.SharedLocation
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.RiderSafetyPolicy
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.explore.ExploreActions
import com.radr.app.ui.explore.ExploreScreen
import com.radr.app.ui.explore.ExploreUiState
import com.radr.app.ui.explore.MapLayerActions
import com.radr.app.ui.explore.MapPromptActions
import com.radr.app.ui.explore.PinUi
import com.radr.app.ui.explore.PlaceCommands
import com.radr.app.ui.explore.RideCommands
import com.radr.app.ui.explore.ShareActions
import com.radr.app.ui.explore.SharedRequest
import com.radr.app.ui.explore.TripCommands
import com.radr.app.ui.ride.BatterySaverPolicy
import com.radr.app.ui.ride.BatterySaverPromptDialog
import com.radr.app.ui.ride.BatterySaverTone
import com.radr.app.ui.ride.BrightTurnLatch
import com.radr.app.ui.saved.SavedActions
import com.radr.app.ui.saved.SavedScreen
import com.radr.app.ui.saved.SavedTab
import com.radr.app.ui.settings.AccountActions
import com.radr.app.ui.settings.AccountScreen
import com.radr.app.ui.settings.AuthGateScreen
import com.radr.app.ui.settings.CustomBasemapsContent
import com.radr.app.ui.settings.OfflineMapsActions
import com.radr.app.ui.settings.OfflineMapsContent
import com.radr.app.ui.settings.OfflineMapsUiState
import com.radr.app.ui.settings.SettingsActions
import com.radr.app.ui.settings.SettingsDiagnostics
import com.radr.app.ui.settings.SettingsScreen
import com.radr.app.ui.settings.SettingsSub
import com.radr.app.ui.studio.StudioActions
import com.radr.app.ui.studio.StudioDraft
import com.radr.app.ui.studio.StudioScreen
import com.radr.app.ui.studio.StudioUpgradeDialog
import com.radr.app.ui.studio.WatchPresence
import com.radr.app.ui.upgrade.UpgradeDialog
import com.radr.app.ui.upgrade.UpgradeUiState
import com.radr.app.ui.upgrade.canEnterStudio
import com.radr.app.ui.upgrade.planName
import com.radr.core.protocol.UnitSystem
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

enum class RadrTab(val title: String, val icon: ImageVector) {
    EXPLORE("Explore", RadrIcons.Map),
    SAVED("Saved", RadrIcons.Bookmark),
    SETTINGS("Settings", RadrIcons.Settings),
}

// Long enough for a first fix in the open, short enough not to look stuck under a roof.
private const val FIRST_FIX_WAIT_MS = 5_000L
private const val WATCH_CHECK_MS = 5_000L

private const val SAFETY_TEXT = "Keep your eyes on the road and obey all traffic laws. Set destinations only while parked; address entry locks automatically at speeds >= 8 km/h."

@Composable
fun RadrApp(
    app: RadrAppViewModel,
    library: LibraryViewModel,
    isDarkTheme: Boolean = true,
    systemDarkTheme: Boolean = true,
    upgrade: UpgradeUiState = UpgradeUiState(),
    batterySaverActive: Boolean = false,
    batterySaverTone: BatterySaverTone = BatterySaverTone.DIMMED,
    brightLatch: BrightTurnLatch = BrightTurnLatch(),
    onStatusBarDarkIconsChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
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
    val status by app.statusSummary.collectAsStateWithLifecycle()
    val plan by app.plan.collectAsStateWithLifecycle()
    val search by app.search.collectAsStateWithLifecycle()
    val place by app.place.collectAsStateWithLifecycle()
    val nearby by app.nearby.collectAsStateWithLifecycle()
    val choosingStop by app.choosingStop.collectAsStateWithLifecycle()
    val voiceOn by app.voiceOn.collectAsStateWithLifecycle()
    val motionLocked by app.isMotionLocked.collectAsStateWithLifecycle()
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
    val account by library.account.collectAsStateWithLifecycle()
    val accountLoaded by library.accountLoaded.collectAsStateWithLifecycle()
    val accountSummary by library.accountSummary.collectAsStateWithLifecycle()
    val accountStatus by library.accountStatus.collectAsStateWithLifecycle()
    val accountStatusIsInfo by library.accountStatusIsInfo.collectAsStateWithLifecycle()
    val accountBusy by library.busy.collectAsStateWithLifecycle()
    val pendingVerification by library.pendingVerification.collectAsStateWithLifecycle()
    val passwordReset by library.passwordReset.collectAsStateWithLifecycle()
    val incoming by app.incomingLocation.collectAsStateWithLifecycle()
    val incomingGpx by library.incomingGpx.collectAsStateWithLifecycle()
    val nextStop by app.nextStop.collectAsStateWithLifecycle()
    val openAccountPending by library.openAccountPending.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableStateOf(RadrTab.EXPLORE) }
    var settingsSub by rememberSaveable { mutableStateOf<SettingsSub?>(null) }
    var savedTab by rememberSaveable { mutableStateOf(SavedTab.PLACES) }
    var exploreSearchOpen by rememberSaveable { mutableStateOf(false) }
    var sharedRequest by rememberSaveable { mutableStateOf<SharedRequest?>(null) }
    var showSafety by rememberSaveable { mutableStateOf(false) }
    var showPlans by rememberSaveable { mutableStateOf(false) }
    val play = entitlement.channel == DistributionChannel.PLAY
    val openPlans: (() -> Unit)? = if (play) ({ showPlans = true }) else null
    var showStudioUpgradeDialog by rememberSaveable { mutableStateOf(false) }
    // Kept here, so looking at another tab does not lose the colours being edited.
    var studioDraft by rememberSaveable(stateSaver = StudioDraft.Saver) { mutableStateOf<StudioDraft?>(null) }
    var showLocationSettingsDialog by rememberSaveable { mutableStateOf(false) }
    // The region a guest asked for; the download starts once they are signed in.
    var pendingDownloadId by rememberSaveable { mutableStateOf<String?>(null) }
    var showSignInToDownload by rememberSaveable { mutableStateOf(false) }
    var rideNotificationPrompted by rememberSaveable { mutableStateOf(false) }
    var pendingStart by remember { mutableStateOf<Pair<NavigationRoute, Boolean>?>(null) }
    var permissionState by remember { mutableStateOf(readPhonePermissionState(context)) }
    val activity = remember(context) { findActivity(context) }
    val snackbar = remember { SnackbarHostState() }

    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) { merge(app.messages, library.messages).collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(Unit) {
        // Undo only covers the last change, so a newer one replaces the offer.
        app.tripChanges.collectLatest { change ->
            val answer = snackbar.showSnackbar(change, actionLabel = "Undo".takeIf { app.canUndoTrip }, duration = SnackbarDuration.Long)
            if (answer == SnackbarResult.ActionPerformed) app.undoTrip()
        }
    }
    LaunchedEffect(openAccountPending) {
        if (openAccountPending) {
            tab = RadrTab.SETTINGS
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
                    app.notify("Notifications are off; active ride status may be hidden.")
                }
            }
            pending != null -> {
                if (resolvePermissionAction(false, true, fineLocationRationale()) == PermissionAction.OPEN_SETTINGS) {
                    showLocationSettingsDialog = true
                } else {
                    app.notify("Precise location is required for your position and turn-by-turn navigation.")
                }
            }
            locationRequested && !updated.fineLocationGranted -> {
                app.notify("Precise location is required for your position and turn-by-turn navigation.")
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

    fun copyText(text: String) {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Radr", text))
        // Newer Android versions show their own confirmation.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) app.notify("Copied")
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

    fun openTab(target: RadrTab) {
        tab = target
        if (target != RadrTab.SETTINGS) settingsSub = null
    }

    fun openSettings(sub: SettingsSub?) {
        tab = RadrTab.SETTINGS
        settingsSub = sub
    }

    fun useTheme(target: ThemeTarget, key: String) {
        if (target == ThemeTarget.PHONE) app.setBaseStyle(MapBaseStyle.OLED_STEALTH)
        app.selectTheme(target, key)
    }

    fun importGpx() = gpxLauncher.launch(arrayOf("application/gpx+xml", "application/xml", "text/xml", "application/octet-stream"))

    fun downloadRegion(entry: RegionCatalogEntry) {
        if (canDownloadRegions || !app.downloadServerConfigured) {
            app.downloadRegion(entry)
        } else {
            pendingDownloadId = entry.regionId
            showSignInToDownload = true
        }
    }

    LaunchedEffect(canDownloadRegions, pendingDownloadId) {
        val regionId = pendingDownloadId
        if (canDownloadRegions && regionId != null) {
            pendingDownloadId = null
            showSignInToDownload = false
            app.downloadRegionById(regionId)
            openTab(RadrTab.EXPLORE)
        }
    }
    // Leaving the sign-in screen drops the request, so a later sign-in never starts a forgotten download.
    LaunchedEffect(tab, settingsSub, showSignInToDownload) {
        if (!showSignInToDownload && settingsSub != SettingsSub.ACCOUNT) pendingDownloadId = null
    }

    LaunchedEffect(tab) {
        if (tab != RadrTab.EXPLORE && batterySaverActive) app.exitBatterySaver()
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
    val showBatterySaverPrompt = !showAuthGate && !showSafety && !showSignInToDownload && !showLocationSettingsDialog &&
        !showPlans && !showStudioUpgradeDialog && tab == RadrTab.EXPLORE && !exploreSearchOpen && !batterySaverActive &&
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
        onExploreMapSurface = !showAuthGate && tab == RadrTab.EXPLORE && !exploreSearchOpen,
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
        // Under a roof the last fix keeps its riding speed, so look again once it is too old to trust. The ride speed expires in NavigationService.
        var fixesStopped by remember(currentFix) { mutableStateOf(false) }
        LaunchedEffect(currentFix) {
            delay(RiderSafetyPolicy.FIX_MAX_AGE_MS + 1)
            fixesStopped = true
        }
        val sharedAt = remember(incoming, incomingGpx) { System.currentTimeMillis() }
        var waitedForFix by remember(incoming, incomingGpx) { mutableStateOf(false) }
        // Null until checked, so a place is never planned before it is known whether that costs a request.
        var usesTrial by remember(incoming, incomingGpx, entitlement, account) { mutableStateOf<Boolean?>(null) }
        LaunchedEffect(incoming, incomingGpx) {
            delay(FIRST_FIX_WAIT_MS)
            waitedForFix = true
        }
        LaunchedEffect(incoming, incomingGpx, entitlement, account) { usesTrial = app.routeUsesTrial() }
        val awaitingPosition = settings.motionLockout && permissionState.fineLocationGranted &&
            awaitingPosition(currentFix, sharedAt, waitedForFix)
        ShareChecks(
            // Speed from the ride alone misses a rider who is moving without a route.
            moving = motionLocked || (settings.motionLockout && !fixesStopped && RiderSafetyPolicy.isMoving(currentFix, System.currentTimeMillis())),
            ready = !awaitingPosition && usesTrial != null,
            usesTrial = usesTrial == true,
        )
    } else {
        null
    }
    val activeIncomingStep = shareChecks?.let { incomingStep(incoming, it.moving, isNavigating, it.ready, it.usesTrial) } ?: IncomingStep.NONE
    // One question at a time.
    val asksAboutGpx = incoming == null && incomingGpx != null && shareChecks?.mayAsk == true
    val blockingUiOpen = isBlockingUiOpen(
        showSafety = showSafety,
        showSignInToDownload = showSignInToDownload,
        showLocationSettingsDialog = showLocationSettingsDialog,
        showPlans = showPlans,
        showStudioUpgradeDialog = showStudioUpgradeDialog,
        showBatterySaverPrompt = showBatterySaverPrompt,
        incomingStep = activeIncomingStep,
        asksAboutGpx = asksAboutGpx,
    )

    BackHandler(enabled = tab != RadrTab.EXPLORE || settingsSub != null) {
        if (settingsSub != null) settingsSub = null else openTab(RadrTab.EXPLORE)
    }

    val listNameById = remember(placeLists) { placeLists.associate { it.id to it.name } }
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
    val hideBottomBar = tab == RadrTab.EXPLORE && (isNavigating || plan.destination != null || plan.isLocating || place != null || nearby != null)

    Scaffold(
        // Explore places its own snackbar above whichever sheet is open.
        snackbarHost = { if (tab != RadrTab.EXPLORE) SnackbarHost(snackbar) },
        bottomBar = {
            if (!hideBottomBar) {
                NavigationBar {
                    RadrTab.entries.forEach { item ->
                        NavigationBarItem(
                            selected = tab == item,
                            onClick = {
                                // Re-tapping Settings pops back to its root, like a standard M3 tab.
                                if (item == RadrTab.SETTINGS && tab == RadrTab.SETTINGS) settingsSub = null
                                openTab(item)
                            },
                            icon = { Icon(item.icon, contentDescription = null) },
                            label = { Text(item.title) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            // Explore stays composed under the other tabs so the MapLibre view and its camera survive tab switches.
            Box(modifier = if (tab == RadrTab.EXPLORE) Modifier.fillMaxSize() else Modifier.fillMaxSize().clearAndSetSemantics {}) {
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
                        mapPrompt = mapPrompt,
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
                        search = search,
                        currentFix = currentFix,
                        permissionState = permissionState,
                        sharedRequest = sharedRequest,
                        batterySaverActive = batterySaverActive,
                        batterySaverTone = batterySaverTone,
                        brightLatch = brightLatch,
                        batterySaverHudAccentHex = studio.activeTokens.hudAccent,
                        blockingUiOpen = blockingUiOpen,
                        onExploreTab = tab == RadrTab.EXPLORE,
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
                            onClear = app::clearPlan,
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
                            onStart = { live -> plan.route?.let { startWithPermission(it, live) } },
                        ),
                        ride = RideCommands(
                            onEnd = app::stopRide,
                            onSkipStop = app::skipStop,
                            onVoice = app::toggleVoice,
                            onEnterDim = app::enterBatterySaver,
                            onExitDim = app::exitBatterySaver,
                        ),
                        share = ShareActions(
                            onSend = { if (!shareText(context, it)) app.notify("No app on this phone can send it.") },
                            onCopy = { copyText(it.message) },
                            onSendGpx = { trip -> scope.launch { if (!shareGpx(context, trip)) app.notify("Could not send the GPX file.") } },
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
                            onDownload = ::downloadRegion,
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
                            openTab(RadrTab.SAVED)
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
                    ),
                    snackbar = { if (tab == RadrTab.EXPLORE) SnackbarHost(snackbar) },
                    contentPadding = innerPadding,
                )
            }

            if (tab != RadrTab.EXPLORE) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                    when (tab) {
                        RadrTab.SAVED -> SavedScreen(
                            tab = savedTab,
                            pins = pins,
                            placeLists = placeLists,
                            homePin = homePin,
                            workPin = workPin,
                            rides = rides,
                            units = settings.unitSystem,
                            syncLabel = if (account.isSignedIn) account.syncBadge else if (account.isGuest) "Guest" else "Local Only",
                            actions = SavedActions(
                                onTab = { savedTab = it },
                                onOpenPin = { pin ->
                                    app.openSaved(pin.point, pin.label)
                                    openTab(RadrTab.EXPLORE)
                                },
                                onRouteToPin = { pin ->
                                    app.planRouteTo(pin.point, pin.label)
                                    openTab(RadrTab.EXPLORE)
                                },
                                onSetPinRole = library::setPinRole,
                                onMovePinToList = library::movePinToList,
                                onCreateList = library::createList,
                                onDeleteList = library::deleteList,
                                onRemovePin = library::removePin,
                                onDropPin = { openTab(RadrTab.EXPLORE) },
                                onImportGpx = ::importGpx,
                                onExportRide = { id -> library.prepareExport(id)?.let(exportLauncher::launch) },
                                onRemoveRide = library::removeRide,
                                onOpenAccount = { openSettings(SettingsSub.ACCOUNT) },
                            ),
                            contentPadding = innerPadding,
                        )
                        RadrTab.SETTINGS -> SettingsScreen(
                            sub = settingsSub,
                            settings = settings,
                            isDarkTheme = isDarkTheme,
                            account = accountSummary,
                            watchLink = watchLink,
                            diagnostics = SettingsDiagnostics(
                                liveTicks = tick?.sequenceNumber ?: 0L,
                                durableSnapshots = app.publishCount(),
                                cloudEvents = account.lastSyncEpochMs?.let { "Last ${RadrFormat.clock(it)}" } ?: "None (local only)",
                                regionCount = regions.size,
                                phoneThemeLabel = studio.phoneActiveTokens.label,
                                watchThemeLabel = studio.activeTokens.label,
                                showProBadgeForStudio = showProBadgeForStudio,
                                planName = entitlement.tier.planName,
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
                            ),
                            contentPadding = innerPadding,
                            permissionState = permissionState,
                            accountContent = {
                                AccountScreen(
                                    account = account,
                                    pendingVerification = pendingVerification,
                                    passwordReset = passwordReset,
                                    scopeDetails = mapOf(
                                        SyncScope.SAVED_PINS_ROUTES to "${pins.size} saved places in ${placeLists.size} lists",
                                        SyncScope.THEMES_LAYERS to "Phone: ${studio.phoneActiveTokens.label} | Watch: ${studio.activeTokens.label}",
                                        SyncScope.RIDER_WATCH_PREFS to "${RadrFormat.hudStyle(settings.hudStyle)}, ${if (settings.unitSystem == UnitSystem.IMPERIAL) "Imperial" else "Metric"}",
                                        SyncScope.RIDE_HISTORY to "Optional private trip archive",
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
                                        onSyncNow = library::syncNow,
                                        onAutoSync = library::setAutoSync,
                                        onScope = library::setScope,
                                    ),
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
                                        onDownloadRegion = ::downloadRegion,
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
                        RadrTab.EXPLORE -> Unit
                    }
                }
            }
        }
    }

    if (shareChecks != null) {
        IncomingLocationHandler(
            shared = incoming,
            step = activeIncomingStep,
            actions = IncomingLocationActions(
                onOpen = { shared ->
                    openTab(RadrTab.EXPLORE)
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
                    openTab(RadrTab.EXPLORE)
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
            title = { Text("Rider Safety Notice") },
            text = { Text(SAFETY_TEXT) },
            confirmButton = {
                Button(onClick = {
                    showSafety = false
                    if (!settings.safetyNoticeAccepted) app.acceptSafetyNotice()
                }) { Text("I Understand") }
            },
        )
    }
    val signInRegionId = pendingDownloadId
    if (showSignInToDownload && signInRegionId != null) {
        AlertDialog(
            onDismissRequest = { showSignInToDownload = false },
            title = { Text("Sign in to download") },
            text = {
                Text(
                    "Downloading ${app.regionName(signInRegionId)} needs a free account. It starts right after you sign in. You can keep riding with the online map as a guest.",
                )
            },
            confirmButton = {
                Button(onClick = {
                    openSettings(SettingsSub.ACCOUNT)
                    showSignInToDownload = false
                }) { Text("Sign in") }
            },
            dismissButton = { TextButton(onClick = { showSignInToDownload = false }) { Text("Not now") } },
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
    }
    if (showLocationSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showLocationSettingsDialog = false },
            title = { Text("Precise Location Required") },
            text = { Text("Enable Precise location in App Settings for GPS position and turn-by-turn navigation.") },
            confirmButton = {
                Button(onClick = {
                    showLocationSettingsDialog = false
                    openAppDetailsSettings(context)
                }) { Text("Open Settings") }
            },
            dismissButton = {
                TextButton(onClick = { showLocationSettingsDialog = false }) { Text("Cancel") }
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

internal fun isBlockingUiOpen(
    showSafety: Boolean = false,
    showSignInToDownload: Boolean = false,
    showLocationSettingsDialog: Boolean = false,
    showPlans: Boolean = false,
    showStudioUpgradeDialog: Boolean = false,
    showBatterySaverPrompt: Boolean = false,
    incomingStep: IncomingStep = IncomingStep.NONE,
    asksAboutGpx: Boolean = false,
): Boolean = showSafety || showSignInToDownload || showLocationSettingsDialog ||
    showPlans || showStudioUpgradeDialog || showBatterySaverPrompt || incomingStep.showsDialog() || asksAboutGpx
