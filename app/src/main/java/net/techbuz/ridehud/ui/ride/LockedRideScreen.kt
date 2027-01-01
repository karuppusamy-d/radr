package net.techbuz.ridehud.ui.ride

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.techbuz.ridehud.R
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.data.group.RideSharing
import net.techbuz.ridehud.data.settings.BatterySaverLayout
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.map.MapLibreHudView
import net.techbuz.ridehud.map.RiderMarker
import net.techbuz.ridehud.map.RiderPin
import net.techbuz.ridehud.ui.RideHudAppViewModel
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.explore.ActiveNavSheet
import net.techbuz.ridehud.ui.explore.AttributionPill
import net.techbuz.ridehud.ui.explore.NavBanner
import net.techbuz.ridehud.ui.explore.fullyOfflineRegions
import net.techbuz.ridehud.ui.group.SharingSign
import kotlinx.coroutines.delay

// Directions to another place, such as the meeting point, show nobody, as in the unlocked app.
internal fun isGroupRoute(groupRouteId: String?, route: NavigationRoute?): Boolean = groupRouteId != null && route?.groupRouteId == groupRouteId

// All a locked phone may show: this ride, without search, saved places, account or the destination's name.
@Composable
fun LockedRideScreen(
    app: RideHudAppViewModel,
    batterySaverActive: Boolean = false,
    batterySaverTone: BatterySaverTone = BatterySaverTone.DIMMED,
    brightLatch: BrightTurnLatch = BrightTurnLatch(),
    onEnterBatterySaver: () -> Unit = {},
    onExitBatterySaver: () -> Unit = {},
    // The shared route of the group ride, if there is one.
    groupRouteId: String? = null,
    // Only a sign and never who with or where, as in the notification.
    sharing: RideSharing? = null,
    // The others of the group by their initials, which say little to somebody who finds the phone.
    riderPins: () -> List<RiderPin> = { emptyList() },
    onUnlock: () -> Unit,
) {
    val settings by app.settings.collectAsStateWithLifecycle()
    val spec by app.mapSpec.collectAsStateWithLifecycle()
    val studio by app.studio.collectAsStateWithLifecycle()
    val regionFiles by app.regionFiles.collectAsStateWithLifecycle()
    val coverage by app.viewCoverage.collectAsStateWithLifecycle()
    val route by app.rideRoute.collectAsStateWithLifecycle()
    val tick by app.liveTick.collectAsStateWithLifecycle()
    var follow by remember { mutableStateOf(true) }
    var recenterRequests by remember { mutableIntStateOf(0) }
    val touchClock = remember { IdleTouchClock() }

    val delayMs = settings.batterySaverDelay.timeoutMs
    LaunchedEffect(batterySaverActive, delayMs) {
        if (batterySaverActive || delayMs == null) return@LaunchedEffect
        touchClock.markTouched()
        while (true) {
            val elapsed = android.os.SystemClock.elapsedRealtime() - touchClock.lastTouchElapsedMs
            val remaining = delayMs - elapsed
            if (remaining <= 0L) {
                onEnterBatterySaver()
                return@LaunchedEffect
            }
            delay(remaining)
        }
    }

    val latitude = tick?.latitude
    val longitude = tick?.longitude
    val rider = if (latitude != null && longitude != null) RiderMarker(GeoPoint(latitude, longitude), tick?.headingDeg?.toDouble()) else null
    val routeGeometry = route?.geometry.orEmpty()
    val usesMapInSaver = settings.batterySaverLayout != BatterySaverLayout.TURN_ONLY
    val useRouteOnlyCanvas = spec.basemap.isRasterTileServer || spec.basemap.isExternalStyleJson
    val mapOccludedBySaver = batterySaverActive && (!usesMapInSaver || useRouteOnlyCanvas)
    val activeSpec = if (batterySaverActive && !mapOccludedBySaver) {
        BatterySaverPolicy.wireframeMapSpec(spec, batterySaverTone, studio.activeTokens.hudAccent)
    } else {
        spec
    }
    val isGroupRoute = isGroupRoute(groupRouteId, route)
    val shownPins = if (isGroupRoute) riderPins else ({ emptyList() })
    val riderPinStyle = BatterySaverPolicy.riderPinStyle(batterySaverActive, batterySaverTone, settings.riderLook)
    val attribution = settings.basemap.attributionLabel(coverage.fullyOfflineRegions())
    val safeTick = tick.takeIf { route != null }
    val hiddenDestination = route?.destinationLabel.orEmpty()

    Box(
        modifier = Modifier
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
            regionFiles = regionFiles,
            spec = activeSpec,
            routeGeometry = routeGeometry,
            destinationPin = routeGeometry.lastOrNull(),
            savedPins = emptyList(),
            stopPins = route?.stops.orEmpty().map { it.point },
            rider = rider,
            riderPins = shownPins,
            riderPinStyle = riderPinStyle,
            followRider = if (batterySaverActive) true else follow,
            cameraPadding = if (batterySaverActive) PaddingValues(top = 140.dp, bottom = 120.dp) else PaddingValues(top = 150.dp, bottom = 230.dp),
            onMapLongClick = {},
            onUserPannedMap = { if (!batterySaverActive) follow = false },
            navigating = true,
            paused = mapOccludedBySaver,
            followMotion = BatterySaverPolicy.mapMotion(batterySaverActive, batterySaverTone, settings.dimMapMotion),
            modifier = Modifier.fillMaxSize(),
            recenterRequests = recenterRequests,
            httpClient = app.mapHttpClient,
            onViewport = app::onMapViewport,
        )
        if (batterySaverActive) {
            BatterySaverRideOverlay(
                tick = safeTick,
                settings = settings,
                tone = batterySaverTone,
                brightLatch = brightLatch,
                accentHex = studio.activeTokens.hudAccent,
                attributionLabel = attribution,
                useRouteOnlyCanvas = useRouteOnlyCanvas,
                routeGeometry = routeGeometry,
                rider = rider,
                riderPins = shownPins,
                riderPinStyle = riderPinStyle,
                locked = true,
                hiddenDestination = hiddenDestination,
                onWake = onExitBatterySaver,
                onUnlock = onUnlock,
                sharing = sharing,
            )
        } else {
            Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Until the route is known, there is no telling which road name is really the destination.
                NavBanner(tick = safeTick, settings = settings, onSearch = null, hiddenDestination = hiddenDestination)
                if (sharing != null) SharingSign(sharing, Modifier.align(Alignment.End))
            }
            Column(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!follow) {
                    AttributionPill(attribution)
                }
                LockedRideActions(
                    follow = follow,
                    attribution = attribution,
                    onRecenter = {
                        follow = true
                        recenterRequests += 1
                    },
                    onDim = onEnterBatterySaver,
                    onUnlock = onUnlock,
                )
                ActiveNavSheet(
                    tick = tick,
                    settings = settings,
                    status = "",
                    onEndRide = app::endRide,
                    // At the destination it counts as arrived.
                    leavesGroup = isGroupRoute && tick?.state != SessionState.ARRIVED,
                )
            }
        }
    }
}

