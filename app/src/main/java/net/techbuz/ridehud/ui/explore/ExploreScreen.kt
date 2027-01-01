package net.techbuz.ridehud.ui.explore

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedFilterChip
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.group.RideSharing
import net.techbuz.ridehud.data.map.CoverageLevel
import net.techbuz.ridehud.data.map.MapBounds
import net.techbuz.ridehud.data.map.download.MapDownloadPrompt
import net.techbuz.ridehud.data.map.online.NetworkState
import net.techbuz.ridehud.data.navigation.NearbyPlace
import net.techbuz.ridehud.data.navigation.PersistedActiveRoute
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.data.navigation.allowedFor
import net.techbuz.ridehud.data.pins.PinRole
import net.techbuz.ridehud.data.pins.SavedPlaceList
import net.techbuz.ridehud.data.settings.BasemapSourceType
import net.techbuz.ridehud.data.settings.BatterySaverLayout
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.data.share.OutgoingShare
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.domain.navigation.DROPPED_PIN
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RiderSafetyPolicy
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.map.MapBearing
import net.techbuz.ridehud.map.MapLibreHudView
import net.techbuz.ridehud.map.MapTap
import net.techbuz.ridehud.map.RiderMarker
import net.techbuz.ridehud.map.RiderPin
import net.techbuz.ridehud.ui.EditorStop
import net.techbuz.ridehud.ui.NearbyState
import net.techbuz.ridehud.ui.PhonePermissionState
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.RoutePlanState
import net.techbuz.ridehud.ui.SearchState
import net.techbuz.ridehud.ui.SelectedPlace
import net.techbuz.ridehud.ui.TripRole
import net.techbuz.ridehud.ui.ViewCoverage
import net.techbuz.ridehud.ui.components.AvatarBadge
import net.techbuz.ridehud.ui.components.GlanceText
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.SheetHandle
import net.techbuz.ridehud.ui.components.SyncTone
import net.techbuz.ridehud.ui.components.TextWithTrailing
import net.techbuz.ridehud.ui.i18n.joinWithAnd
import net.techbuz.ridehud.ui.ride.BatterySaverPolicy
import net.techbuz.ridehud.ui.ride.BatterySaverRideOverlay
import net.techbuz.ridehud.ui.ride.BatterySaverTone
import net.techbuz.ridehud.ui.ride.BrightTurnLatch
import net.techbuz.ridehud.ui.ride.IdleTouchClock
import net.techbuz.ridehud.ui.settings.AccountSummary
import net.techbuz.ridehud.ui.studio.WatchPresence
import net.techbuz.ridehud.ui.studio.hexColor
import net.techbuz.ridehud.ui.group.GroupLine
import net.techbuz.ridehud.ui.group.GroupLineCard
import net.techbuz.ridehud.ui.group.inDimView
import net.techbuz.ridehud.ui.theme.LocalRideHudColors
import net.techbuz.ridehud.ui.title
import net.techbuz.ridehud.ui.toSelectedPlace
import net.techbuz.ridehud.ui.tripRole
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.core.protocol.arrivesAtStop
import net.techbuz.ridehud.core.protocol.withSide
import net.techbuz.ridehud.offline.valhalla.RideStyle
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import okhttp3.Call

data class ExploreUiState(
    val settings: RideHudSettings,
    val spec: MapRenderSpec,
    val studio: ThemeStudioState,
    val watch: WatchPresence,
    val entitlement: EntitlementState,
    val showProBadgeForStudio: Boolean,
    val regionFiles: List<File>?,
    val viewCoverage: ViewCoverage? = null,
    val network: NetworkState = NetworkState(online = true),
    val mapPrompt: MapDownloadPrompt = MapDownloadPrompt.Hidden,
    // The planned route the prompt was made for.
    val mapPromptRouteId: String? = null,
    val mapHttpClient: Call.Factory? = null,
    val plan: RoutePlanState,
    val place: SelectedPlace? = null,
    val isPlaceSaved: Boolean = false,
    val nearby: NearbyState? = null,
    val choosingStop: Boolean = false,
    val editorStop: EditorStop? = null,
    val isNavigating: Boolean,
    val isFreeRoamActive: Boolean = false,
    val rideRoute: NavigationRoute?,
    val nextStop: String? = null,
    val voiceOn: Boolean = false,
    val tick: NavTickPayload?,
    val status: String,
    val pins: List<PinUi>,
    val placeLists: List<SavedPlaceList> = emptyList(),
    val homePin: PinUi? = null,
    val workPin: PinUi? = null,
    val account: AccountSummary,
    val recoverable: PersistedActiveRoute?,
    val isMotionLocked: Boolean,
    val isPassengerUnlocked: Boolean = false,
    val lockedPromptTick: Int = 0,
    val search: SearchState,
    // Live GPS while idle; navigation ticks take over once a ride starts.
    val currentFix: LocationFix? = null,
    val permissionState: PhonePermissionState = PhonePermissionState(),
    // Set when a shared place needs this screen, whose own overlays may be in the way.
    val sharedRequest: SharedRequest? = null,
    val batterySaverActive: Boolean = false,
    val batterySaverTone: BatterySaverTone = BatterySaverTone.DIMMED,
    val brightLatch: BrightTurnLatch = BrightTurnLatch(),
    val batterySaverHudAccentHex: String = "#39FF14",
    val blockingUiOpen: Boolean = false,
    val onExploreTab: Boolean = true,
    val group: GroupOnMap? = null,
)

// What the map says about the group ride, or a request to join one.
data class GroupOnMap(
    @StringRes val text: Int,
    // The row in the ride menu that opens the same page.
    @StringRes val menuText: Int = text,
    // False once the ride is over and only its ending is left to read.
    val canLeave: Boolean = true,
    val directionsAreShared: Boolean = false,
    // Under the turn card, only while the directions follow the shared route.
    val line: GroupLine? = null,
    // The other riders. Read by the map itself, because they change with every position.
    val pins: () -> List<RiderPin> = { emptyList() },
    // Null while this phone does not share where it is.
    val sharing: RideSharing? = null,
)

data class ExploreActions(
    val place: PlaceCommands,
    val trip: TripCommands,
    val ride: RideCommands,
    val share: ShareActions,
    val layers: MapLayerActions,
    val mapPrompt: MapPromptActions,
    val onOpenAccount: () -> Unit,
    val onMapViewport: (MapBounds, zoom: Double) -> Unit,
    val onOpenSavedPlaces: () -> Unit,
    val onSearchQuery: (String) -> Unit,
    val onSearchOnline: (String) -> Unit,
    val onSearchResult: (SearchResult) -> Unit,
    val onClearSearch: () -> Unit,
    val onPin: (PinUi) -> Unit,
    val onSharedRequestHandled: () -> Unit,
    val onResumeRecovered: () -> Unit,
    val onDiscardRecovered: () -> Unit,
    val onRequestLocationPermission: () -> Unit = {},
    val onRequestNotificationPermission: () -> Unit = {},
    val onSearchOverlayVisibilityChanged: (Boolean) -> Unit = {},
    val onOpenGroup: () -> Unit = {},
    val onLeaveGroup: () -> Unit = {},
)

