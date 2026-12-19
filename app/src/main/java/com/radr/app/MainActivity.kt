package com.radr.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.radr.app.data.map.InstalledRegion
import com.radr.app.data.map.OfflineRegionStore
import com.radr.app.data.navigation.ActiveRouteStore
import com.radr.app.data.navigation.FusedLocationProviderAdapter
import com.radr.app.data.navigation.PersistedActiveRoute
import com.radr.app.data.navigation.ReplayNavigationEngine
import com.radr.app.data.navigation.StadiaValhallaRoutingProvider
import com.radr.app.data.settings.RadrPreferencesRepository
import com.radr.app.data.settings.RadrSettings
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.NavigationRoute
import com.radr.app.map.MapLibreHudView
import com.radr.app.navigation.NavigationService
import com.radr.app.sidecar.WearablePhoneSidecarTransport
import com.radr.app.ui.theme.Black
import com.radr.app.ui.theme.NeonBluePrimary
import com.radr.app.ui.theme.NeonGreenPrimary
import com.radr.app.ui.theme.NeonOrangePrimary
import com.radr.app.ui.theme.RadrColorTheme
import com.radr.app.ui.theme.RadrTheme
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.UnitSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val context = LocalContext.current
            val scope = rememberCoroutineScope()

            val preferencesRepo = remember { RadrPreferencesRepository(context) }
            val regionStore = remember { OfflineRegionStore(context) }
            val activeRouteStore = remember { ActiveRouteStore(context) }
            val sidecarTransport = remember { WearablePhoneSidecarTransport(context) }
            val routingProvider = remember { StadiaValhallaRoutingProvider(BuildConfig.STADIA_MAPS_API_KEY) }
            val locationProvider = remember { FusedLocationProviderAdapter(context) }

            val settings by preferencesRepo.settings.collectAsState(initial = RadrSettings())
            val isRunning by NavigationService.isRunning.collectAsState()
            val statusSummary by NavigationService.statusSummary.collectAsState()
            val serviceTheme by NavigationService.activeTheme.collectAsState()

            var installedRegions by remember { mutableStateOf(regionStore.listRegions()) }
            var showRegionsDialog by remember { mutableStateOf(false) }
            var showSettingsDialog by remember { mutableStateOf(false) }
            var statusBanner by remember { mutableStateOf<String?>(null) }

            var destinationPin by remember { mutableStateOf<GeoPoint?>(null) }
            var previewRoute by remember { mutableStateOf<NavigationRoute?>(null) }
            var pendingLiveStart by remember { mutableStateOf<Pair<NavigationRoute, Boolean>?>(null) }
            var recoverableRoute by remember {
                mutableStateOf<PersistedActiveRoute?>(
                    if (!NavigationService.isRunning.value) activeRouteStore.load() else null
                )
            }

            val activeRegion = remember(installedRegions, settings.activeRegionFileName) {
                regionStore.resolveActiveRegion(settings.activeRegionFileName)
            }

            LaunchedEffect(serviceTheme) {
                val theme = serviceTheme ?: return@LaunchedEffect
                if (theme != ThemeId.UNKNOWN && theme != settings.themeId) {
                    preferencesRepo.setTheme(theme)
                }
            }

            val permissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestMultiplePermissions()
            ) { results ->
                val fineGranted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true
                val pending = pendingLiveStart
                pendingLiveStart = null
                if (fineGranted && pending != null) {
                    statusBanner = null
                    recoverableRoute = null
                    NavigationService.startNavigation(
                        context = context,
                        route = pending.first,
                        themeId = settings.themeId,
                        unitSystem = settings.unitSystem,
                        hapticsEnabled = settings.hapticsEnabled,
                        useLiveGps = pending.second,
                    )
                } else {
                    statusBanner = "Precise (fine) location is required before starting turn-by-turn navigation."
                }
            }

            val importPmtilesLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri == null) return@rememberLauncherForActivityResult
                statusBanner = "Importing PMTiles..."
                scope.launch {
                    val result = withContext(Dispatchers.IO) { regionStore.importFromUri(context, uri) }
                    result.onSuccess { imported ->
                        installedRegions = regionStore.listRegions()
                        preferencesRepo.setActiveRegion(imported.fileName)
                        statusBanner = "Imported ${imported.fileName}"
                    }.onFailure { err ->
                        statusBanner = "Import failed: ${err.message ?: "invalid file"}"
                    }
                }
            }

            fun syncSettingsToWatch(updated: RadrSettings) {
                scope.launch { sidecarTransport.putSettings(updated.toWirePayload()) }
            }

            fun startRouteWithPermissionCheck(route: NavigationRoute, useLiveGps: Boolean) {
                val fineGranted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED
                if (fineGranted) {
                    statusBanner = null
                    recoverableRoute = null
                    NavigationService.startNavigation(
                        context = context,
                        route = route,
                        themeId = settings.themeId,
                        unitSystem = settings.unitSystem,
                        hapticsEnabled = settings.hapticsEnabled,
                        useLiveGps = useLiveGps,
                    )
                } else {
                    pendingLiveStart = route to useLiveGps
                    val needed = buildList {
                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                        add(Manifest.permission.ACCESS_COARSE_LOCATION)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            add(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }.toTypedArray()
                    permissionLauncher.launch(needed)
                }
            }

            fun computePinRoute(pin: GeoPoint, profile: RiderProfile) {
                destinationPin = pin
                statusBanner = "Routing (${profile.name.lowercase()})..."
                scope.launch {
                    val origin = locationProvider.lastKnownLocation()?.point
                        ?: GeoPoint(13.0580, 80.2540)
                    val label = String.format(Locale.US, "%.4f, %.4f", pin.latitude, pin.longitude)
                    routingProvider.computeRoute(
                        origin = origin,
                        destination = pin,
                        destinationLabel = label,
                        profile = profile,
                    ).onSuccess { route ->
                        previewRoute = route
                        statusBanner = null
                    }.onFailure { err ->
                        statusBanner = "Route error: ${err.message ?: "offline"}"
                    }
                }
            }

            RadrTheme(themeStyle = settings.themeId.toColorTheme()) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    RadrMainScreen(
                        settings = settings,
                        isNavigating = isRunning,
                        statusSummary = statusBanner ?: statusSummary,
                        pmtilesFile = activeRegion?.file,
                        previewRoute = previewRoute,
                        destinationPin = destinationPin,
                        recoverableRoute = recoverableRoute,
                        onOpenMaps = {
                            installedRegions = regionStore.listRegions()
                            showRegionsDialog = true
                        },
                        onOpenSettings = { showSettingsDialog = true },
                        onMapLongClick = { pin -> computePinRoute(pin, settings.riderProfile) },
                        onProfileSelected = { newProfile ->
                            val updated = settings.copy(riderProfile = newProfile)
                            scope.launch { preferencesRepo.setRiderProfile(newProfile) }
                            syncSettingsToWatch(updated)
                            destinationPin?.let { pin -> computePinRoute(pin, newProfile) }
                        },
                        onThemeSelected = { newTheme ->
                            val updated = settings.copy(themeId = newTheme)
                            scope.launch { preferencesRepo.setTheme(newTheme) }
                            syncSettingsToWatch(updated)
                            if (isRunning) {
                                NavigationService.updateTheme(context, newTheme)
                            }
                        },
                        onStartPreview = { useLiveGps ->
                            val route = previewRoute ?: ReplayNavigationEngine.sampleRoute(settings.riderProfile)
                            startRouteWithPermissionCheck(route, useLiveGps)
                        },
                        onClearPreview = {
                            previewRoute = null
                            destinationPin = null
                            statusBanner = null
                        },
                        onResumeRecovered = {
                            val saved = recoverableRoute ?: return@RadrMainScreen
                            startRouteWithPermissionCheck(saved.toNavigationRoute(), useLiveGps = false)
                        },
                        onDiscardRecovered = {
                            activeRouteStore.clear()
                            recoverableRoute = null
                        },
                        onStopNavigation = {
                            NavigationService.stop(context)
                        },
                    )
                }

                if (showRegionsDialog) {
                    RegionManagerDialog(
                        regions = installedRegions,
                        activeFileName = activeRegion?.fileName,
                        onImportClick = { importPmtilesLauncher.launch(arrayOf("*/*")) },
                        onSelectRegion = { fileName ->
                            scope.launch { preferencesRepo.setActiveRegion(fileName) }
                            showRegionsDialog = false
                        },
                        onDeleteRegion = { fileName ->
                            regionStore.deleteRegion(fileName)
                            installedRegions = regionStore.listRegions()
                            if (settings.activeRegionFileName == fileName) {
                                scope.launch {
                                    preferencesRepo.setActiveRegion(installedRegions.firstOrNull()?.fileName)
                                }
                            }
                        },
                        onDismiss = { showRegionsDialog = false },
                    )
                }

                if (showSettingsDialog) {
                    SettingsDialog(
                        settings = settings,
                        onUnitSystemChanged = { units ->
                            val updated = settings.copy(unitSystem = units)
                            scope.launch { preferencesRepo.setUnitSystem(units) }
                            syncSettingsToWatch(updated)
                        },
                        onHapticsChanged = { enabled ->
                            val updated = settings.copy(hapticsEnabled = enabled)
                            scope.launch { preferencesRepo.setHapticsEnabled(enabled) }
                            syncSettingsToWatch(updated)
                        },
                        onDismiss = { showSettingsDialog = false },
                    )
                }
            }
        }
    }
}