@Composable
internal fun LockedRideActions(follow: Boolean, attribution: String, onRecenter: () -> Unit, onDim: () -> Unit, onUnlock: () -> Unit) {
    Layout(
        modifier = Modifier.fillMaxWidth(),
        content = {
            Box {
                if (follow) {
                    AttributionPill(attribution)
                } else {
                    FilledTonalButton(onClick = onRecenter) { Text(stringResource(R.string.explore_recenter)) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                FilledTonalButton(onClick = onDim, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                    Icon(RideHudIcons.Moon, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(stringResource(R.string.ride_action_dim))
                }
                FilledTonalButton(onClick = onUnlock) { Text(stringResource(R.string.ride_action_unlock)) }
            }
        },
    ) { (left, right), constraints ->
        val gap = 8.dp.roundToPx()
        val loose = Constraints(maxWidth = constraints.maxWidth)
        val beside = left.maxIntrinsicWidth(Constraints.Infinity) + gap + right.maxIntrinsicWidth(Constraints.Infinity) <= constraints.maxWidth
        val start = left.measure(loose)
        val end = right.measure(loose)
        val height = if (beside) maxOf(start.height, end.height) else start.height + gap + end.height
        // Always at the right and at the bottom, so that Unlock stays in one place during a ride.
        layout(constraints.maxWidth, height) {
            start.placeRelative(0, if (beside) height - start.height else 0)
            end.placeRelative(constraints.maxWidth - end.width, height - end.height)
        }
    }
}