data class PlaceCommands(
    val onMapTap: (MapTap) -> Unit,
    val onMapLongPress: (MapTap) -> Unit,
    val onOpen: (SelectedPlace) -> Unit,
    val onClose: () -> Unit,
    // Looks up an online result's position first, which is the only time opening a place costs a request.
    val withLocated: ((SelectedPlace) -> Unit) -> Unit,
    val onDirections: (startNow: Boolean) -> Unit,
    val onAddStop: () -> Unit,
    val onGoInstead: () -> Unit,
    val onSave: (label: String, point: GeoPoint, listId: String, role: PinRole) -> Unit,
    val onCopyCoordinates: (GeoPoint) -> Unit,
    val onOpenNearby: (NearbyPlace) -> Unit,
    val onCloseNearby: () -> Unit,
)

data class TripCommands(
    val onClear: () -> Unit,
    val onLeave: () -> Unit,
    val onProfile: (RiderProfile) -> Unit,
    val onRideStyle: (RideStyle) -> Unit,
    val onAvoid: (RouteAvoid) -> Unit,
    val onOpenPlans: (() -> Unit)?,
    val onPlanFromHere: () -> Unit,
    val onChooseStop: (Boolean) -> Unit,
    val onFindStop: (SearchResult) -> Unit,
    val onEditorStopHandled: () -> Unit,
    val onRemoveStop: (Int) -> Unit,
    val onEdit: (List<RouteStop>) -> Unit,
    val onStart: (useLiveGps: Boolean) -> Unit,
    val onReverse: () -> Unit = {},
    val onSaveTemplate: () -> Unit = {},
    val templateNeedsPro: Boolean = false,
    // Null while there are no group rides.
    val onRideTogether: (() -> Unit)? = null,
)

data class RideCommands(
    val onEnd: () -> Unit,
    val onSkipStop: () -> Unit,
    val onVoice: () -> Unit,
    val onEnterDim: () -> Unit,
    val onExitDim: () -> Unit,
    val onPassengerUnlock: (Boolean) -> Unit = {},
)

private val SyncOkDot = Color(0xFF22C55E)
private val SyncQueuedDot = Color(0xFFF59E0B)
private val SyncGuestDot = Color(0xFF6B7280)

enum class SharedRequest { SEARCH, PLAN }

private const val END_RIDE_CONFIRM_MS = 4_000L
internal const val PASSENGER_CARD_TIMEOUT_MS = 5_000L
internal const val PASSENGER_CARD_A11Y_TIMEOUT_MS = 12_000L
private val SHORT_SCREEN = 480.dp

internal fun passengerCardTimeoutMs(touchExploration: Boolean, recommendedMs: (Long) -> Long): Long {
    val base = if (touchExploration) PASSENGER_CARD_A11Y_TIMEOUT_MS else PASSENGER_CARD_TIMEOUT_MS
    return recommendedMs(base).coerceAtLeast(base)
}

