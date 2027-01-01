package net.techbuz.ridehud.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import net.techbuz.ridehud.data.map.MapBounds
import net.techbuz.ridehud.data.settings.BasemapSourceType
import net.techbuz.ridehud.data.settings.CustomBasemapConfig
import net.techbuz.ridehud.data.settings.DimMapMotion
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.core.protocol.SidecarColors
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Call
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.style.layers.TransitionOptions
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

data class RiderMarker(val point: GeoPoint, val headingDegrees: Double?)

private const val FOLLOW_ZOOM = 16.5
private const val PLACE_ZOOM = 15.5
private const val TILT_3D_DEGREES = 58.0
private const val TILT_FIT_ZOOM_OUT = 0.5
private const val CAMERA_EASE_MS = 650
private const val TILT_SETTLE_MS = 240
private const val FOLLOW_EASE_MS = 900
private const val FOLLOW_STEPS = 10
private const val FOLLOW_STEP_MS = 100L
private const val FIT_MARGIN_DP = 48f
private const val DEFAULT_ZOOM = 13.0
private val DEFAULT_TARGET = LatLng(13.0604, 80.2580)

// Locking and unlocking replace the map view, so the next one opens where the last one was. Main thread only.
private var lastCamera: CameraPosition? = null

private data class CameraInsets(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    fun toArray(): DoubleArray = doubleArrayOf(left, top, right, bottom)
}

// Which way the map is turned. Only the compass reads it, so turning the map does not redraw the whole screen.
@Stable
class MapBearing {
    var degrees by mutableFloatStateOf(0f)
}

internal fun isTurned(degrees: Float): Boolean = (((degrees % 360f) + 360f) % 360f).let { it > TURNED_DEGREES && it < 360f - TURNED_DEGREES }

private const val TURNED_DEGREES = 1f

private enum class Resting { RIDER, ROUTE, FOCUS }

// Camera bookkeeping that must survive recomposition without causing one.
private class CameraMemory(var handledRecenter: Int, var handledNorth: Int, var handledOverview: Int) {
    var styleGeneration = 0
    var lastFittedRoute: List<GeoPoint>? = null
    var cameraPlaced = false
    // A region-wide fit is only a placeholder until the first GPS fix arrives.
    var placedOnRegionOnly = false
    // What the camera was last put on, until the rider moves the map. A sheet that changes height moves that back into view.
    var restingOn: Resting? = null
    var focused = false
    var focusedOn: List<GeoPoint>? = null
    var handledFocus = 0
    // The padding and tilt of the last follow move, which steps need to already be in place.
    var followFraming: Pair<CameraInsets, Double>? = null
    var midStep = false
    // While two fingers tilt the map, following the rider must keep their tilt instead of the setting's.
    var heldTilt: Double? = null
}

internal fun shouldAutoFitRoute(
    routePointCount: Int,
    following: Boolean,
    navigating: Boolean,
    alreadyFitted: Boolean,
): Boolean = routePointCount >= 2 && !navigating && !following && !alreadyFitted

// A new map has no view worth gliding from, so it opens on the rider straight away.
internal fun shouldGlideToRider(cameraPlaced: Boolean, placedOnRegionOnly: Boolean): Boolean = cameraPlaced && !placedOnRegionOnly

// A changed view, such as entering the dim view, still glides into place before the map starts to step.
internal fun followMotion(chosen: DimMapMotion, glide: Boolean, framingInPlace: Boolean): DimMapMotion? = when {
    !glide -> null
    framingInPlace -> chosen
    else -> DimMapMotion.SMOOTH
}

internal fun turnToward(from: Double, to: Double, fraction: Double): Double =
    from + (((to - from) % 360.0 + 540.0) % 360.0 - 180.0) * fraction

