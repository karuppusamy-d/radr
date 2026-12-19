package com.radr.app.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.radr.app.domain.navigation.GeoPoint
import com.radr.core.protocol.ThemeId
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.lineCap
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineJoin
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import java.io.File

private const val ROUTE_SOURCE_ID = "radr-route-source"
private const val ROUTE_LAYER_ID = "radr-route-layer"
private const val PIN_SOURCE_ID = "radr-pin-source"
private const val PIN_LAYER_ID = "radr-pin-layer"

@Composable
fun MapLibreHudView(
    themeId: ThemeId,
    pmtilesFile: File?,
    modifier: Modifier = Modifier,
    routeGeometry: List<GeoPoint> = emptyList(),
    destinationPin: GeoPoint? = null,
    onMapLongClick: (GeoPoint) -> Unit = {},
    initialLatitude: Double = 13.0604,
    initialLongitude: Double = 80.2580,
    initialZoom: Double = 13.5,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestLongClick by rememberUpdatedState(onMapLongClick)

    remember(context) { MapLibre.getInstance(context) }

    val mapView = remember {
        MapView(context).apply {
            onCreate(null)
        }
    }

    var mapRef by remember { mutableStateOf<MapLibreMap?>(null) }
    var cameraInitialized by remember { mutableStateOf(false) }

    val styleJson = remember(pmtilesFile?.absolutePath, themeId) {
        OfflineMapStyleBuilder.buildStyleJson(pmtilesFile = pmtilesFile, themeId = themeId)
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(styleJson) {
        mapView.getMapAsync { map ->
            mapRef = map
            map.uiSettings.isAttributionEnabled = false
            map.uiSettings.isLogoEnabled = false
            if (!cameraInitialized) {
                map.cameraPosition = CameraPosition.Builder()
                    .target(LatLng(initialLatitude, initialLongitude))
                    .zoom(initialZoom)
                    .build()
                cameraInitialized = true
            }
            map.addOnMapLongClickListener { latLng ->
                latestLongClick(GeoPoint(latLng.latitude, latLng.longitude))
                true
            }
            map.setStyle(Style.Builder().fromJson(styleJson)) { style ->
                applyRouteAndPinOverlay(style, routeGeometry, destinationPin, themeId)
            }
        }
    }

    LaunchedEffect(mapRef, routeGeometry, destinationPin, themeId) {
        val style = mapRef?.style ?: return@LaunchedEffect
        if (style.isFullyLoaded) {
            applyRouteAndPinOverlay(style, routeGeometry, destinationPin, themeId)
        }
    }

    Box(modifier = modifier.background(Color.Black)) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize(),
        )
        Text(
            text = if (pmtilesFile != null) {
                "${pmtilesFile.name} | ${OfflineMapStyleBuilder.OSM_ATTRIBUTION} | Long-press to route"
            } else {
                "Import .pmtiles via MAPS | ${OfflineMapStyleBuilder.OSM_ATTRIBUTION}"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp),
        )
    }
}

private fun applyRouteAndPinOverlay(
    style: Style,
    routeGeometry: List<GeoPoint>,
    destinationPin: GeoPoint?,
    themeId: ThemeId,
) {
    val accentHex = when (themeId) {
        ThemeId.VECTOR -> "#00F0FF"
        ThemeId.RACE_TRACK -> "#FF6B00"
        ThemeId.GREEN_CRT, ThemeId.UNKNOWN -> "#00FF41"
    }

    val routeFeatures = if (routeGeometry.size >= 2) {
        val points = routeGeometry.map { Point.fromLngLat(it.longitude, it.latitude) }
        FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(points)))
    } else {
        FeatureCollection.fromFeatures(emptyList())
    }

    val existingRouteSource = style.getSourceAs<GeoJsonSource>(ROUTE_SOURCE_ID)
    if (existingRouteSource != null) {
        existingRouteSource.setGeoJson(routeFeatures)
    } else {
        style.addSource(GeoJsonSource(ROUTE_SOURCE_ID, routeFeatures))
        style.addLayer(
            LineLayer(ROUTE_LAYER_ID, ROUTE_SOURCE_ID).withProperties(
                lineColor("#FFFFFF"),
                lineWidth(5.5f),
                lineCap(Property.LINE_CAP_ROUND),
                lineJoin(Property.LINE_JOIN_ROUND),
            )
        )
    }

    val pinFeatures = if (destinationPin != null) {
        FeatureCollection.fromFeature(
            Feature.fromGeometry(Point.fromLngLat(destinationPin.longitude, destinationPin.latitude))
        )
    } else {
        FeatureCollection.fromFeatures(emptyList())
    }

    val existingPinSource = style.getSourceAs<GeoJsonSource>(PIN_SOURCE_ID)
    if (existingPinSource != null) {
        existingPinSource.setGeoJson(pinFeatures)
    } else {
        style.addSource(GeoJsonSource(PIN_SOURCE_ID, pinFeatures))
        style.addLayer(
            CircleLayer(PIN_LAYER_ID, PIN_SOURCE_ID).withProperties(
                circleRadius(8.5f),
                circleColor(accentHex),
                circleStrokeColor("#FFFFFF"),
                circleStrokeWidth(2.5f),
            )
        )
    }
}