@Composable
fun ExploreScreen(
    state: ExploreUiState,
    actions: ExploreActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    snackbar: @Composable () -> Unit = {},
) {
    var showLayers by rememberSaveable { mutableStateOf(false) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var showRouteOptions by rememberSaveable { mutableStateOf(false) }
    var showLeaveRide by rememberSaveable { mutableStateOf(false) }
    var showRideMenu by rememberSaveable { mutableStateOf(false) }
    // Kept while stops are added, because a rider who picks one often picks another.
    var tripMinimized by rememberSaveable { mutableStateOf(false) }
    // The route whose map card is open.
    var routeMapsFor by rememberSaveable { mutableStateOf<String?>(null) }
    var showWhereAmI by rememberSaveable { mutableStateOf(false) }
    var saving by rememberSaveable(stateSaver = SavingSaver) { mutableStateOf<RouteStop?>(null) }
    var sharing by rememberSaveable(stateSaver = SharingSaver) { mutableStateOf<OutgoingShare?>(null) }
    var draft by rememberSaveable(stateSaver = TripDraftSaver) { mutableStateOf<TripDraft?>(null) }
    // An open overlay keeps its own text, so a shared name needs a new one.
    var searchSession by rememberSaveable { mutableIntStateOf(0) }
    var followRider by rememberSaveable { mutableStateOf(true) }
    var northUp by rememberSaveable { mutableStateOf(false) }
    var wasNavigating by rememberSaveable { mutableStateOf(false) }
    var recenterRequests by remember { mutableIntStateOf(0) }
    var northRequests by remember { mutableIntStateOf(0) }
    var overviewRequests by remember { mutableIntStateOf(0) }
    var topHeightPx by remember { mutableIntStateOf(0) }
    var sheetHeightPx by remember { mutableIntStateOf(0) }
    var localLockedPromptTick by remember { mutableIntStateOf(0) }
    var showLockedCard by remember { mutableStateOf(false) }
    val bearing = remember { MapBearing() }
    val touchClock = remember { IdleTouchClock() }
    val context = LocalContext.current
    val accessibilityManager = LocalAccessibilityManager.current

    val navigating = state.isNavigating
    val batterySaver = navigating && state.batterySaverActive
    val plan = state.plan
    val planning = !navigating && (plan.destination != null || plan.isLocating)
    val place = state.place
    val nearby = state.nearby
    val editing = draft != null && planning
    val tick = state.tick
    val idleFix = state.currentFix
    // A moving rider should be watching the road, not choosing a download, even in free roam when controls stay unlocked.
    val movingForPrompt = RiderSafetyPolicy.isMoving(idleFix, System.currentTimeMillis()) ||
        RiderSafetyPolicy.isTextEntryLockedOut(tick?.speedKmh ?: 0)
    val showMapPrompt = !navigating && !planning && place == null && nearby == null && !showSearch && !movingForPrompt &&
        state.mapPrompt != MapDownloadPrompt.Hidden && !state.mapPrompt.aboutRoute
    val routePrompt = state.routePrompt.takeUnless { movingForPrompt }
    val showRouteMaps = routePrompt != null && routeMapsFor == plan.route?.routeId
    // The next route's card waits to be opened, like the first one.
    LaunchedEffect(showRouteMaps) { if (!showRouteMaps) routeMapsFor = null }
    val routeGeometry = if (navigating) state.rideRoute?.geometry.orEmpty() else plan.route?.geometry.orEmpty()
    val stops = if (navigating) state.rideRoute?.stops.orEmpty() else plan.stops
    val destination = if (navigating) {
        state.rideRoute?.let { ride -> ride.geometry.lastOrNull()?.let { RouteStop(it, ride.destinationLabel) } }
    } else {
        plan.destination?.let { RouteStop(it, plan.label ?: DROPPED_PIN) }
    }
    val rider = if (navigating && tick?.latitude != null && tick.longitude != null) {
        RiderMarker(GeoPoint(tick.latitude!!, tick.longitude!!), tick.headingDeg?.toDouble())
    } else if (!navigating && idleFix != null) {
        RiderMarker(idleFix.point, idleFix.bearingDegrees)
    } else {
        null
    }

    val readingPlace = place != null || nearby != null
    val overlayOpen = showSearch || showLayers || showRouteOptions || showLeaveRide || showRideMenu || showWhereAmI || saving != null || sharing != null || readingPlace || state.blockingUiOpen

    val autoDimMs = state.settings.batterySaverDelay.timeoutMs
    // Pause auto-dim while the passenger unlock card is visible so a short dim delay never cuts off an accessibility timeout.
    LaunchedEffect(navigating, batterySaver, autoDimMs, overlayOpen, showLockedCard, state.onExploreTab) {
        if (!navigating || batterySaver || autoDimMs == null || overlayOpen || showLockedCard || !state.onExploreTab) return@LaunchedEffect
        touchClock.markTouched()
        while (true) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - touchClock.lastTouchElapsedMs
            val remaining = autoDimMs - elapsed
            if (remaining <= 0L) {
                actions.ride.onEnterDim()
                return@LaunchedEffect
            }
            delay(remaining)
        }
    }

    // Re-engage auto-follow whenever a new turn-by-turn ride begins.
    LaunchedEffect(navigating) {
        if (navigating) {
            followRider = true
            // Turning the phone starts this again in the same ride, which must keep the rider's choice.
            if (!wasNavigating) northUp = false
        }
        wasNavigating = navigating
        showRideMenu = false
        showLeaveRide = false
    }

    LaunchedEffect(planning) {
        if (!planning) {
            draft = null
            showRouteOptions = false
            tripMinimized = false
        }
    }

    LaunchedEffect(editing, state.editorStop) {
        val added = state.editorStop ?: return@LaunchedEffect
        if (editing && added is EditorStop.Finding) return@LaunchedEffect
        if (editing && added is EditorStop.Found) draft = draft?.add(added.stop, plan.start?.point ?: rider?.point)
        actions.trip.onEditorStopHandled()
    }

    val focus = when {
        batterySaver -> emptyList()
        place != null -> listOfNotNull(place.point)
        else -> nearby?.results.orEmpty().mapNotNull { it.place.point }
    }

    // The map stops following while a place is open on it, and picks the rider up again when it closes. The compass turns following back on, so each new place or list stops it again.
    var leftRiderForPlace by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(navigating, readingPlace, focus) {
        if (navigating && readingPlace) {
            leftRiderForPlace = true
            followRider = false
        } else if (leftRiderForPlace) {
            leftRiderForPlace = false
            followRider = true
            recenterRequests += 1
        }
    }

    LaunchedEffect(state.sharedRequest) {
        val request = state.sharedRequest ?: return@LaunchedEffect
        showLayers = false
        showRouteOptions = false
        showLeaveRide = false
        showRideMenu = false
        showWhereAmI = false
        routeMapsFor = null
        saving = null
        sharing = null
        draft = null
        actions.place.onClose()
        actions.place.onCloseNearby()
        actions.trip.onChooseStop(false)
        showSearch = request == SharedRequest.SEARCH
        if (!showSearch) actions.onClearSearch()
        searchSession += 1
        actions.onSharedRequestHandled()
    }

    LaunchedEffect(showSearch) {
        actions.onSearchOverlayVisibilityChanged(showSearch)
    }

    // Exit Battery Saver whenever anything opens over the ride.
    LaunchedEffect(batterySaver, overlayOpen) {
        if (batterySaver && overlayOpen) actions.ride.onExitDim()
    }

    // Close open distracting sheets and dialogs as soon as the riding lock engages.
    LaunchedEffect(state.isMotionLocked) {
        if (state.isMotionLocked) {
            showSearch = false
            showLayers = false
            showWhereAmI = false
            sharing = null
            saving = null
            actions.trip.onChooseStop(false)
        }
    }

    val promptTick = state.lockedPromptTick + localLockedPromptTick
    var lastHandledPromptTick by remember { mutableIntStateOf(promptTick) }
    LaunchedEffect(promptTick) {
        if (promptTick == lastHandledPromptTick) return@LaunchedEffect
        lastHandledPromptTick = promptTick
        if (!batterySaver && state.isMotionLocked) {
            showLockedCard = true
            val touchExploration = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
            val timeoutMs = passengerCardTimeoutMs(touchExploration) { base ->
                accessibilityManager?.calculateRecommendedTimeoutMillis(base, containsIcons = true, containsText = true, containsControls = true) ?: base
            }
            delay(timeoutMs)
            showLockedCard = false
        }
    }

    LaunchedEffect(state.isMotionLocked, batterySaver, showLeaveRide) {
        if (!state.isMotionLocked || batterySaver || showLeaveRide) showLockedCard = false
    }

    fun showLockedPrompt() {
        if (!batterySaver && state.isMotionLocked) localLockedPromptTick += 1
    }

    fun openSearch() {
        searchSession += 1
        showSearch = true
    }

    fun addStop() {
        actions.trip.onChooseStop(true)
        openSearch()
    }

    fun closeSearch() {
        showSearch = false
        actions.trip.onChooseStop(false)
        actions.onClearSearch()
    }

    fun openNearby(kind: NearbyPlace) {
        closeSearch()
        actions.place.onOpenNearby(kind)
    }

    fun shareTrip() {
        val end = destination ?: return
        sharing = OutgoingShare.Trip(
            destination = SharedPoint(end.point, end.label),
            stops = stops.map { SharedPoint(it.point, it.label) },
            profile = if (navigating) state.rideRoute?.riderProfile ?: plan.profile else plan.profile,
            from = plan.start?.point.takeIf { !navigating },
        )
    }

    fun recenter() {
        followRider = true
        recenterRequests += 1
    }

    // Back closes one layer at a time. The handler added last wins, so the lowest layer comes first.
    val arrived = tick?.state == SessionState.ARRIVED
    BackHandler(enabled = state.onExploreTab && navigating && !batterySaver && !arrived) { showLeaveRide = true }
    BackHandler(enabled = state.onExploreTab && planning) { actions.trip.onLeave() }
    BackHandler(enabled = state.onExploreTab && showRouteMaps) { routeMapsFor = null }
    BackHandler(enabled = state.onExploreTab && nearby != null) { actions.place.onCloseNearby() }
    BackHandler(enabled = state.onExploreTab && place != null) {
        actions.place.onClose()
        if (place?.fromSearch == true) openSearch()
    }
    BackHandler(enabled = state.onExploreTab && showRideMenu) { showRideMenu = false }
    BackHandler(enabled = state.onExploreTab && editing) { draft = null }
    BackHandler(enabled = state.onExploreTab && showSearch) { closeSearch() }

    val usesMapInSaver = state.settings.batterySaverLayout != BatterySaverLayout.TURN_ONLY
    val useRouteOnlyCanvas = state.spec.basemap.isRasterTileServer || state.spec.basemap.isExternalStyleJson
    val mapOccludedBySaver = batterySaver && (!usesMapInSaver || useRouteOnlyCanvas)
    val activeSpec = if (batterySaver && !mapOccludedBySaver) {
        BatterySaverPolicy.wireframeMapSpec(state.spec, state.batterySaverTone, state.batterySaverHudAccentHex)
    } else {
        state.spec
    }
    val riderPins = state.group?.pins ?: { emptyList() }
    val riderPinStyle = BatterySaverPolicy.riderPinStyle(batterySaver, state.batterySaverTone, state.settings.riderLook)
    val attributionLabel = state.settings.basemap.attributionLabel(state.viewCoverage.fullyOfflineRegions())
    val statusBar = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // Sideways, the camera cut-out and the navigation buttons sit beside the map.
    val sideInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.any { it.pressed }) touchClock.markTouched()
                    }
                }
            },
    ) {
        val topHeight = with(LocalDensity.current) { topHeightPx.toDp() } + statusBar + 16.dp
        val sheetShown = readingPlace || planning || showMapPrompt
        val mapTappable = !batterySaver && !editing
        // A phone mounted sideways has no height for cards above and below the map, so they share a panel on the left.
        val sidePanel = maxWidth > maxHeight && maxHeight < SHORT_SCREEN
        val panelWidth = (maxWidth * 0.46f).coerceAtMost(420.dp)
        val cardWidth = if (sidePanel) Modifier.width(panelWidth) else Modifier.fillMaxWidth()
        MapLibreHudView(
            regionFiles = state.regionFiles,
            spec = activeSpec,
            routeGeometry = routeGeometry,
            destinationPin = destination?.point,
            savedPins = if (batterySaver) emptyList() else state.pins.map { it.point },
            stopPins = stops.map { it.point },
            rider = rider,
            followRider = if (batterySaver) true else (navigating && followRider),
            cameraPadding = if (sidePanel && !batterySaver) {
                PaddingValues(start = if (sheetShown || navigating) panelWidth + 24.dp else 0.dp, top = statusBar + 16.dp, bottom = 40.dp)
            } else PaddingValues(
                top = when {
                    batterySaver -> 140.dp
                    navigating -> 150.dp
                    // Capped with the bottom, so a short screen keeps a strip of map to fit the route into.
                    else -> topHeight.coerceIn(120.dp, (maxHeight * 0.4f).coerceAtLeast(120.dp))
                },
                bottom = when {
                    batterySaver -> 120.dp
                    // The sheet's height depends on what it lists, so clear its measured size plus the credit row.
                    sheetShown && sheetHeightPx > 0 ->
                        (with(LocalDensity.current) { sheetHeightPx.toDp() } + contentPadding.calculateBottomPadding() + 82.dp)
                            .coerceAtMost((maxHeight - 340.dp).coerceAtLeast(230.dp))
                    navigating -> 230.dp
                    else -> 110.dp
                },
            ),
            onMapLongClick = { tap -> if (mapTappable) actions.place.onMapLongPress(tap) },
            onMapClick = { tap ->
                if (mapTappable) {
                    showRideMenu = false
                    actions.place.onMapTap(tap)
                }
            },
            onUserPannedMap = {
                if (navigating && !batterySaver) followRider = false
            },
            navigating = navigating,
            resultPins = if (batterySaver) emptyList() else nearby?.results.orEmpty().mapNotNull { it.place.point },
            selectedPin = place?.point.takeIf { !batterySaver },
            riderPins = riderPins,
            riderPinStyle = riderPinStyle,
            focus = focus,
            northUp = northUp,
            northRequests = northRequests,
            overviewRequests = overviewRequests,
            bearing = bearing,
            paused = mapOccludedBySaver,
            followMotion = BatterySaverPolicy.mapMotion(batterySaver, state.batterySaverTone, state.settings.dimMapMotion),
            modifier = Modifier.fillMaxSize(),
            recenterRequests = recenterRequests,
            onTilted = if (batterySaver) null else ({ is3d -> if (is3d != state.settings.camera3d) actions.layers.onToggleCamera() }),
            httpClient = state.mapHttpClient,
            onViewport = actions.onMapViewport,
        )

        val showsHorizon = !batterySaver && state.settings.camera3d && !state.spec.basemap.isExternalStyleJson && !state.spec.basemap.isRasterTileServer
        AnimatedVisibility(showsHorizon, enter = fadeIn(), exit = fadeOut()) {
            // Blends the tilted camera horizon edge into the active map theme background behind the top chrome.
            val bg = hexColor(state.spec.effectiveTokens.background)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.28f)
                    .background(Brush.verticalGradient(0f to bg, 0.5f to bg.copy(alpha = 0.7f), 1f to Color.Transparent)),
            )
        }

        if (batterySaver) {
            BatterySaverRideOverlay(
                tick = tick,
                settings = state.settings,
                tone = state.batterySaverTone,
                brightLatch = state.brightLatch,
                accentHex = state.batterySaverHudAccentHex,
                attributionLabel = attributionLabel,
                useRouteOnlyCanvas = useRouteOnlyCanvas,
                routeGeometry = routeGeometry,
                rider = rider,
                riderPins = riderPins,
                riderPinStyle = riderPinStyle,
                locked = false,
                hiddenDestination = null,
                groupLine = state.group?.line?.inDimView(),
                sharing = state.group?.sharing,
                onWake = actions.ride.onExitDim,
            )
            Box(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 120.dp)) { snackbar() }
        } else {
            val topCards: @Composable () -> Unit = {
                Column(modifier = cardWidth.onSizeChanged { topHeightPx = it.height }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val edited = draft
                    when {
                        // In the side panel an open sheet needs this height, and would lie over the search bar.
                        sidePanel && readingPlace && !navigating && !planning -> Unit
                        navigating -> TurnAndGroup(
                            tick = tick,
                            settings = state.settings,
                            onSearch = if (state.isMotionLocked) ::showLockedPrompt else ::openSearch,
                            line = state.group?.line,
                            sharing = state.group?.sharing,
                        )
                        edited != null && planning -> StopEditor(
                            draft = edited,
                            startLabel = plan.start?.title() ?: stringResource(R.string.explore_your_location),
                            onChange = { draft = it },
                            onAdd = ::addStop,
                            finding = (state.editorStop as? EditorStop.Finding)?.name,
                            onDiscard = { draft = null },
                            onDone = {
                                draft = null
                                actions.trip.onEdit(edited.places)
                            },
                            // Leaves the route and its Start button in view under a long trip.
                            modifier = Modifier.heightIn(max = (this@BoxWithConstraints.maxHeight * if (sidePanel) 0.9f else 0.62f).coerceAtLeast(220.dp)),
                        )
                        planning -> TripCard(
                            plan = plan,
                            onOpen = { actions.place.onOpen(SelectedPlace(it.label.ifBlank { DROPPED_PIN }, it.point)) },
                            onEdit = {
                                // A stop added or removed from an open sheet would be lost when the draft is saved.
                                actions.place.onClose()
                                actions.place.onCloseNearby()
                                actions.onClearSearch()
                                destination?.let { draft = TripDraft.of(stops, it) }
                            },
                            onAddStop = ::addStop,
                        )
                        else -> {
                            SearchPill(account = state.account, onSearch = ::openSearch, onAvatar = actions.onOpenAccount)
                            if (place == null) {
                                QuickChips(
                                    homePin = state.homePin,
                                    workPin = state.workPin,
                                    onPin = actions.onPin,
                                    onNearby = ::openNearby,
                                    selected = nearby?.kind,
                                    onWhereAmI = { showWhereAmI = true },
                                ) { if (state.isFreeRoamActive) FreeRoamChip() }
                            }
                            if (!readingPlace) {
                                PermissionBanner(
                                    permissionState = state.permissionState,
                                    onAllowLocation = actions.onRequestLocationPermission,
                                    onAllowNotifications = actions.onRequestNotificationPermission,
                                )
                                state.group?.let { GroupRideCard(it, actions.onOpenGroup) }
                                state.recoverable?.let { RecoverySnackbar(it, state.entitlement, actions.onDiscardRecovered, actions.onResumeRecovered) }
                            }
                        }
                    }
                }
            }
            val mapButtons: @Composable () -> Unit = {
                if (navigating) {
                    RideButtons(
                        bearing = bearing,
                        northUp = northUp,
                        voiceOn = state.voiceOn,
                        onNorthUp = {
                            northUp = !northUp
                            recenter()
                        },
                        onVoice = actions.ride.onVoice,
                        onOverview = {
                            followRider = false
                            overviewRequests += 1
                        },
                    )
                } else if (!editing) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        MapButton(RideHudIcons.Layers, stringResource(R.string.explore_cd_map_layers), { showLayers = true })
                        CompassButton(bearing, stringResource(R.string.explore_cd_north_up), { northRequests += 1 })
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .windowInsetsPadding(sideInsets)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!sidePanel) topCards()
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (sidePanel) topCards()
                    // The layers sheet covers the lower credit while the map above it is still in view.
                    if (showLayers) AttributionPill(attributionLabel)
                    Spacer(Modifier.weight(1f))
                    mapButtons()
                }
            }

            // Map credit is a licence term, so it stays on screen in every state.
            val mapCorner: @Composable (Modifier) -> Unit = { corner ->
                Row(modifier = corner, verticalAlignment = Alignment.Bottom) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.BottomStart) { AttributionPill(attributionLabel) }
                    if (!navigating) {
                        Spacer(Modifier.width(8.dp))
                        MapButton(RideHudIcons.Crosshair, stringResource(R.string.explore_cd_center_location), {
                            if (state.permissionState.fineLocationGranted) recenterRequests += 1 else actions.onRequestLocationPermission()
                        })
                    }
                }
            }
            if (sidePanel) {
                mapCorner(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .windowInsetsPadding(sideInsets)
                        .padding(bottom = contentPadding.calculateBottomPadding())
                        .padding(12.dp)
                        .width(this@BoxWithConstraints.maxWidth - panelWidth - 84.dp),
                )
            }

            Column(
                modifier = Modifier
                    .align(if (sidePanel) Alignment.BottomStart else Alignment.BottomCenter)
                    .windowInsetsPadding(sideInsets)
                    // Never over the next turn or the trip, however tall the sheet or the font.
                    .padding(top = if (navigating || planning) topHeight else 0.dp)
                    .padding(bottom = contentPadding.calculateBottomPadding())
                    .padding(12.dp)
                    .then(cardWidth),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Bottom),
            ) {
                offlineGapNote(context, state.settings, state.network.online, state.viewCoverage)?.let { OfflineGapNote(it) }
                // An open sheet needs the whole height of the side panel.
                if (navigating && !(sidePanel && (showRideMenu || readingPlace || showLockedCard))) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                        SpeedBubble(tick?.speedKmh ?: 0, state.settings)
                        Spacer(Modifier.weight(1f))
                        if (!followRider && !readingPlace) {
                            val recenterLabel = stringResource(R.string.explore_recenter)
                            ExtendedFloatingActionButton(
                                onClick = ::recenter,
                                shape = CircleShape,
                                containerColor = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                // This button hides its text from TalkBack and reads the icon's label instead.
                                icon = { Icon(RideHudIcons.Crosshair, contentDescription = recenterLabel, modifier = Modifier.size(20.dp)) },
                                text = { Text(recenterLabel, fontWeight = FontWeight.Bold) },
                            )
                        }
                    }
                }
                if (!sidePanel) mapCorner(Modifier.fillMaxWidth())
                if (!showSearch) snackbar()
                if (showLockedCard && navigating && state.isMotionLocked) {
                    PassengerUnlockCard(
                        onUnlock = {
                            showLockedCard = false
                            actions.ride.onPassengerUnlock(true)
                        },
                    )
                }
                Box(modifier = Modifier.onSizeChanged { sheetHeightPx = it.height }) {
                    val tallest = if (sidePanel) Modifier else Modifier.heightIn(max = this@BoxWithConstraints.maxHeight * 0.6f)
                    when {
                        place != null -> {
                            val role = remember(place, stops, destination) { tripRole(place, stops, destination) }
                            val offset = remember(place.point, routeGeometry) {
                                place.point?.takeIf { routeGeometry.size >= 2 }?.let { RouteLine(routeGeometry).offsetOf(it).offMeters }
                            }
                            PlaceSheet(
                                place = place,
                                distance = if (role == TripRole.None) placeDistance(context, place.point, offset, rider?.point, state.settings.unitSystem) else null,
                                role = role,
                                hasTrip = destination != null,
                                stopCount = stops.size,
                                isSaved = state.isPlaceSaved,
                                riding = navigating,
                                tripBusy = !navigating && plan.isAddingStop,
                                modifier = tallest.verticalScroll(rememberScrollState()),
                                actions = PlaceActions(
                                    onDirections = { actions.place.onDirections(false) },
                                    onStart = { actions.place.onDirections(true) },
                                    onAddStop = actions.place.onAddStop,
                                    onGoInstead = actions.place.onGoInstead,
                                    onRemoveStop = actions.trip.onRemoveStop,
                                    onSave = { actions.place.withLocated { found -> found.point?.let { saving = RouteStop(it, found.name) } } },
                                    onShare = { actions.place.withLocated { found -> found.point?.let { sharing = OutgoingShare.Place(SharedPoint(it, found.name)) } } },
                                    onCopyCoordinates = { place.point?.let(actions.place.onCopyCoordinates) },
                                    onClose = {
                                        actions.place.onClose()
                                        actions.onClearSearch()
                                    },
                                ),
                            )
                        }
                        nearby != null -> NearbySheet(
                            state = nearby,
                            units = state.settings.unitSystem,
                            onOpen = { actions.place.onOpen(it.place.toSelectedPlace()) },
                            onClose = actions.place.onCloseNearby,
                        )
                        navigating -> RideBar(
                            tick = tick,
                            settings = state.settings,
                            status = state.status,
                            expanded = showRideMenu,
                            onExpand = { showRideMenu = it },
                            onLeave = { if (arrived) actions.ride.onEnd() else showLeaveRide = true },
                            nextStop = state.nextStop,
                            motionLocked = state.isMotionLocked,
                            passengerUnlocked = state.isPassengerUnlocked,
                            actions = RideMenuActions(
                                onSkipStop = actions.ride.onSkipStop,
                                onAddStop = ::addStop,
                                onShare = ::shareTrip,
                                onLayers = { showLayers = true },
                                onDim = actions.ride.onEnterDim,
                                onLocked = ::showLockedPrompt,
                                onLockAgain = { actions.ride.onPassengerUnlock(false) },
                                onWhereAmI = { showWhereAmI = true },
                                groupText = state.group?.menuText,
                                onOpenGroup = actions.onOpenGroup,
                                onLeaveGroup = actions.onLeaveGroup.takeIf { state.group?.canLeave == true },
                            ),
                        )
                        editing -> Unit
                        routePrompt != null && showRouteMaps -> MapDownloadPromptCard(
                            prompt = routePrompt,
                            waitsForWifi = state.settings.wifiOnlyDownloads && !state.network.unmetered,
                            actions = actions.mapPrompt.copy(
                                // Back to the trip, so Start stays within reach while the maps load.
                                onDownload = {
                                    routeMapsFor = null
                                    actions.mapPrompt.onDownload(it)
                                },
                                onHideDownload = {
                                    routeMapsFor = null
                                    actions.mapPrompt.onHideDownload(it)
                                },
                                onClose = { routeMapsFor = null },
                            ),
                        )
                        planning -> TripSummary(
                            plan = plan,
                            entitlement = state.entitlement,
                            settings = state.settings,
                            modifier = tallest,
                            // The side panel shows only part of the summary, and Start must not need scrolling.
                            startFirst = sidePanel,
                            minimized = tripMinimized,
                            onMinimize = { tripMinimized = it },
                            mapNote = routePrompt?.let { routeMapNote(context, it) },
                            onMapNote = { routeMapsFor = plan.route?.routeId },
                            actions = TripActions(
                                onClose = actions.trip.onClear,
                                onProfile = actions.trip.onProfile,
                                onRideStyle = actions.trip.onRideStyle,
                                onOpenPlans = actions.trip.onOpenPlans,
                                onOptions = { showRouteOptions = true },
                                onPlanFromHere = actions.trip.onPlanFromHere,
                                onAddStop = ::addStop,
                                onShare = ::shareTrip,
                                onStart = actions.trip.onStart,
                                onReverse = actions.trip.onReverse,
                                onSaveTemplate = actions.trip.onSaveTemplate,
                                templateNeedsPro = actions.trip.templateNeedsPro,
                                onRideTogether = actions.trip.onRideTogether,
                            ),
                        )
                        showMapPrompt -> MapDownloadPromptCard(
                            prompt = state.mapPrompt,
                            waitsForWifi = state.settings.wifiOnlyDownloads && !state.network.unmetered,
                            actions = actions.mapPrompt,
                        )
                    }
                }
            }
        }

        if (showSearch) {
            key(searchSession) {
                InlineSearchOverlay(
                    search = state.search,
                    choosingStop = state.choosingStop,
                    showNearby = !editing,
                    pins = state.pins,
                    homePin = state.homePin,
                    workPin = state.workPin,
                    onDismiss = ::closeSearch,
                    onQuery = actions.onSearchQuery,
                    onSearchOnline = actions.onSearchOnline,
                    onNearby = ::openNearby,
                    onResult = { result ->
                        showSearch = false
                        if (editing) {
                            actions.trip.onChooseStop(false)
                            actions.trip.onFindStop(result)
                        } else {
                            actions.onSearchResult(result)
                        }
                    },
                    onPin = { pin ->
                        showSearch = false
                        actions.onClearSearch()
                        if (editing) {
                            actions.trip.onChooseStop(false)
                            draft = draft?.add(RouteStop(pin.point, pin.label), plan.start?.point ?: rider?.point)
                        } else {
                            actions.onPin(pin)
                        }
                    },
                    onSetHomeOrWorkHint = {
                        closeSearch()
                        actions.onOpenSavedPlaces()
                    },
                )
            }
            Box(Modifier.align(Alignment.BottomCenter).imePadding().padding(bottom = contentPadding.calculateBottomPadding())) { snackbar() }
        }
    }

    if (showLayers) {
        MapLayersSheet(
            settings = state.settings,
            studio = state.studio,
            watch = state.watch,
            showProBadgeForStudio = state.showProBadgeForStudio,
            actions = actions.layers.copy(
                onOpenBasemaps = {
                    showLayers = false
                    actions.layers.onOpenBasemaps()
                },
                onOpenStudio = {
                    showLayers = false
                    actions.layers.onOpenStudio()
                },
            ),
            onDismiss = { showLayers = false },
        )
    }

    if (showRouteOptions) RouteOptionsSheet(plan.avoid, plan.profile, actions.trip.onAvoid, onDismiss = { showRouteOptions = false })

    if (showLeaveRide && navigating) {
        LeaveRideSheet(state.nextStop, onSkip = actions.ride.onSkipStop, onEnd = actions.ride.onEnd, onDismiss = { showLeaveRide = false }, leavesGroup = state.group?.directionsAreShared == true)
    }

    if (showWhereAmI) {
        val title = stringResource(R.string.where_am_i_title)
        WhereAmISheet(
            fix = idleFix,
            locationAllowed = state.permissionState.fineLocationGranted,
            units = state.settings.unitSystem,
            onAllowLocation = actions.onRequestLocationPermission,
            onSend = { actions.share.onSendText(title, it) },
            onCopy = actions.share.onCopyText,
            onDismiss = { showWhereAmI = false },
        )
    }

    sharing?.let { ShareSheet(it, here = rider?.point, actions = actions.share, onDismiss = { sharing = null }) }

    saving?.let { target ->
        SavePlaceDialog(
            initialLabel = target.label,
            lists = state.placeLists,
            onDismiss = { saving = null },
            onSave = { label, listId, role ->
                saving = null
                actions.place.onSave(label, target.point, listId, role)
            },
        )
    }
}

