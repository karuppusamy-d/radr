package com.radr.app.ui.explore

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedFilterChip
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.ProFeature
import com.radr.app.data.map.CoverageLevel
import com.radr.app.data.map.MapBounds
import com.radr.app.data.map.download.MapDownloadPrompt
import com.radr.app.data.map.online.NetworkState
import com.radr.app.data.navigation.PersistedActiveRoute
import com.radr.app.data.navigation.allowedFor
import com.radr.app.data.navigation.NearbyPlace
import com.radr.app.data.navigation.requiresPro
import com.radr.app.data.pins.PinRole
import com.radr.app.data.pins.SavedPlaceList
import com.radr.app.data.settings.BasemapSourceType
import com.radr.app.data.settings.BatterySaverLayout
import com.radr.app.data.settings.MapLayerPreset
import com.radr.app.data.settings.MapOverlay
import com.radr.app.data.settings.MapRenderSpec
import com.radr.app.data.settings.RadrSettings
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.LocationFix
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.domain.navigation.SearchResult
import com.radr.app.map.MapLibreHudView
import com.radr.app.map.RiderMarker
import com.radr.app.ui.PhonePermissionState
import com.radr.app.ui.RadrFormat
import com.radr.app.ui.RoutePlanState
import com.radr.app.ui.SearchState
import com.radr.app.ui.ViewCoverage
import com.radr.app.ui.components.AvatarBadge
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.SheetHandle
import com.radr.app.ui.components.SyncTone
import com.radr.app.ui.title
import com.radr.app.ui.ride.BatterySaverPolicy
import com.radr.app.ui.ride.BatterySaverRideOverlay
import com.radr.app.ui.ride.BatterySaverTone
import com.radr.app.ui.ride.BrightTurnLatch
import com.radr.app.ui.ride.IdleTouchClock
import com.radr.app.ui.settings.AccountSummary
import com.radr.app.ui.studio.hexColor
import com.radr.app.ui.theme.LocalRadrColors
import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.arrivesAtStop
import com.radr.core.protocol.withSide
import com.radr.offline.valhalla.RideStyle
import java.io.File
import okhttp3.Call
import kotlinx.coroutines.delay

data class ExploreUiState(
    val settings: RadrSettings,
    val spec: MapRenderSpec,
    val activePhoneThemeKey: String,
    val entitlement: EntitlementState,
    val showProBadgeForStudio: Boolean,
    val regionFiles: List<File>?,
    val viewCoverage: ViewCoverage? = null,
    val network: NetworkState = NetworkState(online = true),
    val mapPrompt: MapDownloadPrompt = MapDownloadPrompt.Hidden,
    val mapHttpClient: Call.Factory? = null,
    val plan: RoutePlanState,
    val isNavigating: Boolean,
    val isFreeRoamActive: Boolean = false,
    val rideRoute: NavigationRoute?,
    val nextStop: String? = null,
    val tick: NavTickPayload?,
    val status: String,
    val pins: List<PinUi>,
    val placeLists: List<SavedPlaceList> = emptyList(),
    val homePin: PinUi? = null,
    val workPin: PinUi? = null,
    val account: AccountSummary,
    val recoverable: PersistedActiveRoute?,
    val isMotionLocked: Boolean,
    val search: SearchState,
    val isPlanSaved: Boolean,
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
)