// The map is restyled when this changes. Null means it is too early to draw, so the first real key always starts a style.
internal fun mapStyleKey(
    regionFiles: List<File>?,
    basemap: CustomBasemapConfig,
    extrudeBuildings: Boolean,
    languageCode: String = "en",
): List<Any>? = regionFiles?.let { files ->
    listOf(
        // Other sources draw nothing from the regions, so a finished download must not restyle them.
        if (basemap.sourceType == BasemapSourceType.AUTOMATIC) files.map { it.absolutePath } else emptyList(),
        basemap.sourceType.name,
        basemap.customPmtilesPath,
        basemap.tileServerKind.name,
        basemap.tileServerUrl,
        extrudeBuildings,
        languageCode,
    )
}

@Composable
fun MapLibreHudView(
    // Null until the saved settings and the region list are read, so the map is not styled twice at start-up.
    regionFiles: List<File>?,
    spec: MapRenderSpec,
    routeGeometry: List<GeoPoint>,
    destinationPin: GeoPoint?,
    savedPins: List<GeoPoint>,
    rider: RiderMarker?,
    followRider: Boolean,
    cameraPadding: PaddingValues,
    onMapLongClick: (MapTap) -> Unit,
    modifier: Modifier = Modifier,
    stopPins: List<GeoPoint> = emptyList(),
    recenterRequests: Int = 0,
    onUserPannedMap: () -> Unit = {},
    navigating: Boolean = false,
    // Null where the map cannot be tapped, such as above the lock screen.
    onMapClick: ((MapTap) -> Unit)? = null,
    resultPins: List<GeoPoint> = emptyList(),
    selectedPin: GeoPoint? = null,
    // The other riders of a group ride. Not a list, because reading it here would compose the whole view with every position.
    riderPins: () -> List<RiderPin> = { emptyList() },
    riderPinStyle: RiderPinStyle = RiderPinStyle(),
    // Moves the map to these places when they change: one is centred, several are fitted.
    focus: List<GeoPoint> = emptyList(),
    // Raised to look at the same places again.
    focusRequests: Int = 0,
    // For a map to choose on: a single place in [focus] keeps the zoom, and moves nothing while it can be seen.
    keepsView: Boolean = false,
    northUp: Boolean = false,
    northRequests: Int = 0,
    overviewRequests: Int = 0,
    bearing: MapBearing? = null,
    // Pauses MapLibre GL rendering when fully occluded by Turn-Only or the route-only fallback.
    paused: Boolean = false,
    followMotion: DimMapMotion = DimMapMotion.SMOOTH,
    // Called when two fingers leave the map in the 3D or the flat view. Null where the view cannot be changed by hand.
    onTilted: ((is3d: Boolean) -> Unit)? = null,
    httpClient: Call.Factory? = null,
    onViewport: (MapBounds, zoom: Double) -> Unit = { _, _ -> },
    // Drawn into the window itself, for a map above another one. Slower, so not for riding.
    overOtherMap: Boolean = false,
) {
    val context = LocalContext.current
    val languageCode = AppLocales.preferredLanguageCode(context)
    val latestLanguage by rememberUpdatedState(languageCode)
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val latestClick by rememberUpdatedState(onMapClick)
    val latestLongClick by rememberUpdatedState(onMapLongClick)
    val latestUserPanned by rememberUpdatedState(onUserPannedMap)
    val latestSpec by rememberUpdatedState(spec)
    val latestTilted by rememberUpdatedState(onTilted)
    val tokens = spec.effectiveTokens
    val backgroundArgb = SidecarColors.toArgb(tokens.background)

    val latestViewport by rememberUpdatedState(onViewport)

    remember(context) {
        // The client can only be set once MapLibre knows the app context.
        MapLibre.getInstance(context).also { httpClient?.let(HttpRequestUtil::setOkHttpClient) }
    }

    val mapView = remember {
        // The Explore screen shows a persistent map credit pill, so the MapLibre logo and attribution button stay off.
        val options = MapLibreMapOptions.createFromAttributes(context)
            .logoEnabled(false)
            .attributionEnabled(false)
            .textureMode(overOtherMap)
            .foregroundLoadColor(backgroundArgb)
            // Use Android system fonts for CJK and Hangul map labels without bundling large glyph packs.
            .localIdeographFontFamilyEnabled(true)
            .localIdeographFontFamily("sans-serif")
        MapView(context, options).apply { onCreate(null) }
    }
    val memory = remember { CameraMemory(recenterRequests, northRequests, overviewRequests) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var loadedStyle by remember { mutableStateOf<Style?>(null) }

    val latestPaused by rememberUpdatedState(paused)
    var mapStarted by remember { mutableStateOf(false) }
    var mapResumed by remember { mutableStateOf(false) }

    fun syncMapRenderState() {
        val state = lifecycleOwner.lifecycle.currentState
        val shouldStart = state.isAtLeast(Lifecycle.State.STARTED) && !latestPaused
        val shouldResume = state.isAtLeast(Lifecycle.State.RESUMED) && !latestPaused
        if (shouldStart && !mapStarted) {
            mapView.onStart()
            mapStarted = true
        }
        if (shouldResume && !mapResumed) {
            mapView.onResume()
            mapResumed = true
        }
        if (!shouldResume && mapResumed) {
            mapView.onPause()
            mapResumed = false
        }
        if (!shouldStart && mapStarted) {
            mapView.onStop()
            mapStarted = false
        }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) {
                if (mapResumed) {
                    mapView.onPause()
                    mapResumed = false
                }
                if (mapStarted) {
                    mapView.onStop()
                    mapStarted = false
                }
                mapView.onDestroy()
            } else {
                syncMapRenderState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        syncMapRenderState()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (mapResumed) mapView.onPause()
            if (mapStarted) mapView.onStop()
            mapResumed = false
            mapStarted = false
            mapView.onDestroy()
        }
    }

    LaunchedEffect(paused) {
        syncMapRenderState()
    }

    DisposableEffect(mapView) {
        var disposed = false
        mapView.getMapAsync { readyMap ->
            if (disposed) return@getMapAsync
            readyMap.uiSettings.isLogoEnabled = false
            readyMap.uiSettings.isAttributionEnabled = false
            readyMap.uiSettings.isCompassEnabled = false
            // MapLibre's own tilt would leave the 3D view setting behind, so the touch listener below does it.
            readyMap.uiSettings.isTiltGesturesEnabled = false
            mapView.setOnTouchListener(
                TiltTouchListener(
                    density = density.density,
                    enabled = { latestTilted != null },
                    tiltNow = { (readyMap.cameraPosition.tilt / TILT_3D_DEGREES).toFloat().coerceIn(0f, 1f) },
                    is3d = { latestSpec.camera3d },
                    onTilt = { tilt ->
                        memory.heldTilt = tilt * TILT_3D_DEGREES
                        memory.followFraming = null
                        readyMap.moveCamera(CameraUpdateFactory.tiltTo(tilt * TILT_3D_DEGREES))
                    },
                    onRelease = { settles3d ->
                        memory.heldTilt = null
                        readyMap.animateCamera(CameraUpdateFactory.tiltTo(if (settles3d) TILT_3D_DEGREES else 0.0), TILT_SETTLE_MS)
                        if (settles3d != latestSpec.camera3d) latestTilted?.invoke(settles3d)
                    },
                ),
            )
            readyMap.cameraPosition = lastCamera ?: CameraPosition.Builder().target(DEFAULT_TARGET).zoom(DEFAULT_ZOOM).build()
            readyMap.addOnMapLongClickListener { latLng ->
                latestLongClick(readyMap.tapAt(latLng, mapView, density.density, withPlace = false, languageCode = latestLanguage))
                true
            }
            readyMap.addOnMapClickListener { latLng ->
                val click = latestClick ?: return@addOnMapClickListener false
                click(readyMap.tapAt(latLng, mapView, density.density, languageCode = latestLanguage))
                true
            }
            readyMap.addOnCameraMoveListener { bearing?.degrees = readyMap.cameraPosition.bearing.toFloat() }
            readyMap.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    memory.cameraPlaced = true
                    memory.placedOnRegionOnly = false
                    memory.restingOn = null
                    latestUserPanned()
                }
            }
            readyMap.addOnCameraIdleListener {
                // Working out the map coverage ten times a second would cost what the steps save.
                if (memory.midStep) return@addOnCameraIdleListener
                val visible = readyMap.projection.visibleRegion.latLngBounds
                latestViewport(
                    MapBounds(
                        south = visible.latitudeSouth,
                        west = visible.longitudeWest,
                        north = visible.latitudeNorth,
                        east = visible.longitudeEast,
                    ),
                    readyMap.cameraPosition.zoom,
                )
            }
            map = readyMap
        }
        onDispose {
            disposed = true
            mapView.setOnTouchListener(null)
            map?.let { lastCamera = it.cameraPosition }
        }
    }

    // Token edits and overlay toggles are applied live below; restyle only when the tile source or flat/extruded building switch changes.
    val basemap = spec.basemap
    val extrudeBuildings = spec.camera3d && (
        basemap.sourceType == BasemapSourceType.AUTOMATIC ||
            basemap.normalizedPmtilesUrl() != null ||
            basemap.tileJsonVectorUrl != null
        )
    val styleKey = mapStyleKey(regionFiles, basemap, extrudeBuildings, languageCode)
    LaunchedEffect(map, styleKey) {
        val readyMap = map ?: return@LaunchedEffect
        val files = regionFiles ?: return@LaunchedEffect
        val generation = ++memory.styleGeneration
        loadedStyle = null
        val current = latestSpec
        val accent = current.effectiveTokens.hudAccent
        val builder = if (current.basemap.isExternalStyleJson) {
            Style.Builder().fromUri(current.basemap.tileServerUrl.trim())
        } else {
            Style.Builder().fromJson(OfflineMapStyleBuilder.buildStyleJson(files, current, languageCode = languageCode))
        }
        RiderMarkerBitmaps.all(accent, density.density).forEach { (id, bitmap) -> builder.withImage(id, bitmap) }
        readyMap.setStyle(builder) { style ->
            if (generation == memory.styleGeneration) {
                if (current.basemap.isExternalStyleJson) {
                    MapStyleRuntime.ensureExternalOverlayLayers(style, current.effectiveTokens)
                }
                loadedStyle = style
            }
        }
    }

    val style = loadedStyle
    val outlines by produceState<List<PmtilesRegion>>(initialValue = emptyList(), regionFiles) {
        value = withContext(Dispatchers.IO) { regionFiles.orEmpty().mapNotNull(PmtilesRegionCache::regionFor) }
    }
    val region = outlines.firstOrNull()
    LaunchedEffect(style, tokens) {
        style?.let {
            if (!latestSpec.basemap.isExternalStyleJson) MapStyleRuntime.applyTokens(it, tokens)
        }
    }
    LaunchedEffect(style, tokens.hudAccent) {
        style?.let { MapStyleRuntime.updateMarkerImages(it, tokens.hudAccent, density.density) }
    }
    LaunchedEffect(style, spec.overlays) { style?.let { MapStyleRuntime.applyOverlays(it, spec.overlays) } }
    LaunchedEffect(style, routeGeometry) { style?.let { MapStyleRuntime.setRoute(it, routeGeometry) } }
    LaunchedEffect(style, destinationPin) {
        style?.let { MapStyleRuntime.setPoints(it, RideHudMapLayers.SOURCE_DESTINATION, listOfNotNull(destinationPin)) }
    }
    LaunchedEffect(style, stopPins) { style?.let { MapStyleRuntime.setStops(it, stopPins) } }
    LaunchedEffect(style, resultPins) { style?.let { MapStyleRuntime.setPoints(it, RideHudMapLayers.SOURCE_RESULTS, resultPins) } }
    LaunchedEffect(style, selectedPin) {
        style?.let { MapStyleRuntime.setPoints(it, RideHudMapLayers.SOURCE_SELECTED, listOfNotNull(selectedPin)) }
    }
    LaunchedEffect(style, savedPins) { style?.let { MapStyleRuntime.setPoints(it, RideHudMapLayers.SOURCE_SAVED_PINS, savedPins) } }
    LaunchedEffect(style, rider) { style?.let { MapStyleRuntime.setRider(it, rider) } }
    ShowRiderPins(remember(style) { style?.let(::StylePins) }, tokens, density.density, riderPinStyle, glides = !paused && followMotion != DimMapMotion.ONCE_PER_SECOND, riderPins)
    LaunchedEffect(style, outlines) { style?.let { MapStyleRuntime.setRegionOutlines(it, outlines) } }

    val insets = with(density) {
        CameraInsets(
            left = cameraPadding.calculateLeftPadding(layoutDirection).toPx().toDouble(),
            top = cameraPadding.calculateTopPadding().toPx().toDouble(),
            right = cameraPadding.calculateRightPadding(layoutDirection).toPx().toDouble(),
            bottom = cameraPadding.calculateBottomPadding().toPx().toDouble(),
        )
    }
    val fitMarginPx = with(density) { FIT_MARGIN_DP.dp.toPx().toDouble() }
    val tilt = if (spec.camera3d) TILT_3D_DEGREES else 0.0
    val following = followRider && rider != null && !paused

    // MapLibre keeps redrawing for this fade after every marker move, which would undo the slower redraws.
    val styleFade = remember(style) { style?.takeIf { it.isFullyLoaded }?.transition }
    LaunchedEffect(style, followMotion) {
        val fade = if (followMotion == DimMapMotion.SMOOTH) styleFade else TransitionOptions(0, 0, false)
        // MapLibre throws on a style that a newer one is already replacing.
        if (fade != null && style?.isFullyLoaded == true) style.transition = fade
    }

    LaunchedEffect(map, following, rider, insets, tilt, paused, followMotion, northUp) {
        val readyMap = map ?: return@LaunchedEffect
        if (paused || !followRider || rider == null) return@LaunchedEffect
        val glide = shouldGlideToRider(memory.cameraPlaced, memory.placedOnRegionOnly)
        memory.cameraPlaced = true
        memory.placedOnRegionOnly = false
        val wantedTilt = memory.heldTilt ?: tilt
        val framing = insets to wantedTilt
        val framingInPlace = memory.followFraming == framing
        if (!framingInPlace) memory.followFraming = null
        val target = riderCamera(readyMap, rider, wantedTilt, insets, alignToHeading = true, northUp = northUp)
        val camera = CameraUpdateFactory.newCameraPosition(target)
        when (followMotion(followMotion, glide, framingInPlace)) {
            // Linear easing keeps 1 Hz fixes gliding into each other instead of pulsing.
            DimMapMotion.SMOOTH -> {
                readyMap.easeCamera(camera, FOLLOW_EASE_MS, false)
                if (!framingInPlace) delay(FOLLOW_EASE_MS.toLong())
            }
            DimMapMotion.TEN_PER_SECOND -> {
                try {
                    memory.midStep = true
                    stepCamera(readyMap, target)
                } finally {
                    memory.midStep = false
                }
                readyMap.moveCamera(camera)
            }
            DimMapMotion.ONCE_PER_SECOND, null -> readyMap.moveCamera(camera)
        }
        // Only now, because a new position can cut the glide short.
        memory.followFraming = framing
    }

    LaunchedEffect(map, tilt) {
        val readyMap = map ?: return@LaunchedEffect
        if (following || abs(readyMap.cameraPosition.tilt - tilt) < 0.5) return@LaunchedEffect
        readyMap.animateCamera(CameraUpdateFactory.tiltTo(tilt), CAMERA_EASE_MS)
    }

    LaunchedEffect(map, routeGeometry, following, navigating, focus.isEmpty()) {
        val readyMap = map ?: return@LaunchedEffect
        if (routeGeometry.size < 2) {
            memory.lastFittedRoute = null
            return@LaunchedEffect
        }
        // Only auto-fit in route preview; panning during active navigation must preserve the rider's viewport.
        if (focus.isNotEmpty() || !shouldAutoFitRoute(routeGeometry.size, following, navigating, memory.lastFittedRoute == routeGeometry)) {
            return@LaunchedEffect
        }
        memory.lastFittedRoute = routeGeometry
        memory.cameraPlaced = true
        memory.restingOn = Resting.ROUTE
        fitPoints(readyMap, routeGeometry, tilt, insets, fitMarginPx, animate = true)
    }

    // First placement only: jump to the rider or into the region unless the rider already moved the map.
    LaunchedEffect(map, rider != null, region) {
        val readyMap = map ?: return@LaunchedEffect
        val upgradeToRider = memory.placedOnRegionOnly && rider != null
        if ((memory.cameraPlaced && !upgradeToRider) || following || routeGeometry.size >= 2 || (keepsView && focus.isNotEmpty())) return@LaunchedEffect
        val currentRider = rider
        val currentRegion = region
        val target = readyMap.cameraPosition.target
        when {
            currentRider != null -> {
                readyMap.moveCamera(
                    CameraUpdateFactory.newCameraPosition(riderCamera(readyMap, currentRider, tilt, insets, alignToHeading = false)),
                )
                memory.cameraPlaced = true
                memory.placedOnRegionOnly = false
                memory.restingOn = Resting.RIDER
            }
            currentRegion != null && (target == null || !currentRegion.contains(GeoPoint(target.latitude, target.longitude))) -> {
                fitPoints(readyMap, currentRegion.outline, tilt, insets, 0.0, animate = false)
                memory.cameraPlaced = true
                memory.placedOnRegionOnly = true
            }
        }
    }

    // The sheet that opens with a place gets its height a moment later, so the insets move the place again.
    // A ride stops following only after the place opens, so that change has to bring the map to it too.
    LaunchedEffect(map, focus, focusRequests, insets, following) {
        val readyMap = map ?: return@LaunchedEffect
        if (focus.isEmpty()) {
            // Closing a place shows the whole route again.
            if (memory.focused && routeGeometry.size >= 2 && !navigating) {
                memory.lastFittedRoute = routeGeometry
                memory.restingOn = Resting.ROUTE
                fitPoints(readyMap, routeGeometry, tilt, insets, fitMarginPx, animate = true)
            }
            memory.focused = false
            memory.focusedOn = null
            return@LaunchedEffect
        }
        val moved = memory.focusedOn == focus && memory.handledFocus == focusRequests && memory.restingOn != Resting.FOCUS
        if (following || moved) return@LaunchedEffect
        memory.focused = true
        memory.focusedOn = focus
        memory.handledFocus = focusRequests
        memory.restingOn = Resting.FOCUS
        // A map that opens on its places has no other view to come from.
        val opens = keepsView && !memory.cameraPlaced
        memory.cameraPlaced = true
        memory.placedOnRegionOnly = false
        val single = focus.singleOrNull()
        when {
            single == null -> fitPoints(readyMap, focus, tilt, insets, fitMarginPx, animate = !opens)
            !keepsView || opens -> focusOn(readyMap, single, insets)
            !readyMap.projection.visibleRegion.latLngBounds.contains(LatLng(single.latitude, single.longitude)) ->
                readyMap.easeCamera(CameraUpdateFactory.newLatLng(LatLng(single.latitude, single.longitude)), CAMERA_EASE_MS)
        }
    }

    LaunchedEffect(map, northRequests) {
        val readyMap = map ?: return@LaunchedEffect
        if (northRequests == memory.handledNorth) return@LaunchedEffect
        memory.handledNorth = northRequests
        readyMap.animateCamera(CameraUpdateFactory.bearingTo(0.0), CAMERA_EASE_MS)
    }

    LaunchedEffect(map, overviewRequests) {
        val readyMap = map ?: return@LaunchedEffect
        if (overviewRequests == memory.handledOverview) return@LaunchedEffect
        memory.handledOverview = overviewRequests
        memory.restingOn = Resting.ROUTE
        fitPoints(readyMap, routeGeometry, 0.0, insets, fitMarginPx, animate = true)
    }

    // A card opening at the bottom would otherwise cover the rider's own position.
    LaunchedEffect(map, insets) {
        val readyMap = map ?: return@LaunchedEffect
        val currentRider = rider ?: return@LaunchedEffect
        if (following || memory.restingOn != Resting.RIDER) return@LaunchedEffect
        val camera = riderCamera(readyMap, currentRider, tilt, insets, alignToHeading = false)
        val keepZoom = CameraPosition.Builder(camera).zoom(readyMap.cameraPosition.zoom).build()
        readyMap.easeCamera(CameraUpdateFactory.newCameraPosition(keepZoom), CAMERA_EASE_MS)
    }

    // The route card gets its final height only after the route is drawn, and grows with each stop.
    LaunchedEffect(map, insets) {
        val readyMap = map ?: return@LaunchedEffect
        if (memory.restingOn != Resting.ROUTE || focus.isNotEmpty() || !shouldAutoFitRoute(routeGeometry.size, following, navigating, alreadyFitted = false)) {
            return@LaunchedEffect
        }
        fitPoints(readyMap, routeGeometry, tilt, insets, fitMarginPx, animate = true)
    }

    LaunchedEffect(map, recenterRequests) {
        val readyMap = map ?: return@LaunchedEffect
        if (recenterRequests == memory.handledRecenter) return@LaunchedEffect
        memory.handledRecenter = recenterRequests
        memory.cameraPlaced = true
        memory.placedOnRegionOnly = false
        memory.restingOn = if (rider != null) Resting.RIDER else Resting.ROUTE
        val currentRider = rider
        val currentRegion = region
        when {
            currentRider != null -> readyMap.easeCamera(
                CameraUpdateFactory.newCameraPosition(riderCamera(readyMap, currentRider, tilt, insets, alignToHeading = followRider, northUp = followRider && northUp)),
                CAMERA_EASE_MS,
            )
            routeGeometry.size >= 2 -> fitPoints(readyMap, routeGeometry, tilt, insets, fitMarginPx, animate = true)
            currentRegion != null -> fitPoints(readyMap, currentRegion.outline, tilt, insets, 0.0, animate = true)
            else -> readyMap.easeCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(DEFAULT_TARGET)
                        .zoom(DEFAULT_ZOOM)
                        .bearing(0.0)
                        .tilt(tilt)
                        .padding(insets.toArray())
                        .build(),
                ),
                CAMERA_EASE_MS,
            )
        }
    }

    LaunchedEffect(map, bearing) { map?.let { bearing?.degrees = it.cameraPosition.bearing.toFloat() } }

    Box(modifier = modifier.background(Color(backgroundArgb))) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
    }
}