// A straight line is all that is known before the rider asks for a route, so the text says so.
internal fun placeDistance(context: Context, point: GeoPoint?, metersFromRoute: Double?, rider: GeoPoint?, units: UnitSystem): String? = when {
    point == null -> null
    metersFromRoute != null && metersFromRoute < 30 -> context.getString(R.string.explore_on_your_route)
    metersFromRoute != null -> context.getString(R.string.explore_distance_from_route, RideHudFormat.distance(context, metersFromRoute.roundToInt(), units))
    rider != null -> context.getString(R.string.explore_distance_straight_line, RideHudFormat.distance(context, ReplayNavigationEngine.haversineMeters(rider, point).roundToInt(), units))
    else -> null
}

@Composable
internal fun FreeRoamChip() {
    ElevatedFilterChip(
        selected = true,
        onClick = {},
        leadingIcon = { Icon(RideHudIcons.Watch, contentDescription = null, modifier = Modifier.size(16.dp)) },
        label = { Text(stringResource(R.string.explore_watch_free_roam)) },
    )
}

// After Undo the plan can be a step ahead of the prompt, which still speaks about the other route.
internal val ExploreUiState.routePrompt: MapDownloadPrompt?
    get() = mapPrompt.takeIf { it.aboutRoute && !isNavigating && plan.route != null && plan.route.routeId == mapPromptRouteId }