data class ExploreActions(
    val onMapLongPress: (GeoPoint) -> Unit,
    val onOpenAccount: () -> Unit,
    val mapPrompt: MapPromptActions,
    val onMapViewport: (MapBounds, zoom: Double) -> Unit,
    val onOpenBasemaps: () -> Unit,
    val onOpenSavedPlaces: () -> Unit,
    val onOpenPlans: (() -> Unit)?,
    val onRideStyle: (RideStyle) -> Unit,
    val onProfile: (RiderProfile) -> Unit,
    val onSelectPhoneTheme: (String) -> Unit,
    val onToggleOverlay: (MapOverlay) -> Unit,
    val onToggleCamera: () -> Unit,
    val onOpenStudio: () -> Unit,
    val onApplyPreset: (MapLayerPreset) -> Unit,
    val onMirrorHazards: (Boolean) -> Unit,
    val onSearchQuery: (String) -> Unit,
    val onSearchOnline: (String) -> Unit,
    val onSearchNearby: (NearbyPlace) -> Unit,
    val onSearchResult: (SearchResult) -> Unit,
    val onClearSearch: () -> Unit,
    val onPin: (PinUi) -> Unit,
    val onClearPlan: () -> Unit,
    val onSavePlace: (label: String, listId: String, role: PinRole) -> Unit,
    val onPlanFromHere: () -> Unit,
    val onSharedRequestHandled: () -> Unit,
    val onStart: (useLiveGps: Boolean) -> Unit,
    val onEndRide: () -> Unit,
    val onSkipStop: () -> Unit = {},
    val onChooseStop: (Boolean) -> Unit = {},
    val onRemoveStop: (Int) -> Unit = {},
    val onResumeRecovered: () -> Unit,
    val onDiscardRecovered: () -> Unit,
    val onRequestLocationPermission: () -> Unit = {},
    val onRequestNotificationPermission: () -> Unit = {},
    val onSearchOverlayVisibilityChanged: (Boolean) -> Unit = {},
    val onEnterBatterySaver: () -> Unit = {},
    val onExitBatterySaver: () -> Unit = {},
)

private val SyncOkDot = Color(0xFF22C55E)
private val SyncQueuedDot = Color(0xFFF59E0B)
private val SyncGuestDot = Color(0xFF6B7280)

enum class SharedRequest { SEARCH, PLAN }

private const val END_RIDE_CONFIRM_MS = 4_000L