private fun riderCamera(
    map: MapLibreMap,
    rider: RiderMarker,
    tilt: Double,
    insets: CameraInsets,
    alignToHeading: Boolean,
    northUp: Boolean = false,
): CameraPosition {
    val heading = if (northUp) 0.0 else rider.headingDegrees?.takeIf { alignToHeading && it.isFinite() }
    return CameraPosition.Builder()
        .target(LatLng(rider.point.latitude, rider.point.longitude))
        .zoom(FOLLOW_ZOOM)
        .bearing(heading ?: map.cameraPosition.bearing)
        .tilt(tilt)
        .padding(insets.toArray())
        .build()
}

// Keeps a closer zoom the rider already has, and never leaves the place under the sheet.
private fun focusOn(map: MapLibreMap, place: GeoPoint, insets: CameraInsets) {
    val camera = CameraPosition.Builder(map.cameraPosition)
        .target(LatLng(place.latitude, place.longitude))
        .zoom(map.cameraPosition.zoom.coerceAtLeast(PLACE_ZOOM))
        .padding(insets.toArray())
        .build()
    map.easeCamera(CameraUpdateFactory.newCameraPosition(camera), CAMERA_EASE_MS)
}

// The first nine of ten equal moves that cover the second until the next GPS position.
private suspend fun stepCamera(map: MapLibreMap, target: CameraPosition) {
    val start = map.cameraPosition
    val from = start.target
    val to = target.target
    if (from != null && to != null) {
        for (step in 1 until FOLLOW_STEPS) {
            val fraction = step / FOLLOW_STEPS.toDouble()
            val position = CameraPosition.Builder(target)
                .target(LatLng(from.latitude + (to.latitude - from.latitude) * fraction, from.longitude + (to.longitude - from.longitude) * fraction))
                .bearing(turnToward(start.bearing, target.bearing, fraction))
                .build()
            map.moveCamera(CameraUpdateFactory.newCameraPosition(position))
            delay(FOLLOW_STEP_MS)
        }
    }
}