// Says why part of the map is blank, so a rider without signal does not take it for a fault.
internal fun offlineGapNote(context: Context, settings: RideHudSettings, online: Boolean, coverage: ViewCoverage?): String? = when {
    online || coverage == null || settings.basemap.sourceType != BasemapSourceType.AUTOMATIC -> null
    coverage.level == CoverageLevel.NONE -> context.getString(R.string.explore_offline_gap_none)
    coverage.level == CoverageLevel.PARTIAL -> context.getString(R.string.explore_offline_gap_partial, joinWithAnd(context, coverage.regionNames))
    else -> null
}

@Composable
internal fun OfflineGapNote(text: String) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
    }
}

@Composable
internal fun SearchPill(account: AccountSummary, onSearch: () -> Unit, onAvatar: () -> Unit) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(RideHudIcons.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Text(
                text = stringResource(R.string.explore_search_pill_placeholder),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .weight(1f)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.explore_cd_open_search), onClick = onSearch)
                    .padding(vertical = 12.dp),
            )
            val dot = when (account.tone) {
                SyncTone.OK -> SyncOkDot
                SyncTone.QUEUED -> SyncQueuedDot
                SyncTone.GUEST -> SyncGuestDot
            }
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.explore_cd_account_sync), onClick = onAvatar),
                contentAlignment = Alignment.Center,
            ) {
                AvatarBadge(account.initials, size = 34, dotColor = dot)
            }
        }
    }
}