@Composable
fun ExploreScreen(
    state: ExploreUiState,
    actions: ExploreActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    var showMapOptions by rememberSaveable { mutableStateOf(false) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var showSaveDialog by rememberSaveable { mutableStateOf(false) }
    // An open overlay keeps its own text, so a shared name needs a new one.
    var searchSession by rememberSaveable { mutableIntStateOf(0) }
    var followRider by rememberSaveable { mutableStateOf(true) }
    var recenterRequests by remember { mutableIntStateOf(0) }
    var promptHeightPx by remember { mutableIntStateOf(0) }
    var planHeightPx by remember { mutableIntStateOf(0) }
    val touchClock = remember { IdleTouchClock() }

    val navigating = state.isNavigating
    val batterySaver = navigating && state.batterySaverActive
    val planning = !navigating && (state.plan.destination != null || state.plan.isLocating)
    // A moving rider should be watching the road, not choosing a download.
    val showMapPrompt = !navigating && !planning && !showSearch && !state.isMotionLocked && state.mapPrompt != MapDownloadPrompt.Hidden
    val routeGeometry = if (navigating) state.rideRoute?.geometry.orEmpty() else state.plan.route?.geometry.orEmpty()
    val destination = if (navigating) state.rideRoute?.geometry?.lastOrNull() else state.plan.destination
    val stops = if (navigating) state.rideRoute?.stops.orEmpty() else state.plan.stops
    val tick = state.tick
    val idleFix = state.currentFix
    val rider = if (navigating && tick?.latitude != null && tick.longitude != null) {
        RiderMarker(GeoPoint(tick.latitude!!, tick.longitude!!), tick.headingDeg?.toDouble())
    } else if (!navigating && idleFix != null) {
        RiderMarker(idleFix.point, idleFix.bearingDegrees)
    } else {
        null
    }

    val autoDimMs = state.settings.batterySaverDelay.timeoutMs
    LaunchedEffect(
        navigating,
        batterySaver,
        autoDimMs,
        showSearch,
        showMapOptions,
        showSaveDialog,
        state.blockingUiOpen,
        state.onExploreTab,
    ) {
        if (!navigating || batterySaver || autoDimMs == null || showSearch || showMapOptions || showSaveDialog ||
            state.blockingUiOpen || !state.onExploreTab
        ) {
            return@LaunchedEffect
        }
        touchClock.markTouched()
        while (true) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - touchClock.lastTouchElapsedMs
            val remaining = autoDimMs - elapsed
            if (remaining <= 0L) {
                actions.onEnterBatterySaver()
                return@LaunchedEffect
            }
            delay(remaining)
        }
    }

    // Re-engage auto-follow whenever a new turn-by-turn ride begins.
    LaunchedEffect(navigating) {
        if (navigating) followRider = true
    }

    LaunchedEffect(state.sharedRequest) {
        val request = state.sharedRequest ?: return@LaunchedEffect
        showMapOptions = false
        showSaveDialog = false
        showSearch = request == SharedRequest.SEARCH
        if (!showSearch) actions.onClearSearch()
        searchSession += 1
        actions.onSharedRequestHandled()
    }

    LaunchedEffect(showSearch) {
        actions.onSearchOverlayVisibilityChanged(showSearch)
    }

    // Exit Battery Saver whenever search, map options, save dialog, or a shared-place/app dialog opens over the ride.
    LaunchedEffect(batterySaver, showSearch, showMapOptions, showSaveDialog, state.blockingUiOpen) {
        if (batterySaver && (showSearch || showMapOptions || showSaveDialog || state.blockingUiOpen)) {
            actions.onExitBatterySaver()
        }
    }

    BackHandler(enabled = showSearch) {
        showSearch = false
        actions.onClearSearch()
    }

    val usesMapInSaver = state.settings.batterySaverLayout != BatterySaverLayout.TURN_ONLY
    val useRouteOnlyCanvas = state.spec.basemap.isRasterTileServer || state.spec.basemap.isExternalStyleJson
    val mapOccludedBySaver = batterySaver && (!usesMapInSaver || useRouteOnlyCanvas)
    val activeSpec = if (batterySaver && !mapOccludedBySaver) {
        BatterySaverPolicy.wireframeMapSpec(state.spec, state.batterySaverTone, state.batterySaverHudAccentHex)
    } else {
        state.spec
    }
    val attributionLabel = state.settings.basemap.attributionLabel(state.viewCoverage.fullyOfflineRegions())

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
        MapLibreHudView(
            regionFiles = state.regionFiles,
            spec = activeSpec,
            routeGeometry = routeGeometry,
            destinationPin = destination,
            savedPins = if (batterySaver) emptyList() else state.pins.map { it.point },
            stopPins = stops.map { it.point },
            rider = rider,
            followRider = if (batterySaver) true else (navigating && followRider),
            cameraPadding = PaddingValues(
                // The search bar, quick chips and nearby buttons are taller than the ride banner.
                top = when {
                    batterySaver -> 140.dp
                    navigating -> 150.dp
                    else -> 200.dp
                },
                bottom = when {
                    batterySaver -> 120.dp
                    navigating -> 230.dp
                    // Capped so a strip of map is left to fit the route into on a short screen.
                    planning -> (with(LocalDensity.current) { planHeightPx.toDp() } + contentPadding.calculateBottomPadding() + 8.dp)
                        .coerceIn(230.dp, (maxHeight - 340.dp).coerceAtLeast(230.dp))
                    // The card's height depends on how many regions it lists, so clear its measured size plus the credit row.
                    showMapPrompt && promptHeightPx > 0 ->
                        with(LocalDensity.current) { promptHeightPx.toDp() } + contentPadding.calculateBottomPadding() + 82.dp
                    else -> 110.dp
                },
            ),
            onMapLongClick = { point -> if (!batterySaver) actions.onMapLongPress(point) },
            onUserPannedMap = {
                if (navigating && !batterySaver) followRider = false
            },
            navigating = navigating,
            showCompass = !batterySaver,
            paused = mapOccludedBySaver,
            followMotion = BatterySaverPolicy.mapMotion(batterySaver, state.batterySaverTone, state.settings.dimMapMotion),
            modifier = Modifier.fillMaxSize(),
            recenterRequests = recenterRequests,
            httpClient = state.mapHttpClient,
            onViewport = actions.onMapViewport,
        )

        if (!batterySaver && state.settings.camera3d && !state.spec.basemap.isExternalStyleJson && !state.spec.basemap.isRasterTileServer) {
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
                locked = false,
                hiddenDestination = null,
                onWake = actions.onExitBatterySaver,
            )
        } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (navigating) {
                NavBanner(tick = tick, settings = state.settings, onSearch = { showSearch = true })
            } else {
                SearchPill(account = state.account, onSearch = { showSearch = true }, onAvatar = actions.onOpenAccount)
                QuickChips(
                    settings = state.settings,
                    homePin = state.homePin,
                    workPin = state.workPin,
                    isFreeRoamActive = state.isFreeRoamActive,
                    actions = actions,
                )
                NearbyChips(
                    selected = null,
                    onSelect = { place ->
                        actions.onSearchNearby(place)
                        showSearch = true
                    },
                )
                PermissionBanner(
                    permissionState = state.permissionState,
                    onAllowLocation = actions.onRequestLocationPermission,
                    onAllowNotifications = actions.onRequestNotificationPermission,
                )
            }
            val recoverable = state.recoverable
            if (recoverable != null && !navigating) {
                RecoverySnackbar(recoverable, state.entitlement, actions)
            }
            // Single top-right circular Map Options & Layers trigger replaces the cluttered 4-FAB stack.
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                SmallFloatingActionButton(
                    onClick = { showMapOptions = true },
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(46.dp),
                ) {
                    BadgedBox(badge = { Badge { Text("${state.settings.mapOverlays.size}") } }) {
                        Icon(RadrIcons.Layers, contentDescription = "Map options and layers")
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = contentPadding.calculateBottomPadding())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            offlineGapNote(state.settings, state.network.online, state.viewCoverage)?.let { OfflineGapNote(it) }
            if (navigating && !followRider) {
                // Keep the map credit on its own line when both Recenter and Dim view are shown.
                AttributionPill(attributionLabel)
            }
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                if (navigating && !followRider) {
                    ExtendedFloatingActionButton(
                        onClick = {
                            followRider = true
                            recenterRequests += 1
                        },
                        shape = CircleShape,
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        icon = { Icon(RadrIcons.Crosshair, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        text = { Text("Recenter", fontWeight = FontWeight.Bold) },
                    )
                    Spacer(Modifier.weight(1f))
                } else {
                    // Map credit is a licence term, so it stays on screen in every state.
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.BottomStart) {
                        AttributionPill(attributionLabel)
                    }
                }
                if (navigating) {
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = actions.onEnterBatterySaver,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Icon(RadrIcons.Moon, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Dim view", fontWeight = FontWeight.Bold)
                    }
                } else {
                    Spacer(Modifier.width(8.dp))
                    SmallFloatingActionButton(
                        onClick = {
                            if (!state.permissionState.fineLocationGranted) {
                                actions.onRequestLocationPermission()
                            } else {
                                recenterRequests += 1
                            }
                        },
                        shape = CircleShape,
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(RadrIcons.Crosshair, contentDescription = "Center on my location")
                    }
                }
            }
            when {
                navigating -> ActiveNavSheet(
                    tick = tick,
                    settings = state.settings,
                    status = state.status,
                    onEndRide = actions.onEndRide,
                    nextStop = state.nextStop,
                    onSkipStop = actions.onSkipStop,
                )
                planning -> RoutePreviewSheet(
                    modifier = Modifier.onSizeChanged { planHeightPx = it.height },
                    plan = state.plan,
                    entitlement = state.entitlement,
                    motionLocked = state.isMotionLocked,
                    settings = state.settings,
                    isSaved = state.isPlanSaved,
                    onSaveClick = { showSaveDialog = true },
                    onClearPlan = actions.onClearPlan,
                    onRideStyle = actions.onRideStyle,
                    onOpenPlans = actions.onOpenPlans,
                    onPlanFromHere = actions.onPlanFromHere,
                    onAddStop = {
                        actions.onChooseStop(true)
                        searchSession += 1
                        showSearch = true
                    },
                    onCancelStop = { actions.onChooseStop(false) },
                    onRemoveStop = actions.onRemoveStop,
                    onStart = actions.onStart,
                )
                showMapPrompt -> MapDownloadPromptCard(
                    prompt = state.mapPrompt,
                    waitsForWifi = state.settings.wifiOnlyDownloads && !state.network.unmetered,
                    actions = actions.mapPrompt,
                    modifier = Modifier.onSizeChanged { promptHeightPx = it.height },
                )
            }
        }
        }

        if (showSearch) {
            key(searchSession) {
                InlineSearchOverlay(
                    search = state.search,
                    isMotionLocked = state.isMotionLocked,
                    choosingStop = state.plan.choosingStop,
                    pins = state.pins,
                    homePin = state.homePin,
                    workPin = state.workPin,
                    onDismiss = {
                        showSearch = false
                        actions.onClearSearch()
                    },
                    onQuery = actions.onSearchQuery,
                    onSearchOnline = actions.onSearchOnline,
                    onNearby = actions.onSearchNearby,
                    onResult = { result ->
                        showSearch = false
                        actions.onSearchResult(result)
                    },
                    onPin = { pin ->
                        showSearch = false
                        actions.onClearSearch()
                        actions.onPin(pin)
                    },
                    onSetHomeOrWorkHint = {
                        showSearch = false
                        actions.onClearSearch()
                        actions.onOpenSavedPlaces()
                    },
                )
            }
        }
    }

    if (showMapOptions) {
        MapOptionsSheet(
            settings = state.settings,
            activePhoneThemeKey = state.activePhoneThemeKey,
            showProBadgeForStudio = state.showProBadgeForStudio,
            onDismiss = { showMapOptions = false },
            onSelectPhoneTheme = actions.onSelectPhoneTheme,
            onToggleCamera = actions.onToggleCamera,
            onOpenBasemaps = {
                showMapOptions = false
                actions.onOpenBasemaps()
            },
            onToggleOverlay = actions.onToggleOverlay,
            onApplyPreset = actions.onApplyPreset,
            onMirrorHazards = actions.onMirrorHazards,
            onOpenStudio = {
                showMapOptions = false
                actions.onOpenStudio()
            },
        )
    }

    if (showSaveDialog && state.plan.destination != null) {
        SavePlaceDialog(
            initialLabel = state.plan.label ?: "Dropped pin",
            lists = state.placeLists,
            onDismiss = { showSaveDialog = false },
            onSave = { label, listId, role ->
                showSaveDialog = false
                actions.onSavePlace(label, listId, role)
            },
        )
    }
}

