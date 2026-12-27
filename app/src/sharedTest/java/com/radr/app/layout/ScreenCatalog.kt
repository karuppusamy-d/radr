package com.radr.app.layout

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.radr.app.R
import com.radr.app.data.account.AccountState
import com.radr.app.data.account.PendingEmailVerification
import com.radr.app.data.account.SyncScope
import com.radr.app.data.entitlement.DistributionChannel
import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.RadrTier
import com.radr.app.data.gpx.GpxDocument
import com.radr.app.data.gpx.GpxWaypoint
import com.radr.app.data.map.InstalledRegion
import com.radr.app.data.map.catalog.BundledRegionCatalog
import com.radr.app.data.map.download.MapDownloadPrompt
import com.radr.app.data.map.download.RegionDownloadProgress
import com.radr.app.data.map.download.RegionDownloadStatus
import com.radr.app.data.navigation.NearbyPlace
import com.radr.app.data.navigation.NearbyResult
import com.radr.app.data.navigation.LineOffset
import com.radr.app.data.navigation.PersistedActiveRoute
import com.radr.app.data.navigation.ReplayNavigationEngine
import com.radr.app.data.packing.PackingItem
import com.radr.app.data.packing.PackingKind
import com.radr.app.data.packing.PackingListStore
import com.radr.app.data.pins.PinRole
import com.radr.app.data.pins.SavedPin
import com.radr.app.data.pins.SavedPlaceList
import com.radr.app.data.ridelog.RideJournal
import com.radr.app.data.ridelog.RideLogEntry
import com.radr.app.data.settings.BasemapSourceType
import com.radr.app.data.settings.BatterySaverLayout
import com.radr.app.data.settings.CustomBasemapConfig
import com.radr.app.data.settings.MapBaseStyle
import com.radr.app.data.settings.RadrSettings
import com.radr.app.data.settings.ThemeStudioState
import com.radr.app.data.settings.ThemeTarget
import com.radr.app.data.share.OutgoingShare
import com.radr.app.data.share.SharedLocation
import com.radr.app.data.share.SharedPoint
import com.radr.app.data.trips.TemplatePlace
import com.radr.app.data.trips.TripTemplate
import com.radr.app.domain.navigation.LocationFix
import com.radr.app.domain.navigation.RouteAvoid
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.domain.navigation.SearchResult
import com.radr.app.i18n.AppLanguage
import com.radr.app.navigation.AudioTestState
import com.radr.app.ui.IncomingGpxHandler
import com.radr.app.ui.IncomingLocationActions
import com.radr.app.ui.IncomingLocationHandler
import com.radr.app.ui.IncomingStep
import com.radr.app.ui.NearbyState
import com.radr.app.ui.PasswordResetUiState
import com.radr.app.ui.PhonePermissionState
import com.radr.app.ui.RadrNavigationBar
import com.radr.app.ui.RadrTab
import com.radr.app.ui.RoutePlanState
import com.radr.app.ui.SearchState
import com.radr.app.ui.SelectedPlace
import com.radr.app.ui.ShareChecks
import com.radr.app.ui.TripRole
import com.radr.app.ui.WatchLinkStatus
import com.radr.app.ui.components.SyncTone
import com.radr.app.ui.explore.ActiveNavSheet
import com.radr.app.ui.explore.FreeRoamChip
import com.radr.app.ui.explore.InlineSearchOverlay
import com.radr.app.ui.explore.LeaveRideSheet
import com.radr.app.ui.explore.MapDownloadPromptCard
import com.radr.app.ui.explore.MapLayerActions
import com.radr.app.ui.explore.MapLayersSheet
import com.radr.app.ui.explore.MapPromptActions
import com.radr.app.ui.explore.NavBanner
import com.radr.app.ui.explore.NearbySheet
import com.radr.app.ui.explore.OfflineGapNote
import com.radr.app.ui.explore.PassengerUnlockCard
import com.radr.app.ui.explore.PermissionBanner
import com.radr.app.ui.explore.PinUi
import com.radr.app.ui.explore.PlaceActions
import com.radr.app.ui.explore.PlaceSheet
import com.radr.app.ui.explore.QuickChips
import com.radr.app.ui.explore.RecoverySnackbar
import com.radr.app.ui.explore.RideBar
import com.radr.app.ui.explore.RideMenuActions
import com.radr.app.ui.explore.RouteOptionsSheet
import com.radr.app.ui.explore.SavePlaceDialog
import com.radr.app.ui.explore.SearchPill
import com.radr.app.ui.explore.ShareActions
import com.radr.app.ui.explore.ShareSheet
import com.radr.app.ui.explore.SpeedBubble
import com.radr.app.ui.explore.StopEditor
import com.radr.app.ui.explore.TripActions
import com.radr.app.ui.explore.TripCard
import com.radr.app.ui.explore.TripDraft
import com.radr.app.ui.explore.TripSummary
import com.radr.app.ui.explore.WhereAmISheet
import com.radr.app.ui.ride.BatterySaverPromptDialog
import com.radr.app.ui.ride.BatterySaverRideOverlay
import com.radr.app.ui.ride.BatterySaverTone
import com.radr.app.ui.ride.LockedRideActions
import com.radr.app.ui.saved.CreateListDialog
import com.radr.app.ui.saved.ManagePlaceDialog
import com.radr.app.ui.saved.DeleteDialog
import com.radr.app.ui.saved.DiscardChangesDialog
import com.radr.app.ui.saved.EditPackingItemDialog
import com.radr.app.ui.saved.PackingActions
import com.radr.app.ui.saved.PackingListPage
import com.radr.app.ui.saved.ResetPackingListDialog
import com.radr.app.ui.saved.JournalDraft
import com.radr.app.ui.saved.RideJournalPage
import com.radr.app.ui.saved.RideRecapPage
import com.radr.app.ui.saved.SavedActions
import com.radr.app.ui.saved.SavedPage
import com.radr.app.ui.saved.SavedScreen
import com.radr.app.ui.saved.SavedTab
import com.radr.app.ui.saved.TemplateActions
import com.radr.app.ui.saved.TemplateNameDialog
import com.radr.app.ui.saved.TripTemplatePage
import com.radr.app.ui.settings.AccountActions
import com.radr.app.ui.settings.AccountScreen
import com.radr.app.ui.settings.AccountSummary
import com.radr.app.ui.settings.AuthGateScreen
import com.radr.app.ui.settings.CustomBasemapsContent
import com.radr.app.ui.settings.LanguagePickerDialog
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
import com.radr.app.ui.studio.ThemeGallery
import com.radr.app.ui.studio.WatchPresence
import com.radr.app.ui.theme.RadrAppTheme
import com.radr.app.ui.upgrade.SupportPromptDialog
import com.radr.app.ui.upgrade.UpgradeDialog
import com.radr.app.ui.upgrade.UpgradeOption
import com.radr.app.ui.upgrade.UpgradeUiState
import com.radr.app.data.settings.AppSeed
import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.UnitSystem
import com.radr.core.protocol.WatchHudStyle
import com.radr.offline.valhalla.RideStyle
import java.io.File