@Composable
internal fun PermissionBanner(
    permissionState: PhonePermissionState,
    onAllowLocation: () -> Unit,
    onAllowNotifications: () -> Unit,
) {
    val (message, action) = when {
        !permissionState.fineLocationGranted && permissionState.coarseLocationGranted ->
            stringResource(R.string.explore_permission_coarse_location) to onAllowLocation
        !permissionState.fineLocationGranted ->
            stringResource(R.string.explore_permission_location) to onAllowLocation
        !permissionState.notificationsGranted ->
            stringResource(R.string.explore_permission_notifications) to onAllowNotifications
        else -> return
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        TextWithTrailing(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            trailing = { TextButton(onClick = action) { Text(stringResource(R.string.explore_action_allow)) } },
        ) { Text(message, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium) }
    }
}

@Composable
internal fun GroupRideCard(group: GroupOnMap, onOpen: () -> Unit) {
    Surface(
        onClick = onOpen,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        RideHudListItem(stringResource(R.string.group_card_title), subtitle = stringResource(group.text), leadingIcon = RideHudIcons.User)
    }
}

@Composable
internal fun RecoverySnackbar(route: PersistedActiveRoute, entitlement: EntitlementState, onDiscard: () -> Unit, onResume: () -> Unit) {
    // A shared route keeps its style, as in replanIfUnavailable.
    val replan = route.groupRouteId == null && route.appliedStyle.allowedFor(route.riderProfile, entitlement) != route.appliedStyle
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        TextWithTrailing(
            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            trailing = {
                TextButton(onClick = onDiscard) { Text(stringResource(R.string.explore_action_discard)) }
                TextButton(onClick = onResume) {
                    Text(stringResource(if (replan) R.string.explore_action_replan else R.string.explore_action_resume))
                }
            },
        ) {
            Text(
                text = stringResource(
                    if (replan) R.string.explore_recovery_replan_prompt else R.string.explore_recovery_resume_prompt,
                    route.destinationLabel,
                ),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

// The lock screen passes no onSearch, and names the destination here so that it is never shown.
// The turn comes first, so that nothing the group does moves or covers it.
@Composable
internal fun TurnAndGroup(tick: NavTickPayload?, settings: RideHudSettings, onSearch: () -> Unit, line: GroupLine?, sharing: RideSharing? = null) {
    NavBanner(tick, settings, onSearch)
    if (line != null) GroupLineCard(line, settings.unitSystem, sharing)
}

@Composable
internal fun NavBanner(tick: NavTickPayload?, settings: RideHudSettings, onSearch: (() -> Unit)?, hiddenDestination: String? = null) {
    val context = LocalContext.current
    val rideHud = LocalRideHudColors.current
    val (bg, fg) = when (tick?.state) {
        SessionState.GPS_UNAVAILABLE -> rideHud.warnContainer to rideHud.warn
        SessionState.OFF_ROUTE, SessionState.REROUTING -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    }
    val headline = when (tick?.state) {
        null -> stringResource(R.string.ride_state_starting)
        SessionState.GPS_UNAVAILABLE -> stringResource(R.string.ride_state_gps_lost)
        SessionState.OFF_ROUTE -> stringResource(R.string.ride_state_off_route)
        SessionState.REROUTING -> stringResource(R.string.ride_state_rerouting)
        SessionState.ARRIVED -> stringResource(R.string.ride_state_arrived)
        else -> RideHudFormat.distance(context, tick.distanceToManeuverMeters, settings.unitSystem)
    }
    val road = tick?.let {
        val name = if (hiddenDestination != null) RideHudFormat.publicRoadName(it.maneuverType, it.roadName, hiddenDestination) else it.roadName
        if (name == null && it.arrivesAtStop) stringResource(R.string.ride_arrive_at_stop)
        else RideHudFormat.instruction(context, it.maneuverType, it.maneuverModifier, name)
    } ?: stringResource(R.string.ride_waiting_for_fix)
    Surface(shape = MaterialTheme.shapes.medium, color = bg, contentColor = fg, shadowElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                ManeuverGlyph(tick?.maneuverType ?: ManeuverType.STRAIGHT, tick?.maneuverModifier ?: ManeuverModifier.NONE, fg, Modifier.size(28.dp))
            }
            Column(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                GlanceText(headline, fontSize = 24.sp)
                Text(road, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            if (onSearch != null) IconButton(onClick = onSearch) { Icon(RideHudIcons.Search, contentDescription = stringResource(R.string.explore_cd_search)) }
        }
    }
}

// Arrow glyph rotated per maneuver so the phone banner reads like the watch arrow without sharing wear code.
@Composable
fun ManeuverGlyph(type: ManeuverType, side: ManeuverModifier, color: Color, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val angle = when (type.withSide(side)) {
        ManeuverType.TURN_LEFT -> -90f
        ManeuverType.TURN_RIGHT -> 90f
        ManeuverType.SLIGHT_LEFT -> -45f
        ManeuverType.SLIGHT_RIGHT -> 45f
        ManeuverType.SHARP_LEFT -> -135f
        ManeuverType.SHARP_RIGHT -> 135f
        ManeuverType.UTURN -> 180f
        else -> 0f
    }
    Canvas(modifier = modifier.rotate(angle).semantics { contentDescription = RideHudFormat.maneuver(context, type, side) }) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (type == ManeuverType.ARRIVE) {
            drawCircle(color, radius = w * 0.32f, style = stroke)
            drawCircle(color, radius = w * 0.1f)
            return@Canvas
        }
        drawLine(color, Offset(w / 2, h * 0.88f), Offset(w / 2, h * 0.16f), strokeWidth = w * 0.12f, cap = StrokeCap.Round)
        val head = Path().apply {
            moveTo(w * 0.22f, h * 0.42f)
            lineTo(w / 2, h * 0.14f)
            lineTo(w * 0.78f, h * 0.42f)
        }
        drawPath(head, color, style = stroke)
    }
}

internal fun ViewCoverage?.fullyOfflineRegions(): List<String> =
    if (this?.level == CoverageLevel.FULL && !showsOnlineRoads) regionNames else emptyList()

@Composable
internal fun AttributionPill(label: String) {
    Text(
        text = label,
        color = Color(0xFFE2E8F0),
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 13.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xB80F141C))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
internal fun BottomCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SheetHandle(Modifier.align(Alignment.CenterHorizontally))
            content()
        }
    }
}