// Says why part of the map is blank, so a rider without signal does not take it for a fault.
internal fun offlineGapNote(settings: RadrSettings, online: Boolean, coverage: ViewCoverage?): String? = when {
    online || coverage == null || settings.basemap.sourceType != BasemapSourceType.AUTOMATIC -> null
    coverage.level == CoverageLevel.NONE -> "No map here offline. GPS still works, and the map returns with signal."
    coverage.level == CoverageLevel.PARTIAL -> "No map past ${coverage.regionNames.joinToString(" and ")} until you have signal."
    else -> null
}

@Composable
private fun OfflineGapNote(text: String) {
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
private fun SearchPill(account: AccountSummary, onSearch: () -> Unit, onAvatar: () -> Unit) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth().height(52.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(RadrIcons.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Text(
                text = "Search places or long-press map",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clickable(role = Role.Button, onClickLabel = "Open search", onClick = onSearch)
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
                    .clickable(role = Role.Button, onClickLabel = "Account and cloud sync", onClick = onAvatar),
                contentAlignment = Alignment.Center,
            ) {
                AvatarBadge(account.initials, size = 34, dotColor = dot)
            }
        }
    }
}

@Composable
private fun QuickChips(
    settings: RadrSettings,
    homePin: PinUi?,
    workPin: PinUi?,
    isFreeRoamActive: Boolean,
    actions: ExploreActions,
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (homePin != null) {
            ElevatedFilterChip(
                selected = false,
                onClick = { actions.onPin(homePin) },
                leadingIcon = { Icon(RadrIcons.Home, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text("Home") },
            )
        }
        if (workPin != null) {
            ElevatedFilterChip(
                selected = false,
                onClick = { actions.onPin(workPin) },
                leadingIcon = { Icon(RadrIcons.Briefcase, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text("Work") },
            )
        }
        ElevatedFilterChip(
            selected = settings.riderProfile == RiderProfile.MOTORCYCLE,
            onClick = { actions.onProfile(RiderProfile.MOTORCYCLE) },
            label = { Text("Motorcycle") },
        )
        ElevatedFilterChip(
            selected = settings.riderProfile == RiderProfile.BICYCLE,
            onClick = { actions.onProfile(RiderProfile.BICYCLE) },
            label = { Text("Bicycle") },
        )
        ElevatedFilterChip(
            selected = MapOverlay.HAZARDS in settings.mapOverlays,
            onClick = { actions.onToggleOverlay(MapOverlay.HAZARDS) },
            label = { Text("Hazards") },
        )
        if (isFreeRoamActive) {
            ElevatedFilterChip(
                selected = true,
                onClick = {},
                leadingIcon = { Icon(RadrIcons.Watch, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text("Watch Free-Roam") },
            )
        }
    }
}

@Composable
private fun PermissionBanner(
    permissionState: PhonePermissionState,
    onAllowLocation: () -> Unit,
    onAllowNotifications: () -> Unit,
) {
    val (message, action) = when {
        !permissionState.fineLocationGranted && permissionState.coarseLocationGranted ->
            "Approximate location only - enable Precise location" to onAllowLocation
        !permissionState.fineLocationGranted ->
            "Location permission needed for GPS & rides" to onAllowLocation
        !permissionState.notificationsGranted ->
            "Notifications off - allow for active ride status" to onAllowNotifications
        else -> return
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = action) { Text("Allow") }
        }
    }
}

