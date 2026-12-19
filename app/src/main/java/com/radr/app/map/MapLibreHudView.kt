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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.radr.core.protocol.ThemeId
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import java.io.File

@Composable
fun MapLibreHudView(
    themeId: ThemeId,
    pmtilesFile: File?,
    modifier: Modifier = Modifier,
    initialLatitude: Double = 12.9716,
    initialLongitude: Double = 77.5946,
    initialZoom: Double = 14.0,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    remember(context) { MapLibre.getInstance(context) }

    val mapView = remember {
        MapView(context).apply {
            onCreate(null)
        }
    }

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
            map.uiSettings.isAttributionEnabled = false
            map.uiSettings.isLogoEnabled = false
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(initialLatitude, initialLongitude))
                .zoom(initialZoom)
                .build()
            map.setStyle(Style.Builder().fromJson(styleJson))
        }
    }

    Box(modifier = modifier.background(Color.Black)) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize(),
        )
        Text(
            text = if (pmtilesFile != null) {
                "${pmtilesFile.name} | ${OfflineMapStyleBuilder.OSM_ATTRIBUTION}"
            } else {
                "No .pmtiles imported in filesDir/maps | ${OfflineMapStyleBuilder.OSM_ATTRIBUTION}"
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp),
        )
    }
}
