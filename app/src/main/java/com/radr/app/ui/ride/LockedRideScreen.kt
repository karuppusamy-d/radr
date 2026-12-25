package com.radr.app.ui.ride

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.map.MapLibreHudView
import com.radr.app.map.RiderMarker
import com.radr.app.ui.RadrAppViewModel
import com.radr.app.ui.explore.ActiveNavSheet
import com.radr.app.ui.explore.AttributionPill
import com.radr.app.ui.explore.NavBanner
import com.radr.app.ui.explore.fullyOfflineRegions

// All a locked phone may show: this ride, without search, saved places, account or the destination's name.
@Composable
fun LockedRideScreen(app: RadrAppViewModel, onUnlock: () -> Unit) {
    val settings by app.settings.collectAsStateWithLifecycle()
    val spec by app.mapSpec.collectAsStateWithLifecycle()
    val regionFiles by app.regionFiles.collectAsStateWithLifecycle()
    val coverage by app.viewCoverage.collectAsStateWithLifecycle()
    val route by app.rideRoute.collectAsStateWithLifecycle()
    val tick by app.liveTick.collectAsStateWithLifecycle()
    var follow by remember { mutableStateOf(true) }
    var recenterRequests by remember { mutableIntStateOf(0) }

    val latitude = tick?.latitude
    val longitude = tick?.longitude
    Box(modifier = Modifier.fillMaxSize()) {
        MapLibreHudView(
            regionFiles = regionFiles,
            spec = spec,
            routeGeometry = route?.geometry.orEmpty(),
            destinationPin = route?.geometry?.lastOrNull(),
            savedPins = emptyList(),
            stopPins = route?.stops.orEmpty().map { it.point },
            rider = if (latitude != null && longitude != null) RiderMarker(GeoPoint(latitude, longitude), tick?.headingDeg?.toDouble()) else null,
            followRider = follow,
            cameraPadding = PaddingValues(top = 150.dp, bottom = 230.dp),
            onMapLongClick = {},
            onUserPannedMap = { follow = false },
            navigating = true,
            showCompass = false,
            modifier = Modifier.fillMaxSize(),
            recenterRequests = recenterRequests,
            httpClient = app.mapHttpClient,
            onViewport = app::onMapViewport,
        )
        Box(modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
            // Until the route is known, there is no telling which road name is really the destination.
            NavBanner(tick = tick.takeIf { route != null }, settings = settings, onSearch = null, hiddenDestination = route?.destinationLabel.orEmpty())
        }
        Column(
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(modifier = Modifier.weight(1f)) {
                    AttributionPill(settings.basemap.attributionLabel(coverage.fullyOfflineRegions()))
                }
                if (!follow) {
                    FilledTonalButton(onClick = {
                        follow = true
                        recenterRequests += 1
                    }) { Text("Recenter") }
                }
                FilledTonalButton(onClick = onUnlock) { Text("Unlock") }
            }
            ActiveNavSheet(
                tick = tick,
                settings = settings,
                status = "",
                onEndRide = app::stopRide,
            )
        }
    }
}