@Composable
private fun RecoverySnackbar(route: PersistedActiveRoute, entitlement: EntitlementState, actions: ExploreActions) {
    val replan = route.appliedStyle.allowedFor(route.riderProfile, entitlement) != route.appliedStyle
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (replan) "Plan a Balanced route to ${route.destinationLabel}?" else "Resume ride to ${route.destinationLabel}?",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = actions.onDiscardRecovered) { Text("Discard") }
            TextButton(onClick = actions.onResumeRecovered) { Text(if (replan) "Replan" else "Resume") }
        }
    }
}

// The lock screen passes no onSearch, and names the destination here so that it is never shown.
@Composable
internal fun NavBanner(tick: NavTickPayload?, settings: RadrSettings, onSearch: (() -> Unit)?, hiddenDestination: String? = null) {
    val radr = LocalRadrColors.current
    val (bg, fg) = when (tick?.state) {
        SessionState.GPS_UNAVAILABLE -> radr.warnContainer to radr.warn
        SessionState.OFF_ROUTE, SessionState.REROUTING -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        else -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
    }
    val headline = when (tick?.state) {
        null -> "Starting..."
        SessionState.GPS_UNAVAILABLE -> "GPS signal lost"
        SessionState.OFF_ROUTE -> "Off route"
        SessionState.REROUTING -> "Rerouting..."
        SessionState.ARRIVED -> "Arrived"
        else -> RadrFormat.distance(tick.distanceToManeuverMeters, settings.unitSystem)
    }
    val road = tick?.let {
        val name = if (hiddenDestination != null) RadrFormat.publicRoadName(it.maneuverType, it.roadName, hiddenDestination) else it.roadName
        if (name == null && it.arrivesAtStop) "Arrive at stop" else RadrFormat.instruction(it.maneuverType, it.maneuverModifier, name)
    } ?: "Waiting for first fix"
    Surface(shape = RoundedCornerShape(22.dp), color = bg, contentColor = fg, shadowElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                ManeuverGlyph(tick?.maneuverType ?: ManeuverType.STRAIGHT, tick?.maneuverModifier ?: ManeuverModifier.NONE, fg, Modifier.size(28.dp))
            }
            Column(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                Text(headline, fontSize = 24.sp, fontWeight = FontWeight.Bold, lineHeight = 26.sp)
                Text(road, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (onSearch != null) IconButton(onClick = onSearch) { Icon(RadrIcons.Search, contentDescription = "Search") }
        }
    }
}