// Robolectric never settles on a text field inside a dialog, so those few screens are checked on a device only.
internal class Screen(val name: String, val deviceOnly: Boolean = false, val content: @Composable () -> Unit)

@Composable
internal fun ScreenHost(screen: Screen) = RadrAppTheme(dark = true, seed = AppSeed.EMERALD) {
    Surface(color = MaterialTheme.colorScheme.background) { Box { screen.content() } }
}

// Names stay short here, because a long name from the rider's own data may end in an ellipsis and a label may not.
private val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
private val point = route.geometry.last()
private val free = EntitlementState(RadrTier.FREE, DistributionChannel.PLAY, true)
private val pro = EntitlementState(RadrTier.PRO_LIFETIME, DistributionChannel.PLAY, true)
private val plan = RoutePlanState(point, "Beach", route = route, stops = listOf(RouteStop(route.geometry[1], "Tea")))
private val region = BundledRegionCatalog.catalog.regions.first()
private val home = SavedPin("h", "Home", 13.06, 80.25, 0L, role = PinRole.HOME)
private val work = SavedPin("w", "Office", 13.07, 80.26, 0L, source = SavedPin.SOURCE_GPX, role = PinRole.WORK)
private val cafe = SavedPin("c", "Cafe", 13.08, 80.27, 0L, source = SavedPin.SOURCE_SEARCH)
private val lists = listOf(SavedPlaceList(SavedPlaceList.FAVORITES_ID, "Favorites", builtIn = true), SavedPlaceList("t", "Trips"))
private val guest = AccountSummary(null, "Asha", "asha@example.com", "OK", SyncTone.GUEST)