private fun ThemeId.toColorTheme(): RadrColorTheme = when (this) {
    ThemeId.VECTOR -> RadrColorTheme.VECTOR
    ThemeId.RACE_TRACK -> RadrColorTheme.RACE_TRACK
    ThemeId.GREEN_CRT, ThemeId.UNKNOWN -> RadrColorTheme.GREEN_CRT
}

@Composable
fun RadrMainScreen(
    settings: RadrSettings,
    isNavigating: Boolean,
    statusSummary: String,
    pmtilesFile: File?,
    previewRoute: NavigationRoute?,
    destinationPin: GeoPoint?,
    recoverableRoute: PersistedActiveRoute?,
    onOpenMaps: () -> Unit,
    onOpenSettings: () -> Unit,
    onMapLongClick: (GeoPoint) -> Unit,
    onProfileSelected: (RiderProfile) -> Unit,
    onThemeSelected: (ThemeId) -> Unit,
    onStartPreview: (useLiveGps: Boolean) -> Unit,
    onClearPreview: () -> Unit,
    onResumeRecovered: () -> Unit,
    onDiscardRecovered: () -> Unit,
    onStopNavigation: () -> Unit,
    showMap: Boolean = true,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "RADR",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenMaps) {
                    Text("MAPS", color = MaterialTheme.colorScheme.primary)
                }
                OutlinedButton(onClick = onOpenSettings) {
                    Text(
                        text = if (settings.unitSystem == UnitSystem.IMPERIAL) "MI" else "KM",
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = statusSummary,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondary,
        )

        if (recoverableRoute != null && !isNavigating) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Black,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Resume: ${recoverableRoute.destinationLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onResumeRecovered) { Text("RESUME") }
                    TextButton(onClick = onDiscardRecovered) { Text("DISCARD") }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (showMap) {
            MapLibreHudView(
                themeId = settings.themeId,
                pmtilesFile = pmtilesFile,
                routeGeometry = previewRoute?.geometry.orEmpty(),
                destinationPin = destinationPin,
                onMapLongClick = onMapLongClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
            Spacer(modifier = Modifier.height(10.dp))
        }

        if (previewRoute != null && !isNavigating) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Black,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = "${previewRoute.destinationLabel} (${formatDistance(previewRoute.totalDistanceMeters, settings.unitSystem)})",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = { onStartPreview(true) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = Black,
                            ),
                        ) {
                            Text("RIDE GPS")
                        }
                        OutlinedButton(
                            onClick = { onStartPreview(false) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("REPLAY", color = MaterialTheme.colorScheme.primary)
                        }
                        TextButton(onClick = onClearPreview) {
                            Text("CLEAR")
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            ProfileToggleButton(
                label = "MOTO",
                selected = settings.riderProfile == RiderProfile.MOTORCYCLE,
                onClick = { onProfileSelected(RiderProfile.MOTORCYCLE) },
            )
            ProfileToggleButton(
                label = "BIKE",
                selected = settings.riderProfile == RiderProfile.BICYCLE,
                onClick = { onProfileSelected(RiderProfile.BICYCLE) },
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            ThemeButton(
                text = "GREEN",
                onClick = { onThemeSelected(ThemeId.GREEN_CRT) },
                color = NeonGreenPrimary,
            )
            ThemeButton(
                text = "BLUE",
                onClick = { onThemeSelected(ThemeId.VECTOR) },
                color = NeonBluePrimary,
            )
            ThemeButton(
                text = "ORANGE",
                onClick = { onThemeSelected(ThemeId.RACE_TRACK) },
                color = NeonOrangePrimary,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Button(
            onClick = {
                if (isNavigating) onStopNavigation() else onStartPreview(false)
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isNavigating) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                contentColor = Black,
            ),
        ) {
            Text(text = if (isNavigating) "STOP NAVIGATION" else "START REPLAY NAVIGATION")
        }
    }
}

@Composable
private fun RegionManagerDialog(
    regions: List<InstalledRegion>,
    activeFileName: String?,
    onImportClick: () -> Unit,
    onSelectRegion: (String) -> Unit,
    onDeleteRegion: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Black,
        title = { Text("Offline PMTiles Regions", color = MaterialTheme.colorScheme.primary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (regions.isEmpty()) {
                    Text("No .pmtiles regions imported yet.", color = MaterialTheme.colorScheme.onSecondary)
                } else {
                    val platformLocale = LocalLocale.current.platformLocale
                    regions.forEach { region ->
                        val sizeMb = String.format(platformLocale, "%.1f MB", region.sizeBytes / (1024.0 * 1024.0))
                        val activeTag = if (region.fileName == activeFileName) " [ACTIVE]" else ""
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = { onSelectRegion(region.fileName) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("${region.fileName} ($sizeMb)$activeTag")
                            }
                            TextButton(onClick = { onDeleteRegion(region.fileName) }) {
                                Text("DEL", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onImportClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = Black,
                ),
            ) {
                Text("IMPORT .PMTILES")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("CLOSE") }
        },
    )
}

@Composable
private fun SettingsDialog(
    settings: RadrSettings,
    onUnitSystemChanged: (UnitSystem) -> Unit,
    onHapticsChanged: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Black,
        title = { Text("Rider Settings", color = MaterialTheme.colorScheme.primary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Units (synced to watch)", color = MaterialTheme.colorScheme.onSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfileToggleButton(
                        label = "METRIC (KM)",
                        selected = settings.unitSystem == UnitSystem.METRIC,
                        onClick = { onUnitSystemChanged(UnitSystem.METRIC) },
                    )
                    ProfileToggleButton(
                        label = "IMPERIAL (MI)",
                        selected = settings.unitSystem == UnitSystem.IMPERIAL,
                        onClick = { onUnitSystemChanged(UnitSystem.IMPERIAL) },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Watch haptics", color = MaterialTheme.colorScheme.onSecondary)
                    Switch(
                        checked = settings.hapticsEnabled,
                        onCheckedChange = onHapticsChanged,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("DONE") }
        },
    )
}

private fun formatDistance(meters: Int, unitSystem: UnitSystem): String = when (unitSystem) {
    UnitSystem.IMPERIAL -> {
        val feet = (meters * 3.28084).toInt()
        if (feet >= 1000) String.format(Locale.getDefault(), "%.1f mi", meters / 1609.34) else "$feet ft"
    }
    UnitSystem.METRIC, UnitSystem.UNKNOWN -> {
        if (meters >= 1000) String.format(Locale.getDefault(), "%.1f km", meters / 1000.0) else "$meters m"
    }
}

@Composable
private fun ProfileToggleButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    if (selected) {
        Button(
            onClick = onClick,
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = Black,
            ),
        ) {
            Text(text = label)
        }
    } else {
        OutlinedButton(onClick = onClick) {
            Text(text = label, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
fun ThemeButton(text: String, onClick: () -> Unit, color: Color) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = Black,
        ),
    ) {
        Text(text = text)
    }
}

@Preview(showBackground = true)
@Composable
fun ThemeSelectorPreview() {
    RadrTheme {
        RadrMainScreen(
            settings = RadrSettings(),
            isNavigating = false,
            statusSummary = "Idle",
            pmtilesFile = null,
            previewRoute = null,
            destinationPin = null,
            recoverableRoute = null,
            onOpenMaps = {},
            onOpenSettings = {},
            onMapLongClick = {},
            onProfileSelected = {},
            onThemeSelected = {},
            onStartPreview = {},
            onClearPreview = {},
            onResumeRecovered = {},
            onDiscardRecovered = {},
            onStopNavigation = {},
            showMap = false,
        )
    }
}