// Arrow glyph rotated per maneuver so the phone banner reads like the watch arrow without sharing wear code.
@Composable
fun ManeuverGlyph(type: ManeuverType, side: ManeuverModifier, color: Color, modifier: Modifier = Modifier) {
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
    Canvas(modifier = modifier.rotate(angle).semantics { contentDescription = RadrFormat.maneuver(type, side) }) {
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
internal fun BottomCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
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
internal fun RoutePreviewSheet(
    plan: RoutePlanState,
    entitlement: EntitlementState,
    motionLocked: Boolean,
    settings: RadrSettings,
    isSaved: Boolean,
    onSaveClick: () -> Unit,
    onClearPlan: () -> Unit,
    onRideStyle: (RideStyle) -> Unit,
    onOpenPlans: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onPlanFromHere: () -> Unit = {},
    onAddStop: () -> Unit = {},
    onCancelStop: () -> Unit = {},
    onRemoveStop: (Int) -> Unit = {},
    onStart: (Boolean) -> Unit,
) {
    val profile = plan.profile
    BottomCard(modifier = modifier.verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = plan.label ?: "Dropped pin",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = when {
                    plan.isLocating -> "Finding this place..."
                    plan.isRouting -> "Routing (${RadrFormat.profile(profile).lowercase()})..."
                    plan.error != null -> plan.error
                    plan.route != null -> {
                        val meters = plan.route.totalDistanceMeters
                        "${RadrFormat.distance(meters, settings.unitSystem)} | ${RadrFormat.previewMinutes(meters, profile)} min | ${RadrFormat.profile(profile)}"
                    }
                    else -> ""
                }
                Text(
                    text = meta,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (plan.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                )
            }
            IconButton(onClick = onSaveClick, enabled = plan.destination != null) {
                Icon(if (isSaved) RadrIcons.Check else RadrIcons.Bookmark, contentDescription = if (isSaved) "Edit saved place" else "Save place")
            }
            IconButton(onClick = onClearPlan) { Icon(RadrIcons.Close, contentDescription = "Close route preview") }
        }
        plan.start?.let { start ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "From ${start.title()}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onPlanFromHere) { Text("Start from here") }
            }
        }
        if (plan.destination != null) StopList(plan, motionLocked, onAddStop, onCancelStop, onRemoveStop)
        if (profile == RiderProfile.MOTORCYCLE) {
            RideStylePicker(plan, entitlement, motionLocked, onRideStyle, onOpenPlans)
        }
        if (plan.isRouting) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onStart(true) },
                enabled = plan.canStart(entitlement),
                modifier = Modifier.weight(1f),
            ) {
                Text("Start Navigation")
            }
            if (settings.developerReplayEnabled) {
                FilledTonalButton(
                    onClick = { onStart(false) },
                    enabled = plan.canStart(entitlement),
                    modifier = Modifier.weight(0.7f),
                ) {
                    Text("Replay")
                }
            }
        }
    }
}