private fun tick(state: SessionState = SessionState.NAVIGATING, type: ManeuverType = ManeuverType.TURN_LEFT) = NavTickPayload(
    sessionId = "s", routeRevision = 1, sequenceNumber = 1, timestampMs = 0L, state = state, maneuverType = type, maneuverModifier = ManeuverModifier.LEFT,
    distanceToManeuverMeters = 1_250, roadName = "MG Road", speedKmh = 104, remainingDistanceMeters = 128_400, etaEpochSeconds = 1_800_000_000L,
)

private val recovered = PersistedActiveRoute("s", 1, "r", "Beach", RiderProfile.MOTORCYCLE, 700, emptyList(), emptyList(), 0L, rideStyle = RideStyle.CURVY.name)

private val settingsActions = SettingsActions(
    {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {},
)
private val accountActions = AccountActions({}, { _, _ -> }, { _, _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, { _, _ -> })
private val savedActions = SavedActions({}, {}, {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {})
private val studioActions = StudioActions({ _, _ -> }, {}, { _, _, _ -> }, { _, _ -> }, {}, {}, {})
private val tripActions = TripActions({}, {}, {}, {}, {}, {}, {}, {}, {}, onSaveTemplate = {})
private val templateActions = TemplateActions(onOpenPlans = {})
private val templates = listOf(
    TripTemplate(
        id = "a",
        name = "Sunday coast road",
        destination = TemplatePlace(12.6, 80.2, "Mahabalipuram"),
        start = TemplatePlace(13.0, 80.2, "Marina Beach"),
        stops = listOf(TemplatePlace(12.9, 80.2, "Coffee"), TemplatePlace(12.8, 80.2, "Dropped pin")),
        style = "CURVY",
        avoidHighways = true,
        avoidTolls = true,
        avoidFerries = true,
    ),
    TripTemplate("b", "Work", TemplatePlace(12.6, 80.2), profile = "BICYCLE"),
)
private val placeActions = PlaceActions({}, {}, {}, {}, {}, {}, {}, {}, {})
private val rideMenu = RideMenuActions({}, {}, {}, {}, {})
private val promptActions = MapPromptActions(onOpenPlans = {})
private val signedIn = AccountState(isSignedIn = true, uid = "u", displayName = "Asha", email = "asha@example.com", backendConfigured = true, firebaseConfigured = true)
private val pending = PendingEmailVerification("u", "asha@example.com", "Asha", "t", verificationEmailSent = true)

@Composable
private fun Settings(sub: SettingsSub?, settings: RadrSettings = RadrSettings(), permissions: PhonePermissionState = PhonePermissionState(), link: WatchLinkStatus = WatchLinkStatus(checked = true), voiceTest: AudioTestState = AudioTestState.IDLE, content: @Composable () -> Unit = {}) = SettingsScreen(
    sub = sub, settings = settings, isDarkTheme = true, account = guest, watchLink = link,
    diagnostics = SettingsDiagnostics(12, 3, "0", 2, planName = "Radr Pro", showProBadgeForStudio = true),
    actions = settingsActions, contentPadding = PaddingValues(), accountContent = content, offlineMapsContent = content, basemapsContent = content, studioContent = content,
    permissionState = permissions, voiceTest = voiceTest,
)

@Composable
private fun Account(account: AccountState, verification: PendingEmailVerification? = null, reset: PasswordResetUiState = PasswordResetUiState()) = Settings(SettingsSub.ACCOUNT) {
    AccountScreen(account, verification, reset, SyncScope.entries.associateWith { "3" }, null, true, false, accountActions)
}

@Composable
private fun AuthGate(verification: PendingEmailVerification? = null, reset: PasswordResetUiState = PasswordResetUiState()) = AuthGateScreen(
    true, true, verification, reset, null, true, false, {}, { _, _ -> }, { _, _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {},
)

@Composable
private fun Studio(target: ThemeTarget, draft: Boolean = false) {
    val state = ThemeStudioState()
    val base = state.activeTokensFor(target)
    StudioScreen(state, WatchPresence.CONNECTED, MapBaseStyle.OLED_STEALTH, WatchHudStyle.CHASE_RADAR_3D, true, if (draft) StudioDraft(target, base) else null, studioActions, PaddingValues())
}

@Composable
private fun OtherTheme(target: ThemeTarget) {
    val state = ThemeStudioState()
    val other = state.themesFor(target).last { it.id != state.activeTokensFor(target).id }.id
    ThemeGallery(state, WatchPresence.CONNECTED, MapBaseStyle.OLED_STEALTH, WatchHudStyle.CHASE_RADAR_3D, true, target, {}, other, {}, studioActions, PaddingValues(), Modifier, null)
}

@Composable
private fun Trip(plan: RoutePlanState, access: EntitlementState = free, settings: RadrSettings = RadrSettings()) = TripSummary(plan, access, settings, tripActions.copy(templateNeedsPro = !access.isPro))

@Composable
private fun Place(role: TripRole, hasTrip: Boolean) =
    PlaceSheet(SelectedPlace("Cafe", point, type = "Cafe"), "2 km", role, hasTrip, 1, false, placeActions)

@Composable
private fun Download(status: RegionDownloadStatus) =
    MapDownloadPromptCard(MapDownloadPrompt.InProgress(RegionDownloadProgress(region.regionId, "Goa", status, 40_000_000, 90_000_000)), true, promptActions)

@Composable
private fun Saver(layout: BatterySaverLayout, tone: BatterySaverTone, tick: NavTickPayload = tick(), locked: Boolean = true) = BatterySaverRideOverlay(
    tick, RadrSettings(batterySaverLayout = layout), tone, accentHex = "#39FF14", attributionLabel = "OpenStreetMap", useRouteOnlyCanvas = true,
    routeGeometry = route.geometry, rider = null, locked = locked, hiddenDestination = null, onWake = {}, onUnlock = {},
)

private fun regions(status: RegionDownloadStatus?) = OfflineMapsUiState(
    regions = listOf(InstalledRegion("goa.pmtiles", File("goa.pmtiles"), 90_000_000, regionId = "in-goa", displayName = "Goa", countryCode = "IN", buildDate = "2026-11-20")),
    catalog = BundledRegionCatalog.catalog,
    downloads = if (status == null) emptyMap() else mapOf(region.regionId to RegionDownloadProgress(region.regionId, "Goa", status, 40_000_000, 90_000_000)),
    entitlement = free,
)

internal val SCREENS: List<Screen> = buildList {
    fun screen(name: String, deviceOnly: Boolean = false, content: @Composable () -> Unit) = add(Screen(name, deviceOnly, content))

    screen("tabs") { RadrNavigationBar(RadrTab.EXPLORE) {} }
    screen("search pill") { SearchPill(guest, {}, {}) }
    screen("quick chips") { QuickChips(PinUi("h", "Home", "", point, PinRole.HOME), PinUi("w", "Office", "", point, PinRole.WORK), {}, {}, trailing = { FreeRoamChip() }) }
    screen("search") { InlineSearchOverlay(SearchState(), emptyList(), null, null, {}, {}, {}, {}, {}, {}, {}) }
    screen("search a stop") { InlineSearchOverlay(SearchState(), emptyList(), null, null, {}, {}, {}, {}, {}, {}, {}, choosingStop = true) }
    screen("search results") {
        InlineSearchOverlay(SearchState("tea", listOf(SearchResult("1", "Tea", "Cafe", point)), canSearchOnline = true), emptyList(), null, null, {}, {}, {}, {}, {}, {}, {})
    }
    screen("permission: location") { PermissionBanner(PhonePermissionState(fineLocationGranted = false, coarseLocationGranted = false), {}, {}) }
    screen("permission: coarse") { PermissionBanner(PhonePermissionState(fineLocationGranted = false), {}, {}) }
    screen("permission: notifications") { PermissionBanner(PhonePermissionState(notificationsGranted = false), {}, {}) }
    for (role in listOf(TripRole.None, TripRole.Stop(0), TripRole.Destination)) for (trip in listOf(false, true)) {
        if (role == TripRole.None || trip) screen("place: $role trip=$trip") { Place(role, trip) }
    }
    screen("save place", deviceOnly = true) { SavePlaceDialog("Cafe", lists, {}, { _, _, _ -> }) }
    screen("trip card") { TripCard(plan, {}, {}, {}) }
    screen("trip") { Trip(plan.copy(stops = emptyList())) }
    screen("trip: pro, avoiding, replay") {
        Trip(plan.copy(requestedStyle = RideStyle.CURVY, avoid = RouteAvoid(true, true, true), start = SharedPoint(point, "Gate")), pro, RadrSettings(developerReplayEnabled = true))
    }
    screen("trip: minimized") { TripSummary(plan.copy(avoid = RouteAvoid(true, true, true)), free, RadrSettings(), tripActions, minimized = true) }
    screen("trip: finding route") { Trip(plan.copy(route = null, isRouting = true, profile = RiderProfile.BICYCLE)) }
    screen("route options") { RouteOptionsSheet(RouteAvoid(), RiderProfile.MOTORCYCLE, {}, {}) }
    screen("stop editor") { StopEditor(TripDraft(listOf(TripDraft.Row(0, RouteStop(point, "Tea")), TripDraft.Row(1, RouteStop(point, "Beach")))), "Gate", {}, {}, {}, {}) }
    screen("share trip") { ShareSheet(OutgoingShare.Trip(SharedPoint(point, "Beach"), listOf(SharedPoint(point, "Tea")), RiderProfile.MOTORCYCLE), point, ShareActions({}, {}, {}), {}) }
    screen("share place") { ShareSheet(OutgoingShare.Place(SharedPoint(point, "Beach")), point, ShareActions({}, {}, {}), {}) }
    screen("where am I") { WhereAmISheet(LocationFix(point, 8.0, 0.0, null, 0L), true, UnitSystem.METRIC, {}, {}, {}, {}) }
    screen("where am I: no permission") { WhereAmISheet(null, false, UnitSystem.METRIC, {}, {}, {}, {}) }
    screen("where am I: waiting") { WhereAmISheet(null, true, UnitSystem.METRIC, {}, {}, {}, {}) }
    for (kind in NearbyPlace.entries) for (along in listOf(false, true)) {
        screen("nearby: $kind along=$along") {
            NearbySheet(NearbyState(kind, along, false, if (along) listOf(NearbyResult(SearchResult("1", "Shell", "Fuel", point), LineOffset(400.0, 12_000.0))) else emptyList()), UnitSystem.METRIC, {}, {})
        }
    }
    screen("map offer: one") { MapDownloadPromptCard(MapDownloadPrompt.Offer(listOf(region.copy(displayName = "Goa"))), true, promptActions) }
    screen("map offer: many") { MapDownloadPromptCard(MapDownloadPrompt.Offer(BundledRegionCatalog.catalog.regions.take(2)), true, promptActions) }
    screen("map limit") { MapDownloadPromptCard(MapDownloadPrompt.LimitReached(2), true, promptActions) }
    for (status in listOf(RegionDownloadStatus.DOWNLOADING, RegionDownloadStatus.PAUSED, RegionDownloadStatus.FAILED)) screen("map download: $status") { Download(status) }
    screen("map layers") {
        MapLayersSheet(RadrSettings(), ThemeStudioState(), WatchPresence.CONNECTED, true, MapLayerActions({ _, _ -> }, {}, {}, {}, {}, {}, {}), {})
    }

    for (state in listOf(SessionState.NAVIGATING, SessionState.GPS_UNAVAILABLE, SessionState.OFF_ROUTE, SessionState.REROUTING, SessionState.ARRIVED)) {
        screen("banner: $state") { NavBanner(tick(state), RadrSettings(), {}) }
    }
    screen("offline gap") { OfflineGapNote(stringResource(R.string.explore_offline_gap_none)) }
    for (access in listOf(free, pro)) {
        screen("resume ride, ${access.tier}") { RecoverySnackbar(recovered, access, {}, {}) }
    }
    screen("banner: long road") { NavBanner(tick().copy(roadName = "Jawaharlal Nehru Inner Ring Road"), RadrSettings(), {}) }
    screen("banner: starting") { NavBanner(null, RadrSettings(), {}) }
    for (type in ManeuverType.entries) screen("banner: turn $type") { NavBanner(tick(type = type).copy(roadName = null), RadrSettings(), {}) }
    for (locked in listOf(false, true)) screen("ride menu locked=$locked") {
        RideBar(tick(), RadrSettings(), "", true, {}, {}, "Tea", locked, rideMenu, passengerUnlocked = !locked)
    }
    screen("ride bar: starting") { RideBar(null, RadrSettings(), "", false, {}, {}, null, false, rideMenu) }
    screen("speed") { SpeedBubble(104, RadrSettings()) }
    screen("passenger unlock") { PassengerUnlockCard({}) }
    screen("leave ride: next stop") { LeaveRideSheet("Tea", {}, {}, {}) }
    screen("leave ride") { LeaveRideSheet(null, {}, {}, {}) }
    listOf(true, false).forEach { follow ->
        screen("locked ride actions, follow $follow") { Box(Modifier.padding(horizontal = 12.dp)) { LockedRideActions(follow, "OpenMapTiles, OpenStreetMap", {}, {}, {}) } }
    }
    screen("locked ride sheet") { ActiveNavSheet(tick(), RadrSettings(), "", {}, "Tea") }
    for (layout in BatterySaverLayout.entries) for (tone in BatterySaverTone.entries) screen("dim view: $layout $tone") { Saver(layout, tone) }
    for (layout in BatterySaverLayout.entries) screen("dim view: $layout arriving") { Saver(layout, BatterySaverTone.DIMMED, tick(type = ManeuverType.ARRIVE), locked = false) }
    screen("dim view prompt") { BatterySaverPromptDialog(BatterySaverLayout.entries.first(), { _, _ -> }, {}) }

    for (tab in SavedTab.entries) screen("saved: $tab") {
        val ride = RideLogEntry("r", 0L, 3_600_000L, 42_000, 3_600, RiderProfile.MOTORCYCLE, "Beach")
        SavedScreen(tab, listOf(home, work, cafe), lists, home, work, listOf(ride), UnitSystem.METRIC, "OK", savedActions, PaddingValues())
    }
    for (locked in listOf(false, true)) screen("saved: journal locked=$locked") {
        val ride = RideLogEntry("r", 0L, 3_600_000L, 42_000, 3_600, RiderProfile.MOTORCYCLE, "Beach", note = "Wet", tags = listOf("Rain", "Hills"))
        RideJournalPage(ride, JournalDraft.of(ride), listOf("Rain", "Coast"), UnitSystem.METRIC, locked, PaddingValues(), {}, {}, {})
    }
    screen("saved: journal, full") {
        val ride = RideLogEntry("r", 0L, 0L, 1, 1, RiderProfile.BICYCLE, "Beach", tags = List(RideJournal.MAX_TAGS) { "T$it" })
        RideJournalPage(ride, JournalDraft.of(ride), emptyList(), UnitSystem.METRIC, false, PaddingValues(), {}, {}, {})
    }
    screen("saved: rides by tag") {
        SavedScreen(SavedTab.RIDES, emptyList(), lists, null, null, listOf(RideLogEntry("r", 0L, 3_600_000L, 42_000, 3_600, RiderProfile.MOTORCYCLE, "Beach", tags = listOf("Rain"))), UnitSystem.METRIC, "OK", savedActions, PaddingValues())
    }
    for ((name, access, saved) in listOf(Triple("empty", free, emptyList()), Triple("free, one left", free, templates.take(1)), Triple("free, used up", free, templates), Triple("pro", pro, templates))) {
        screen("saved: templates, $name") {
            SavedScreen(SavedTab.TRIPS, emptyList(), lists, null, null, emptyList(), UnitSystem.METRIC, "OK", savedActions.copy(templates = templateActions), PaddingValues(), templates = saved, entitlement = access)
        }
    }
    for ((name, access) in listOf("pro" to pro, "free, used up" to free)) screen("template: $name") { TripTemplatePage(templates.first(), access, access.isPro, false, PaddingValues(), templateActions, {}) }
    screen("template: locked") { TripTemplatePage(templates.last(), pro, true, true, PaddingValues(), templateActions, {}) }
    screen("template: save", deviceOnly = true) { TemplateNameDialog(stringResource(R.string.template_save), "Mahabalipuram", stringResource(R.string.template_fixed_start, "Marina Beach"), true, { _, _ -> }, {}) }
    screen("template: delete") { DeleteDialog("Sunday coast road", stringResource(R.string.template_delete_body), {}, {}) }
    screen("saved: delete ride with notes") { DeleteDialog("Mahabalipuram", stringResource(R.string.journal_delete_body), {}, {}) }
    for (kind in PackingKind.entries) screen("saved: packing $kind") { PackingListPage(kind, kind.original, false, PaddingValues(), PackingActions(), {}) }
    screen("saved: packing, locked") { PackingListPage(PackingKind.CYCLING, PackingKind.CYCLING.original, true, PaddingValues(), PackingActions(), {}) }
    screen("saved: packing, empty") { PackingListPage(PackingKind.CYCLING, emptyList(), false, PaddingValues(), PackingActions(), {}) }
    screen("saved: packing, full") { PackingListPage(PackingKind.CYCLING, List(PackingListStore.MAX_ITEMS) { PackingItem("$it", "Tent") }, false, PaddingValues(), PackingActions(), {}) }
    screen("packing: edit item", deviceOnly = true) { EditPackingItemDialog("Tent", {}, {}, {}) }
    screen("packing: reset") { ResetPackingListDialog({}, {}) }
    screen("leave without saving") { DiscardChangesDialog({}, {}) }
    screen("saved: recap") {
        val ride = RideLogEntry("r", 1_780_000_000_000L, 1_780_003_600_000L, 42_000, 3_600, RiderProfile.MOTORCYCLE, "Beach")
        SavedPage(stringResource(R.string.recap_title), {}, PaddingValues()) { RideRecapPage(listOf(ride), ride.startedAtEpochMs, UnitSystem.METRIC, nowEpochMs = ride.startedAtEpochMs) }
    }
    screen("saved: recap, no rides") {
        SavedPage(stringResource(R.string.recap_title), {}, PaddingValues()) { RideRecapPage(emptyList(), null, UnitSystem.METRIC) }
    }
    screen("saved: rides, locked") {
        SavedScreen(SavedTab.RIDES, emptyList(), lists, null, null, listOf(RideLogEntry("r", 0L, 3_600_000L, 42_000, 3_600, RiderProfile.MOTORCYCLE, "Beach")), UnitSystem.METRIC, "OK", savedActions, PaddingValues(), locked = true)
    }
    screen("saved: empty") { SavedScreen(SavedTab.PLACES, emptyList(), lists, null, null, emptyList(), UnitSystem.METRIC, "OK", savedActions, PaddingValues()) }
    screen("saved: new list", deviceOnly = true) { CreateListDialog({}, {}) }
    screen("saved: manage") { ManagePlaceDialog(home, lists, {}, {}, {}, {}, {}) }

    screen("settings") { Settings(null) }
    for (state in AudioTestState.entries) screen("settings: navigation, audio test $state") { Settings(SettingsSub.NAV, voiceTest = state) }
    screen("settings: watch") { Settings(SettingsSub.WATCH) }
    screen("settings: watch, nothing allowed") {
        Settings(SettingsSub.WATCH, permissions = PhonePermissionState(false, false, false, false), link = WatchLinkStatus(true, true, "Pixel Watch", true))
    }
    screen("settings: developer") { Settings(SettingsSub.DEVELOPER) }
    screen("settings: attribution") { Settings(SettingsSub.ATTRIBUTION) }
    screen("settings: language") { LanguagePickerDialog(AppLanguage.SYSTEM, {}, {}) }
    for (type in BasemapSourceType.entries) screen("settings: basemap $type") {
        Settings(SettingsSub.BASEMAPS) { CustomBasemapsContent(CustomBasemapConfig(type), {}, {}, {}) }
    }
    for (status in listOf(null) + RegionDownloadStatus.entries) screen("settings: offline maps $status") {
        Settings(SettingsSub.OFFLINE_MAPS) { OfflineMapsContent(regions(status), OfflineMapsActions({}, {}, {})) }
    }
    screen("account: signed in") { Account(signedIn) }
    screen("account: guest") { Account(AccountState(isGuest = true, firebaseConfigured = true, googleSignInConfigured = true)) }
    screen("account: verify email") { Account(AccountState(firebaseConfigured = true), pending) }
    screen("welcome") { AuthGate() }
    screen("welcome: verify email") { AuthGate(pending) }
    screen("welcome: reset password") { AuthGate(reset = PasswordResetUiState(active = true, email = "asha@example.com")) }
    screen("welcome: reset sent") { AuthGate(reset = PasswordResetUiState(active = true, email = "asha@example.com", emailSent = true)) }
    screen("welcome: new password") { AuthGate(reset = PasswordResetUiState(active = true, email = "asha@example.com", emailSent = true, codeVerified = true, oobCode = "x")) }

    for (target in ThemeTarget.entries) {
        screen("studio: $target") { Studio(target) }
        screen("studio: other theme, $target") { OtherTheme(target) }
        screen("studio: edit $target") { Studio(target, draft = true) }
    }
    screen("studio upgrade") { StudioUpgradeDialog({}, {}, {}) }
    screen("support prompt") { SupportPromptDialog({}, {}, {}) }
    screen("plans") {
        val options = listOf(UpgradeOption(RadrTier.PRO_LIFETIME, "$29.99", null) {}, UpgradeOption(RadrTier.PRO_SUBSCRIPTION, "$19.99", "P1Y") {})
        UpgradeDialog(free, UpgradeUiState(options, onLoadOffers = {}, onRestore = {}), {})
    }

    for (step in listOf(IncomingStep.ASK_ABOUT_RIDE, IncomingStep.ASK_BEFORE_PLANNING, IncomingStep.EXPLAIN_SHORT_LINK)) screen("shared place: $step") {
        val shared = if (step == IncomingStep.EXPLAIN_SHORT_LINK) SharedLocation.ShortLink else SharedLocation.Place(SharedPoint(point, "Beach"))
        IncomingLocationHandler(shared, step, IncomingLocationActions({}, {}, {}, {}))
    }
    screen("shared gpx") {
        IncomingGpxHandler(GpxDocument("Loop", listOf(GpxWaypoint("Tea", route.geometry[0]), GpxWaypoint("Beach", point)), emptyList()), ShareChecks(false, true, true), true, {}, {}, {}, {})
    }
}