@Composable
internal fun ActiveNavSheet(
    tick: NavTickPayload?,
    settings: RideHudSettings,
    status: String,
    onEndRide: () -> Unit,
    nextStop: String? = null,
    onSkipStop: () -> Unit = {},
    leavesGroup: Boolean = false,
) {
    val context = LocalContext.current
    // The screen stays on during a ride, so one stray touch in a pocket must not end it.
    var confirmEnd by remember { mutableStateOf(false) }
    LaunchedEffect(confirmEnd) {
        if (confirmEnd) {
            delay(END_RIDE_CONFIRM_MS)
            confirmEnd = false
        }
    }
    BottomCard {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TeleBox(stringResource(R.string.ride_label_speed), RideHudFormat.speed(context, tick?.speedKmh ?: 0, settings.unitSystem), highlight = true, modifier = Modifier.weight(1f))
            TeleBox(stringResource(R.string.ride_label_remaining), RideHudFormat.distance(context, tick?.remainingDistanceMeters, settings.unitSystem), modifier = Modifier.weight(1f))
            TeleBox(stringResource(R.string.ride_label_eta), tick?.etaEpochSeconds?.let { RideHudFormat.clock(context, it * 1000) } ?: stringResource(R.string.ride_time_placeholder), modifier = Modifier.weight(1f))
        }
        // Once ticks flow the banner carries guidance; the service line only matters for start-up and permission errors.
        if (tick == null && status.isNotBlank()) {
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (nextStop != null) {
            TextWithTrailing(trailing = { TextButton(onClick = onSkipStop) { Text(stringResource(R.string.ride_action_skip_stop)) } }) {
                Text(stringResource(R.string.ride_next_stop, nextStop), style = MaterialTheme.typography.bodySmall)
            }
        }
        EndRideButton(isAsking = confirmEnd, leavesGroup = leavesGroup) { if (confirmEnd) onEndRide() else confirmEnd = true }
    }
}

// The second step says what else the tap does. It is read out, because the button has kept its place.
@Composable
internal fun EndRideButton(isAsking: Boolean, leavesGroup: Boolean, onClick: () -> Unit) {
    if (isAsking && leavesGroup) {
        Text(stringResource(R.string.group_end_ride_leaves), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(if (isAsking) R.string.ride_action_end_confirm else R.string.ride_action_end_ride)) }
}

@Composable
private fun TeleBox(label: String, value: String, modifier: Modifier = Modifier, highlight: Boolean = false) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(vertical = 8.dp, horizontal = 4.dp)
            .semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        GlanceText(value, fontSize = 16.sp, color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}
