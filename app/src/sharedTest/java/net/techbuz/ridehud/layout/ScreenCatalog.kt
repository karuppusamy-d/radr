package net.techbuz.ridehud.layout

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.account.AccountState
import net.techbuz.ridehud.data.account.PendingEmailVerification
import net.techbuz.ridehud.data.account.SyncScope
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.gpx.GpxDocument
import net.techbuz.ridehud.data.gpx.GpxWaypoint
import net.techbuz.ridehud.data.group.RideEnding
import net.techbuz.ridehud.data.group.RideSharing
import net.techbuz.ridehud.data.map.InstalledRegion
import net.techbuz.ridehud.data.map.catalog.BundledRegionCatalog
import net.techbuz.ridehud.data.map.download.MapDownloadPrompt
import net.techbuz.ridehud.data.map.download.RegionDownloadProgress
import net.techbuz.ridehud.data.map.download.RegionDownloadStatus
import net.techbuz.ridehud.data.navigation.NearbyPlace
import net.techbuz.ridehud.data.navigation.NearbyResult
import net.techbuz.ridehud.data.navigation.LineOffset
import net.techbuz.ridehud.data.navigation.PersistedActiveRoute
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.packing.PackingItem
import net.techbuz.ridehud.data.packing.PackingKind
import net.techbuz.ridehud.data.packing.PackingListStore
import net.techbuz.ridehud.data.pins.PinRole
import net.techbuz.ridehud.data.pins.SavedPin
import net.techbuz.ridehud.data.pins.SavedPlaceList
import net.techbuz.ridehud.data.ridelog.RideJournal
import net.techbuz.ridehud.data.ridelog.RideLogEntry
import net.techbuz.ridehud.data.settings.BasemapSourceType
import net.techbuz.ridehud.data.settings.BatterySaverLayout
import net.techbuz.ridehud.data.settings.CustomBasemapConfig
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.PositionRate
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.data.settings.ThemeTarget
import net.techbuz.ridehud.data.share.OutgoingShare
import net.techbuz.ridehud.data.share.SharedLocation
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.data.trips.TemplatePlace
import net.techbuz.ridehud.data.trips.TripTemplate
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.i18n.AppLanguage
import net.techbuz.ridehud.navigation.AudioTestState
import net.techbuz.ridehud.ui.IncomingGpxHandler
import net.techbuz.ridehud.ui.IncomingLocationActions
import net.techbuz.ridehud.ui.IncomingLocationHandler
import net.techbuz.ridehud.ui.IncomingStep
import net.techbuz.ridehud.ui.NearbyState
import net.techbuz.ridehud.ui.PasswordResetUiState
import net.techbuz.ridehud.ui.PhonePermissionState
import net.techbuz.ridehud.ui.RideHudNavigationBar
import net.techbuz.ridehud.ui.RideHudTab
import net.techbuz.ridehud.ui.RoutePlanState
import net.techbuz.ridehud.ui.SearchState
import net.techbuz.ridehud.ui.SelectedPlace
import net.techbuz.ridehud.ui.ShareChecks
import net.techbuz.ridehud.ui.TripRole
import net.techbuz.ridehud.ui.WatchLinkStatus
import net.techbuz.ridehud.ui.components.SyncTone
import net.techbuz.ridehud.ui.explore.ActiveNavSheet
import net.techbuz.ridehud.ui.explore.EndRideButton
import net.techbuz.ridehud.ui.explore.FreeRoamChip
import net.techbuz.ridehud.ui.explore.GroupOnMap
import net.techbuz.ridehud.ui.explore.GroupRideCard
import net.techbuz.ridehud.ui.explore.InlineSearchOverlay
import net.techbuz.ridehud.ui.explore.LeaveRideSheet
import net.techbuz.ridehud.ui.explore.MapDownloadPromptCard
import net.techbuz.ridehud.ui.explore.MapLayerActions
import net.techbuz.ridehud.ui.explore.MapLayersSheet
import net.techbuz.ridehud.ui.explore.MapPromptActions
import net.techbuz.ridehud.ui.explore.NavBanner
import net.techbuz.ridehud.ui.explore.NearbySheet
import net.techbuz.ridehud.ui.explore.OfflineGapNote
import net.techbuz.ridehud.ui.explore.PassengerUnlockCard
import net.techbuz.ridehud.ui.explore.PermissionBanner
import net.techbuz.ridehud.ui.explore.PinUi
import net.techbuz.ridehud.ui.explore.PlaceActions
import net.techbuz.ridehud.ui.explore.PlaceSheet
import net.techbuz.ridehud.ui.explore.QuickChips
import net.techbuz.ridehud.ui.explore.RecoverySnackbar
import net.techbuz.ridehud.ui.explore.RideBar
import net.techbuz.ridehud.ui.explore.RideMenuActions
import net.techbuz.ridehud.ui.explore.RouteOptionsSheet
import net.techbuz.ridehud.ui.explore.SavePlaceDialog
import net.techbuz.ridehud.ui.explore.SearchPill
import net.techbuz.ridehud.ui.explore.ShareActions
import net.techbuz.ridehud.ui.explore.ShareSheet
import net.techbuz.ridehud.ui.explore.SpeedBubble
import net.techbuz.ridehud.ui.explore.StopEditor
import net.techbuz.ridehud.ui.explore.TripActions
import net.techbuz.ridehud.ui.explore.TripCard
import net.techbuz.ridehud.ui.explore.TripDraft
import net.techbuz.ridehud.ui.explore.TripSummary
import net.techbuz.ridehud.ui.explore.WhereAmISheet
import net.techbuz.ridehud.ui.group.BlockedRidersRow
import net.techbuz.ridehud.ui.group.BlockedRidersSheet
import net.techbuz.ridehud.ui.group.GroupActions
import net.techbuz.ridehud.ui.group.GroupLine
import net.techbuz.ridehud.ui.group.GroupLineCard
import net.techbuz.ridehud.ui.group.inDimView
import net.techbuz.ridehud.ui.group.GroupRideScreens
import net.techbuz.ridehud.ui.group.title
import net.techbuz.ridehud.ui.ride.BatterySaverPromptDialog
import net.techbuz.ridehud.ui.ride.BatterySaverRideOverlay
import net.techbuz.ridehud.ui.ride.BatterySaverTone
import net.techbuz.ridehud.ui.ride.LockedRideActions
import net.techbuz.ridehud.ui.saved.CreateListDialog
import net.techbuz.ridehud.ui.saved.ManagePlaceDialog
import net.techbuz.ridehud.ui.saved.DeleteDialog
import net.techbuz.ridehud.ui.saved.DiscardChangesDialog
import net.techbuz.ridehud.ui.saved.EditPackingItemDialog
import net.techbuz.ridehud.ui.saved.PackingActions
import net.techbuz.ridehud.ui.saved.PackingListPage
import net.techbuz.ridehud.ui.saved.ResetPackingListDialog
import net.techbuz.ridehud.ui.saved.JournalDraft
import net.techbuz.ridehud.ui.saved.RideJournalPage
import net.techbuz.ridehud.ui.saved.RideRecapPage
import net.techbuz.ridehud.ui.saved.SavedActions
import net.techbuz.ridehud.ui.saved.SavedPage
import net.techbuz.ridehud.ui.saved.SavedScreen
import net.techbuz.ridehud.ui.saved.SavedTab
import net.techbuz.ridehud.ui.saved.TemplateActions
import net.techbuz.ridehud.ui.saved.TemplateNameDialog
import net.techbuz.ridehud.ui.saved.TripTemplatePage
import net.techbuz.ridehud.ui.settings.AccountActions
import net.techbuz.ridehud.ui.settings.AccountScreen
import net.techbuz.ridehud.ui.settings.AccountSummary
import net.techbuz.ridehud.ui.settings.DeleteAccountCard
import net.techbuz.ridehud.ui.settings.AuthGateScreen
import net.techbuz.ridehud.ui.settings.CustomBasemapsContent
import net.techbuz.ridehud.ui.settings.LanguagePickerDialog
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
import net.techbuz.ridehud.ui.studio.ThemeGallery
import net.techbuz.ridehud.ui.studio.WatchPresence
import net.techbuz.ridehud.ui.theme.RideHudAppTheme
import net.techbuz.ridehud.ui.upgrade.SupportPromptDialog
import net.techbuz.ridehud.ui.upgrade.UpgradeDialog
import net.techbuz.ridehud.ui.upgrade.UpgradeOption
import net.techbuz.ridehud.ui.upgrade.UpgradeUiState
import net.techbuz.ridehud.data.settings.AppSeed
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.WatchHudStyle
import net.techbuz.ridehud.offline.valhalla.RideStyle
import java.io.File
import net.techbuz.ridehud.ui.group.GroupSeen
import net.techbuz.ridehud.ui.group.GroupSheet
import net.techbuz.ridehud.ui.group.PositionRateChoice
import net.techbuz.ridehud.ui.group.RiderFacts
import net.techbuz.ridehud.ui.group.RiderLookChoice
import net.techbuz.ridehud.ui.group.RiderMapPage
import net.techbuz.ridehud.ui.group.SafetyActions