@Composable
private fun StopList(plan: RoutePlanState, motionLocked: Boolean, onAdd: () -> Unit, onCancel: () -> Unit, onRemove: (Int) -> Unit) {
    Column {
        // Three and a half rows, so a longer list shows it scrolls and still leaves room for the map.
        Column(modifier = Modifier.heightIn(max = 168.dp).verticalScroll(rememberScrollState())) {
            plan.stops.forEachIndexed { i, stop ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Stop ${i + 1}: ${stop.label}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { onRemove(i) }, enabled = !motionLocked) {
                        Icon(RadrIcons.Close, contentDescription = "Remove stop ${stop.label}", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        if (plan.choosingStop) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Search, or press and hold the map, to add a stop.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        } else if (plan.canAddStop) {
            TextButton(onClick = onAdd, enabled = !motionLocked) { Text("Add stop") }
        }
    }
}

private val RideStyle.label: String
    get() = when (this) {
        RideStyle.BALANCED -> "Balanced"
        RideStyle.FASTEST -> "Fastest"
        RideStyle.CURVY -> "Curvy"
        RideStyle.SCENIC -> "Scenic"
    }

@Composable
private fun RideStylePicker(
    plan: RoutePlanState,
    entitlement: EntitlementState,
    motionLocked: Boolean,
    onRideStyle: (RideStyle) -> Unit,
    onOpenPlans: (() -> Unit)?,
) {
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (style in listOf(RideStyle.BALANCED, RideStyle.FASTEST, RideStyle.CURVY, RideStyle.SCENIC)) {
            val locked = style.allowedFor(plan.profile, entitlement) != style
            if (locked && onOpenPlans == null) continue
            ElevatedFilterChip(
                selected = !locked && style == (plan.route?.rideStyle ?: plan.requestedStyle),
                enabled = !motionLocked,
                onClick = { if (locked) onOpenPlans?.invoke() else onRideStyle(style) },
                label = { Text(if (locked) "${style.label} (Pro)" else style.label) },
            )
        }
    }
    val hint = when {
        plan.usedFallback -> "${plan.requestedStyle.label} unavailable. Showing a standard offline route."
        plan.error != null -> null
        plan.isRouting && plan.requestedStyle.requiresPro && !entitlement.hasAccess(ProFeature.ONLINE_STADIA_ROUTING) ->
            "Checking your downloaded regional pack..."
        plan.requestedStyle == RideStyle.CURVY -> "Favors paved back roads over highways. Bends vary by area."
        plan.requestedStyle == RideStyle.SCENIC -> "Prefers paved roads with fewer highways and tolls."
        plan.requestedStyle == RideStyle.FASTEST -> "Favors highways and allows tolls."
        else -> null
    }
    if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun ActiveNavSheet(
    tick: NavTickPayload?,
    settings: RadrSettings,
    status: String,
    onEndRide: () -> Unit,
    nextStop: String? = null,
    onSkipStop: () -> Unit = {},
) {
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
            TeleBox("Speed", RadrFormat.speed(tick?.speedKmh ?: 0, settings.unitSystem), highlight = true, modifier = Modifier.weight(1f))
            TeleBox("Remaining", RadrFormat.distance(tick?.remainingDistanceMeters, settings.unitSystem), modifier = Modifier.weight(1f))
            TeleBox("ETA", tick?.etaEpochSeconds?.let { RadrFormat.clock(it * 1000) } ?: "--:--", modifier = Modifier.weight(1f))
        }
        // Once ticks flow the banner carries guidance; the service line only matters for start-up and permission errors.
        if (tick == null && status.isNotBlank()) {
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (nextStop != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Next stop: $nextStop", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                TextButton(onClick = onSkipStop) { Text("Skip stop") }
            }
        }
        Button(
            onClick = { if (confirmEnd) onEndRide() else confirmEnd = true },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (confirmEnd) "Tap again to end ride" else "End Ride") }
    }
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
        Text(value, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, maxLines = 1)
        Text(label, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