internal fun tiltedBounds(north: Double, south: Double, east: Double, west: Double, tilt: Double): LatLngBounds {
    val middle = (north + south) / 2
    // Never quite flat, because a box without height has no fitting zoom.
    val half = ((north - south) / 2 * cos(Math.toRadians(tilt))).coerceAtLeast(1e-7)
    return LatLngBounds.from(middle + half, east, middle - half, west)
}

private fun fitPoints(
    map: MapLibreMap,
    points: List<GeoPoint>,
    tilt: Double,
    insets: CameraInsets,
    marginPx: Double,
    animate: Boolean,
) {
    if (points.isEmpty()) return
    val north = points.maxOf { it.latitude }
    val south = points.minOf { it.latitude }
    val east = points.maxOf { it.longitude }
    val west = points.minOf { it.longitude }
    // A zero-area box has no fitting zoom, so a single point gets the riding zoom instead.
    val update = if (north - south < 1e-6 && east - west < 1e-6) {
        CameraUpdateFactory.newCameraPosition(
            CameraPosition.Builder()
                .target(LatLng(north, east))
                .zoom(FOLLOW_ZOOM)
                .tilt(tilt)
                .padding(insets.toArray())
                .build(),
        )
    } else {
        val bounds = LatLngBounds.Builder().include(LatLng(north, east)).include(LatLng(south, west)).build()
        val padding = intArrayOf(
            (insets.left + marginPx).roundToInt(),
            (insets.top + marginPx).roundToInt(),
            (insets.right + marginPx).roundToInt(),
            (insets.bottom + marginPx).roundToInt(),
        )
        // MapLibre sizes tilted fits as if flat. Tilting shortens the view north to south, and the near end still needs some room to grow.
        val flat = if (tilt > 0.0) map.getCameraForLatLngBounds(tiltedBounds(north, south, east, west, tilt), padding, 0.0, 0.0) else null
        if (flat != null) {
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder()
                    .target(LatLng((north + south) / 2, (east + west) / 2))
                    .zoom(flat.zoom - TILT_FIT_ZOOM_OUT)
                    .bearing(0.0)
                    .tilt(tilt)
                    .padding(insets.toArray())
                    .build(),
            )
        } else {
            CameraUpdateFactory.newLatLngBounds(bounds, 0.0, tilt, padding[0], padding[1], padding[2], padding[3])
        }
    }
    if (animate) map.easeCamera(update, CAMERA_EASE_MS) else map.moveCamera(update)
}