// Robolectric never settles on a text field inside a dialog, so those few screens are checked on a device only.
internal class Screen(val name: String, val deviceOnly: Boolean = false, val content: @Composable () -> Unit)

@Composable
internal fun ScreenHost(screen: Screen) = RideHudAppTheme(dark = true, seed = AppSeed.EMERALD) {
    Surface(color = MaterialTheme.colorScheme.background) { Box { screen.content() } }
}

// Names stay short here, because a long name from the rider's own data may end in an ellipsis and a label may not.
private val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
private val point = route.geometry.last()
private val free = EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, true)
private val pro = EntitlementState(RideHudTier.PRO_LIFETIME, DistributionChannel.PLAY, true)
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
    onPositionRate = {},
)
private val accountActions = AccountActions({}, { _, _ -> }, { _, _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, { _, _ -> })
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
private fun Settings(sub: SettingsSub?, settings: RideHudSettings = RideHudSettings(), permissions: PhonePermissionState = PhonePermissionState(), link: WatchLinkStatus = WatchLinkStatus(checked = true), voiceTest: AudioTestState = AudioTestState.IDLE, content: @Composable () -> Unit = {}) = SettingsScreen(
    sub = sub, settings = settings, isDarkTheme = true, account = guest, watchLink = link,
    diagnostics = SettingsDiagnostics(12, 3, "0", 2, planName = "RideHud Pro", showProBadgeForStudio = true),
    actions = settingsActions, contentPadding = PaddingValues(), accountContent = content, offlineMapsContent = content, basemapsContent = content, studioContent = content,
    permissionState = permissions, voiceTest = voiceTest,
)

@Composable
private fun Account(account: AccountState, verification: PendingEmailVerification? = null, reset: PasswordResetUiState = PasswordResetUiState()) = Settings(SettingsSub.ACCOUNT) {
    AccountScreen(account, verification, reset, SyncScope.entries.associateWith { "3" }, null, true, false, accountActions, groupContent = { BlockedRidersRow {} })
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
private fun Trip(plan: RoutePlanState, access: EntitlementState = free, settings: RideHudSettings = RideHudSettings()) = TripSummary(plan, access, settings, tripActions.copy(templateNeedsPro = !access.isPro))

@Composable
private fun Place(role: TripRole, hasTrip: Boolean) =
    PlaceSheet(SelectedPlace("Cafe", point, type = "Cafe"), "2 km", role, hasTrip, 1, false, placeActions)

@Composable
private fun Download(status: RegionDownloadStatus) =
    MapDownloadPromptCard(MapDownloadPrompt.InProgress(RegionDownloadProgress(region.regionId, "Goa", status, 40_000_000, 90_000_000)), true, promptActions)

@Composable
private fun Saver(layout: BatterySaverLayout, tone: BatterySaverTone, tick: NavTickPayload = tick(), locked: Boolean = true, line: GroupLine? = null, sharing: RideSharing? = null) = BatterySaverRideOverlay(
    tick, RideHudSettings(batterySaverLayout = layout), tone, accentHex = "#39FF14", attributionLabel = "OpenStreetMap", useRouteOnlyCanvas = true,
    routeGeometry = route.geometry, rider = null, locked = locked, hiddenDestination = null, onWake = {}, onUnlock = {}, groupLine = line, sharing = sharing,
)

private fun regions(status: RegionDownloadStatus?) = OfflineMapsUiState(
    regions = listOf(InstalledRegion("goa.pmtiles", File("goa.pmtiles"), 90_000_000, regionId = "in-goa", displayName = "Goa", countryCode = "IN", buildDate = "2026-11-20")),
    catalog = BundledRegionCatalog.catalog,
    downloads = if (status == null) emptyMap() else mapOf(region.regionId to RegionDownloadProgress(region.regionId, "Goa", status, 40_000_000, 90_000_000)),
    entitlement = free,
)

internal val SCREENS: List<Screen> = buildList {
    fun screen(name: String, deviceOnly: Boolean = false, content: @Composable () -> Unit) = add(Screen(name, deviceOnly, content))

    screen("tabs") { RideHudNavigationBar(RideHudTab.EXPLORE) {} }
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
        Trip(plan.copy(requestedStyle = RideStyle.CURVY, avoid = RouteAvoid(true, true, true), start = SharedPoint(point, "Gate")), pro, RideHudSettings(developerReplayEnabled = true))
    }
    screen("trip: missing maps") { TripSummary(plan, free, RideHudSettings(), tripActions, mapNote = stringResource(R.string.map_prompt_route_title)) }
    screen("trip: minimized") { TripSummary(plan.copy(avoid = RouteAvoid(true, true, true)), free, RideHudSettings(), tripActions, minimized = true) }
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
    val routeActions = promptActions.copy(onClose = {})
    screen("map offer: route") { MapDownloadPromptCard(MapDownloadPrompt.RouteOffer(BundledRegionCatalog.catalog.regions.take(2)), true, routeActions) }
    screen("map offer: route, over the limit") {
        val regions = BundledRegionCatalog.catalog.regions
        MapDownloadPromptCard(MapDownloadPrompt.RouteOffer(regions.take(4), room = 1), true, routeActions)
    }
    for (room in listOf(1, 2)) screen("map offer: route, to choose, room for $room") {
        val regions = BundledRegionCatalog.catalog.regions
        MapDownloadPromptCard(MapDownloadPrompt.RouteOffer(regions.take(1), regions.subList(1, 3), room), true, routeActions)
    }
    for (status in listOf(RegionDownloadStatus.DOWNLOADING, RegionDownloadStatus.PAUSED, RegionDownloadStatus.FAILED)) screen("map offer: route, to choose, one is $status") {
        val regions = BundledRegionCatalog.catalog.regions
        val loading = listOf(RegionDownloadProgress(regions[0].regionId, regions[0].displayName, status))
        MapDownloadPromptCard(MapDownloadPrompt.RouteOffer(emptyList(), regions.subList(1, 3), room = 1, loading = loading), true, routeActions)
    }
    screen("map limit: route, unclear") { MapDownloadPromptCard(MapDownloadPrompt.LimitReached(2, aboutRoute = true), true, routeActions) }
    screen("map limit: route, download may be enough") { MapDownloadPromptCard(MapDownloadPrompt.LimitReached(2, aboutRoute = true, routeNeedsMore = false), true, routeActions) }
    screen("map limit: route") { MapDownloadPromptCard(MapDownloadPrompt.LimitReached(2, aboutRoute = true, routeNeeds = BundledRegionCatalog.catalog.regions.take(3)), true, routeActions) }
    screen("map limit") { MapDownloadPromptCard(MapDownloadPrompt.LimitReached(2), true, promptActions) }
    for (status in listOf(RegionDownloadStatus.DOWNLOADING, RegionDownloadStatus.PAUSED, RegionDownloadStatus.FAILED)) screen("map download: $status") { Download(status) }
    screen("map layers") {
        MapLayersSheet(RideHudSettings(), ThemeStudioState(), WatchPresence.CONNECTED, true, MapLayerActions({ _, _ -> }, {}, {}, {}, {}, {}, {}), {})
    }

    for (state in listOf(SessionState.NAVIGATING, SessionState.GPS_UNAVAILABLE, SessionState.OFF_ROUTE, SessionState.REROUTING, SessionState.ARRIVED)) {
        screen("banner: $state") { NavBanner(tick(state), RideHudSettings(), {}) }
    }
    screen("offline gap") { OfflineGapNote(stringResource(R.string.explore_offline_gap_none)) }
    for (access in listOf(free, pro)) {
        screen("resume ride, ${access.tier}") { RecoverySnackbar(recovered, access, {}, {}) }
    }
    screen("banner: long road") { NavBanner(tick().copy(roadName = "Jawaharlal Nehru Inner Ring Road"), RideHudSettings(), {}) }
    screen("banner: starting") { NavBanner(null, RideHudSettings(), {}) }
    for (type in ManeuverType.entries) screen("banner: turn $type") { NavBanner(tick(type = type).copy(roadName = null), RideHudSettings(), {}) }
    for (locked in listOf(false, true)) screen("ride menu locked=$locked") {
        RideBar(tick(), RideHudSettings(), "", true, {}, {}, "Tea", locked, rideMenu, passengerUnlocked = !locked)
    }
    screen("ride bar: starting") { RideBar(null, RideHudSettings(), "", false, {}, {}, null, false, rideMenu) }
    screen("speed") { SpeedBubble(104, RideHudSettings()) }
    screen("passenger unlock") { PassengerUnlockCard({}) }
    screen("leave ride: next stop") { LeaveRideSheet("Tea", {}, {}, {}) }
    screen("leave ride") { LeaveRideSheet(null, {}, {}, {}) }
    listOf(true, false).forEach { follow ->
        screen("locked ride actions, follow $follow") { Box(Modifier.padding(horizontal = 12.dp)) { LockedRideActions(follow, "OpenMapTiles, OpenStreetMap", {}, {}, {}) } }
    }
    screen("locked ride sheet: end a group ride") { Column { EndRideButton(isAsking = true, leavesGroup = true) {} } }
    screen("locked ride sheet") { ActiveNavSheet(tick(), RideHudSettings(), "", {}, "Tea") }
    for (layout in BatterySaverLayout.entries) for (tone in BatterySaverTone.entries) screen("dim view: $layout $tone") { Saver(layout, tone) }
    for (layout in BatterySaverLayout.entries) screen("dim view: $layout arriving") { Saver(layout, BatterySaverTone.DIMMED, tick(type = ManeuverType.ARRIVE), locked = false) }
    for (layout in BatterySaverLayout.entries) for (line in GroupSamples.lines.mapNotNull { it.inDimView() }.distinct()) screen("dim view: $layout $line") { Saver(layout, BatterySaverTone.DIMMED, locked = false, line = line, sharing = GroupSamples.everything.sharing) }
    for (layout in BatterySaverLayout.entries) screen("dim view: $layout locked, sharing") { Saver(layout, BatterySaverTone.BRIGHT_TURN, sharing = GroupSamples.everything.sharing) }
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
    screen("account: delete") {
        Settings(SettingsSub.ACCOUNT) {
            DeleteAccountCard("asha@example.com", true, true, stringResource(R.string.account_delete_failed, "support@techbuz.net"), false, true, {}, {}, {}, {})
        }
    }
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
        val options = listOf(UpgradeOption(RideHudTier.PRO_LIFETIME, "$29.99", null) {}, UpgradeOption(RideHudTier.PRO_SUBSCRIPTION, "$19.99", "P1Y") {})
        UpgradeDialog(free, UpgradeUiState(options, onLoadOffers = {}, onRestore = {}), {})
    }
    for ((name, text) in listOf("sign in" to R.string.upgrade_sign_in, "pending" to R.string.upgrade_payment_pending, "unverified" to R.string.upgrade_restore_unverified)) screen("plans: $name") { UpgradeDialog(free, UpgradeUiState(messageRes = text), {}) }

    for ((name, sample) in GroupSamples.screens) screen("group: $name") { GroupRideScreens(sample.first, sample.second, GroupActions(), seen = { GroupSamples.seen[name] ?: GroupSeen() }) }
    for (rider in listOf(GroupSamples.quiet, GroupSamples.lost, GroupSamples.underARoof, GroupSamples.lost.copy(gap = GroupSamples.away.gap, isOnRoute = false))) screen("group: details ${rider.freshness} ${rider.gap}") { RiderFacts(rider, UnitSystem.METRIC) {} }
    for (isBlocked in listOf(false, true)) screen("group: report and block, blocked=$isBlocked") { SafetyActions(isBlocked, isBusy = false, {}, {}) {} }
    for ((name, list) in GroupSamples.blockedLists) screen("group: blocked $name") { BlockedRidersSheet(list, {}, {}) {} }
    screen("group: riders on the map") { GroupSheet("Riders on the map", {}) { RiderLookChoice(RiderLook.ON_ROAD) {}; PositionRateChoice(PositionRate.EVERY_2_SECONDS) {} } }
    screen("group: last place") { RiderMapPage("Ravi", GroupSamples.quiet, GroupSamples.shared, GroupSamples.phone, PaddingValues(), { _, _, _ -> }) {} }
    for (text in listOf(R.string.group_card_waiting, R.string.group_card_requests, R.string.group_card_storage, R.string.group_card_invite, R.string.group_card_form)) screen("group card: $text") { GroupRideCard(GroupOnMap(text), {}) }
    GroupSamples.lines.forEachIndexed { i, line -> for (units in listOf(UnitSystem.METRIC, UnitSystem.IMPERIAL)) screen("group: line $i $units") { GroupLineCard(line, units) } }
    GroupSamples.lines.forEachIndexed { i, line -> screen("group: line $i, sharing") { GroupLineCard(line, UnitSystem.METRIC, GroupSamples.everything.sharing) } }
    screen("group: trip card") { TripSummary(plan, free, RideHudSettings(), tripActions.copy(onRideTogether = {})) }
    screen("group: template") { TripTemplatePage(templates.first(), pro, true, false, PaddingValues(), templateActions.copy(onRideTogether = {}), {}) }
    for (locked in listOf(false, true)) screen("group: ride menu locked=$locked") { RideBar(tick(), RideHudSettings(), "", true, {}, {}, null, locked, rideMenu.copy(groupText = R.string.group_menu_riders, onLeaveGroup = {})) }
    for (text in listOf(R.string.group_card_waiting, R.string.group_card_storage, R.string.group_card_invite, R.string.group_card_form) + RideEnding.entries.map { it.title }.distinct()) screen("group: ride menu $text") { RideBar(tick(), RideHudSettings(), "", true, {}, {}, null, false, rideMenu.copy(groupText = text)) }
    screen("group: leave ride") { LeaveRideSheet(null, {}, {}, {}, leavesGroup = true) }

    for (step in listOf(IncomingStep.ASK_ABOUT_RIDE, IncomingStep.ASK_BEFORE_PLANNING, IncomingStep.EXPLAIN_SHORT_LINK)) screen("shared place: $step") {
        val shared = if (step == IncomingStep.EXPLAIN_SHORT_LINK) SharedLocation.ShortLink else SharedLocation.Place(SharedPoint(point, "Beach"))
        IncomingLocationHandler(shared, step, IncomingLocationActions({}, {}, {}, {}))
    }
    screen("shared gpx") {
        IncomingGpxHandler(GpxDocument("Loop", listOf(GpxWaypoint("Tea", route.geometry[0]), GpxWaypoint("Beach", point)), emptyList()), ShareChecks(false, true, true), true, {}, {}, {}, {})
    }
}
