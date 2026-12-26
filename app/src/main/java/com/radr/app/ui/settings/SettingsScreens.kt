package com.radr.app.ui.settings

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.radr.app.BuildConfig
import com.radr.app.R
import com.radr.app.data.settings.AppSeed
import com.radr.app.data.settings.AppThemeMode
import com.radr.app.data.settings.BasemapSourceType
import com.radr.app.data.settings.BatterySaverDelay
import com.radr.app.data.settings.BatterySaverLayout
import com.radr.app.data.settings.DimMapMotion
import com.radr.app.data.settings.RadrSettings
import com.radr.app.ui.PhonePermissionState
import com.radr.app.ui.RadrFormat
import com.radr.app.ui.WatchLinkStatus
import com.radr.app.ui.components.AvatarBadge
import com.radr.app.ui.components.GroupDivider
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.StatRow
import com.radr.app.ui.components.SurfaceGroup
import com.radr.app.ui.components.SwatchDot
import com.radr.app.ui.components.SyncBadge
import com.radr.app.ui.components.SyncTone
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SidecarConstants
import com.radr.core.protocol.UnitSystem
import com.radr.core.protocol.WatchHudStyle

enum class SettingsSub(val title: String) {
    ACCOUNT("Account & Cloud Sync"),
    OFFLINE_MAPS("Offline Maps"),
    BASEMAPS("Custom Basemaps"),
    STUDIO("Theme Studio"),
    NAV("Navigation & Rider"),
    WATCH("Watch Sidecar & HUD"),
    DEVELOPER("Developer Options"),
    ATTRIBUTION("Attribution & Privacy"),
}

data class AccountSummary(
    val initials: String?,
    val title: String,
    val subtitle: String,
    val badge: String,
    val tone: SyncTone,
)

data class SettingsDiagnostics(
    val liveTicks: Long,
    val durableSnapshots: Int,
    val cloudEvents: String,
    val regionCount: Int,
    val phoneThemeLabel: String = "Atlas Night",
    val watchThemeLabel: String = "Phosphor",
    val planName: String,
    val showProBadgeForStudio: Boolean = false,
)

data class SettingsActions(
    val onOpenSub: (SettingsSub) -> Unit,
    val onBack: () -> Unit,
    val onOpenPlans: (() -> Unit)?,
    val onOpenStudio: () -> Unit,
    val onImportGpx: () -> Unit,
    val onShowSafetyNotice: () -> Unit,
    val onForceResync: () -> Unit,
    val onRefreshWatch: () -> Unit,
    val onThemeMode: (AppThemeMode) -> Unit,
    val onSeed: (AppSeed) -> Unit,
    val onProfile: (RiderProfile) -> Unit,
    val onUnits: (UnitSystem) -> Unit,
    val onTts: (Boolean) -> Unit,
    val onMotionLockout: (Boolean) -> Unit,
    val onKeepScreenOn: (Boolean) -> Unit,
    val onRideOnLockScreen: (Boolean) -> Unit,
    val onBatterySaverDelay: (BatterySaverDelay) -> Unit,
    val onBatterySaverLayout: (BatterySaverLayout) -> Unit,
    val onDimMapMotion: (DimMapMotion) -> Unit,
    val onHaptics: (Boolean) -> Unit,
    val onMirrorHazards: (Boolean) -> Unit,
    val onWatchFreeRoamMap: (Boolean) -> Unit,
    val onDeveloperReplay: (Boolean) -> Unit,
    val onHudStyle: (WatchHudStyle) -> Unit,
    val onCamera3d: (Boolean) -> Unit,
    val onRequestLocationPermission: () -> Unit = {},
    val onRequestNotificationPermission: () -> Unit = {},
    val onOpenBatterySettings: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    sub: SettingsSub?,
    settings: RadrSettings,
    isDarkTheme: Boolean,
    account: AccountSummary,
    watchLink: WatchLinkStatus,
    diagnostics: SettingsDiagnostics,
    actions: SettingsActions,
    contentPadding: PaddingValues,
    accountContent: @Composable () -> Unit,
    offlineMapsContent: @Composable () -> Unit,
    basemapsContent: @Composable () -> Unit,
    studioContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    permissionState: PhonePermissionState = PhonePermissionState(),
) {
    // StudioScreen owns its own TopAppBar and LazyColumn so it mounts full-bleed without nested scroll.
    if (sub == SettingsSub.STUDIO) {
        studioContent()
        return
    }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(sub?.title ?: "Settings", fontWeight = FontWeight.SemiBold) },
            navigationIcon = {
                if (sub != null) {
                    IconButton(onClick = actions.onBack) { Icon(RadrIcons.Back, contentDescription = "Back") }
                }
            },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = contentPadding.calculateBottomPadding() + 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (sub) {
                null -> SettingsRoot(settings, isDarkTheme, account, watchLink, diagnostics, actions)
                SettingsSub.ACCOUNT -> accountContent()
                SettingsSub.OFFLINE_MAPS -> offlineMapsContent()
                SettingsSub.BASEMAPS -> basemapsContent()
                SettingsSub.NAV -> NavigationSettings(settings, actions)
                SettingsSub.WATCH -> WatchSettings(settings, watchLink, permissionState, actions)
                SettingsSub.DEVELOPER -> DeveloperSettings(settings, diagnostics, actions)
                SettingsSub.ATTRIBUTION -> AttributionScreen(settings)
                SettingsSub.STUDIO -> Unit
            }
        }
    }
}

@Composable
private fun SettingsRoot(
    settings: RadrSettings,
    isDarkTheme: Boolean,
    account: AccountSummary,
    watchLink: WatchLinkStatus,
    diagnostics: SettingsDiagnostics,
    actions: SettingsActions,
) {
    SurfaceGroup {
        RadrListItem(
            title = account.title,
            subtitle = account.subtitle,
            leading = { AvatarBadge(account.initials, size = 44) },
            onClick = { actions.onOpenSub(SettingsSub.ACCOUNT) },
            trailing = { SyncBadge(account.badge, account.tone) },
        )
        actions.onOpenPlans?.let { open ->
            GroupDivider()
            RadrListItem(
                title = "Radr Pro",
                subtitle = "Current plan - ${diagnostics.planName}",
                leadingIcon = RadrIcons.Star,
                onClick = open,
            )
        }
    }

    SectionHeading("Maps & Appearance")
    SurfaceGroup {
        RadrListItem(
            title = "Offline Maps",
            subtitle = when (diagnostics.regionCount) {
                0 -> "Nothing downloaded - using the online map"
                1 -> "1 region downloaded"
                else -> "${diagnostics.regionCount} regions downloaded, used together"
            },
            leadingIcon = RadrIcons.Download,
            onClick = { actions.onOpenSub(SettingsSub.OFFLINE_MAPS) },
        )
        GroupDivider()
        val basemapSubtitle = when (settings.basemap.sourceType) {
            BasemapSourceType.AUTOMATIC -> "Automatic: downloaded regions, then OpenFreeMap"
            BasemapSourceType.CUSTOM_PMTILES -> "Custom .pmtiles"
            BasemapSourceType.TILE_SERVER -> settings.basemap.tileServerLabel.ifBlank { "Custom Tile Server" }
        }
        RadrListItem(
            title = "Custom Basemaps",
            subtitle = "$basemapSubtitle | PMTiles & tile servers",
            leadingIcon = RadrIcons.Globe,
            onClick = { actions.onOpenSub(SettingsSub.BASEMAPS) },
        )
        GroupDivider()
        RadrListItem(
            title = "Theme Studio",
            subtitle = "Phone: ${diagnostics.phoneThemeLabel} | Watch: ${diagnostics.watchThemeLabel}",
            leadingIcon = RadrIcons.Palette,
            onClick = actions.onOpenStudio,
            trailing = if (diagnostics.showProBadgeForStudio) {
                { SyncBadge("PRO", SyncTone.QUEUED) }
            } else {
                null
            },
        )
        GroupDivider()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "App Theme",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = if (settings.themeMode == AppThemeMode.AUTO) {
                    "Follows system (${if (isDarkTheme) "Dark" else "Light"}) and syncs Atlas Day / Night"
                } else {
                    "Syncs Atlas Day / Night when on Atlas map theme"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                AppThemeMode.entries.forEachIndexed { index, mode ->
                    SegmentedButton(
                        selected = settings.themeMode == mode,
                        onClick = { actions.onThemeMode(mode) },
                        shape = SegmentedButtonDefaults.itemShape(index, AppThemeMode.entries.size),
                    ) {
                        Text(mode.title)
                    }
                }
            }
        }
        GroupDivider()
        RadrListItem(
            title = "Dynamic Seed Color",
            subtitle = "Adapts buttons, chips & navigation bar",
            trailing = {
                AppSeed.entries.forEach { seed ->
                    SwatchDot(
                        color = Color(seed.swatchHex),
                        size = 24,
                        selected = settings.seed == seed,
                        onClick = { actions.onSeed(seed) },
                        contentDescription = "${seed.title} seed",
                    )
                }
            },
        )
    }

    SectionHeading("Riding & Watch")
    SurfaceGroup {
        val units = if (settings.unitSystem == UnitSystem.IMPERIAL) "Imperial (mi)" else "Metric (km)"
        RadrListItem(
            title = "Navigation & Rider",
            subtitle = "${RadrFormat.profile(settings.riderProfile)} | $units | TTS ${if (settings.ttsEnabled) "On" else "Off"}",
            leadingIcon = RadrIcons.Navigation,
            onClick = { actions.onOpenSub(SettingsSub.NAV) },
        )
        GroupDivider()
        val freeRoamNote = if (settings.watchFreeRoamMap) "Free-Roam On" else "Nav Only"
        RadrListItem(
            title = "Watch Sidecar & HUD",
            subtitle = "${RadrFormat.hudStyle(settings.hudStyle)} | $freeRoamNote | ${watchLink.nodeName ?: if (watchLink.checked) "No watch" else "Checking..."}",
            leadingIcon = RadrIcons.Watch,
            onClick = { actions.onOpenSub(SettingsSub.WATCH) },
        )
    }

    SectionHeading("Tools & Advanced")
    SurfaceGroup {
        RadrListItem(
            title = "Developer Options",
            subtitle = "Route replay (${if (settings.developerReplayEnabled) "On" else "Off"}), GPX tools & Sidecar diagnostics",
            leadingIcon = RadrIcons.Code,
            onClick = { actions.onOpenSub(SettingsSub.DEVELOPER) },
        )
        GroupDivider()
        RadrListItem(
            title = "Rider Safety Notice",
            subtitle = "Review hands-free operating terms",
            leadingIcon = RadrIcons.Shield,
            onClick = actions.onShowSafetyNotice,
        )
        GroupDivider()
        RadrListItem(
            title = "Attribution & Privacy",
            subtitle = "OSM, Protomaps, MapLibre, Ferrostar & privacy",
            leadingIcon = RadrIcons.Info,
            onClick = { actions.onOpenSub(SettingsSub.ATTRIBUTION) },
        )
    }

    Image(
        painter = painterResource(R.drawable.ic_radr_apex),
        contentDescription = null,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).wrapContentWidth()
            .size(36.dp).background(colorResource(R.color.apex_background), CircleShape),
    )
    Text(
        text = "Radr v${BuildConfig.VERSION_NAME} | Sidecar Protocol v${SidecarConstants.PROTOCOL_VERSION}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
}

@Composable
private fun SelectionLabel(selected: Boolean, selectedText: String, idleText: String = "") {
    Text(
        text = if (selected) selectedText else idleText,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    RadrListItem(
        title = title,
        subtitle = subtitle,
        onClick = { onChange(!checked) },
        trailing = { Switch(checked = checked, onCheckedChange = onChange) },
    )
}

@Composable
private fun NavigationSettings(settings: RadrSettings, actions: SettingsActions) {
    SectionHeading("Routing Profile")
    SurfaceGroup {
        RadrListItem(
            title = "Motorcycle",
            subtitle = "Valhalla motorcycle costing, higher-speed haptic lead times",
            onClick = { actions.onProfile(RiderProfile.MOTORCYCLE) },
            trailing = { SelectionLabel(settings.riderProfile == RiderProfile.MOTORCYCLE, "Active") },
        )
        GroupDivider()
        RadrListItem(
            title = "Bicycle / E-Bike",
            subtitle = "Prefers bike lanes, avoids expressways, shorter haptic windows",
            onClick = { actions.onProfile(RiderProfile.BICYCLE) },
            trailing = { SelectionLabel(settings.riderProfile == RiderProfile.BICYCLE, "Active") },
        )
    }

    SectionHeading("Units, Audio & Safety")
    SurfaceGroup {
        RadrListItem(
            title = "Distance Units",
            subtitle = "Synced live to the watch via /radr/v1/settings",
            trailing = {
                FilterChip(selected = settings.unitSystem == UnitSystem.METRIC, onClick = { actions.onUnits(UnitSystem.METRIC) }, label = { Text("km") })
                FilterChip(selected = settings.unitSystem == UnitSystem.IMPERIAL, onClick = { actions.onUnits(UnitSystem.IMPERIAL) }, label = { Text("mi") })
            },
        )
        GroupDivider()
        SwitchRow("Helmet Voice TTS", "Transient audio ducking for Bluetooth helmet intercoms", settings.ttsEnabled, actions.onTts)
        GroupDivider()
        SwitchRow(
            "Lock Controls While Riding",
            "Lock search, places and map edits during navigation at 8 km/h or more; passengers can unlock for the ride",
            settings.motionLockout,
            actions.onMotionLockout,
        )
    }

    SectionHeading("Screen During Rides")
    SurfaceGroup {
        SwitchRow("Keep Screen On", "Stops the phone sleeping during a ride; uses more battery", settings.keepScreenOn, actions.onKeepScreenOn)
        GroupDivider()
        SwitchRow(
            "Show Ride on Lock Screen",
            "Anyone holding the phone can see your route or end the ride.",
            settings.rideOnLockScreen,
            actions.onRideOnLockScreen,
        )
        GroupDivider()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Battery Saver Ride View",
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Dims to pure black when idle during a ride and brightens before turns. Tap anywhere to return. Best on OLED screens.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "Auto-dim delay",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                BatterySaverDelay.entries.forEachIndexed { index, delay ->
                    SegmentedButton(
                        selected = settings.batterySaverDelay == delay,
                        onClick = { actions.onBatterySaverDelay(delay) },
                        shape = SegmentedButtonDefaults.itemShape(index, BatterySaverDelay.entries.size),
                    ) {
                        Text(delay.label, maxLines = 1)
                    }
                }
            }
            Text(
                text = "Dimmed layout",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                BatterySaverLayout.entries.forEachIndexed { index, layout ->
                    SegmentedButton(
                        selected = settings.batterySaverLayout == layout,
                        onClick = { actions.onBatterySaverLayout(layout) },
                        shape = SegmentedButtonDefaults.itemShape(index, BatterySaverLayout.entries.size),
                    ) {
                        Text(layout.shortLabel, maxLines = 1)
                    }
                }
            }
            Text(
                text = "Map movement between turns",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                DimMapMotion.entries.forEachIndexed { index, motion ->
                    SegmentedButton(
                        selected = settings.dimMapMotion == motion,
                        onClick = { actions.onDimMapMotion(motion) },
                        shape = SegmentedButtonDefaults.itemShape(index, DimMapMotion.entries.size),
                        icon = {},
                    ) {
                        Text(motion.label, maxLines = 1)
                    }
                }
            }
            Text(
                text = "Fewer updates use less battery. The map always moves smoothly near a turn.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun WatchSettings(
    settings: RadrSettings,
    watchLink: WatchLinkStatus,
    permissionState: PhonePermissionState,
    actions: SettingsActions,
) {
    SurfaceGroup {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = watchLink.nodeName ?: if (watchLink.checked) "No watch connected" else "Checking watch...",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = when {
                        watchLink.radrConfirmed -> "Connected via Wearable Data Layer v1 (bidirectional prefs)"
                        watchLink.connected -> "Paired; open Radr on the watch if the HUD stays idle"
                        else -> "Install Radr on a paired Wear OS watch and keep Bluetooth on"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (watchLink.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(onClick = actions.onRefreshWatch) { Text("Refresh") }
        }
    }

    SectionHeading("Watch Free-Roam Minimap")
    SurfaceGroup {
        SwitchRow(
            title = "Show Map Without Navigation",
            subtitle = "Streams live heading-up road minimap to the watch while idle (runs phone GPS service; uses extra battery)",
            checked = settings.watchFreeRoamMap,
            onChange = actions.onWatchFreeRoamMap,
        )
    }

    SectionHeading("Watch HUD Layout")
    val chase = settings.hudStyle != WatchHudStyle.TURN_ONLY
    SurfaceGroup {
        RadrListItem(
            title = "Chase Radar",
            subtitle = "Heading-up vector roads, glowing route ribbon, north pip",
            onClick = { actions.onHudStyle(if (settings.camera3d) WatchHudStyle.CHASE_RADAR_3D else WatchHudStyle.CHASE_RADAR_2D) },
            trailing = { SelectionLabel(chase, "Selected", "Use") },
        )
        GroupDivider()
        RadrListItem(
            title = "Minimal Turn-Only HUD",
            subtitle = "Oversized maneuver arrow and distance for maximum battery",
            onClick = { actions.onHudStyle(WatchHudStyle.TURN_ONLY) },
            trailing = { SelectionLabel(!chase, "Selected", "Use") },
        )
        GroupDivider()
        SwitchRow(
            title = "3D Chase Camera Pitch",
            subtitle = "Angled horizon perspective with 3D buildings on phone & watch",
            checked = settings.camera3d,
            onChange = actions.onCamera3d,
        )
    }

    SectionHeading("Wrist Guidance & Safety")
    SurfaceGroup {
        SwitchRow("Directional Wrist Haptics", "Speed-aware advance (~8 s) and imminent (~3 s) pulses", settings.hapticsEnabled, actions.onHaptics)
        GroupDivider()
        SwitchRow("Mirror Hazards on Radar", "Project hazard blips onto the watch corridor", settings.mirrorHazards, actions.onMirrorHazards)
    }

    SectionHeading("Permissions & Background")
    SurfaceGroup {
        RadrListItem(
            title = "Precise Location",
            subtitle = when {
                permissionState.fineLocationGranted -> "Granted"
                permissionState.coarseLocationGranted -> "Approximate only"
                else -> "Required"
            },
            onClick = actions.onRequestLocationPermission,
            trailing = { SelectionLabel(permissionState.fineLocationGranted, "OK", "Allow") },
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GroupDivider()
            RadrListItem(
                title = "Ride Notifications",
                subtitle = if (permissionState.notificationsGranted) "Granted" else "Off",
                onClick = actions.onRequestNotificationPermission,
                trailing = { SelectionLabel(permissionState.notificationsGranted, "OK", "Allow") },
            )
        }
        GroupDivider()
        RadrListItem(
            title = "Battery Optimization",
            subtitle = if (permissionState.ignoringBatteryOptimizations) "Unrestricted" else "Optimized - tap to allow background sync",
            onClick = actions.onOpenBatterySettings,
            trailing = { SelectionLabel(permissionState.ignoringBatteryOptimizations, "OK", "Open") },
        )
    }
}

@Composable
private fun DeveloperSettings(settings: RadrSettings, diagnostics: SettingsDiagnostics, actions: SettingsActions) {
    SectionHeading("Simulation & Testing")
    SurfaceGroup {
        SwitchRow(
            title = "Enable Route Replay",
            subtitle = "Show the simulated GPS Replay button on route preview sheets",
            checked = settings.developerReplayEnabled,
            onChange = actions.onDeveloperReplay,
        )
    }

    SectionHeading("Routes & Data Tools")
    SurfaceGroup {
        RadrListItem(
            title = "Import GPX Route File",
            subtitle = "Add GPX waypoints and track end points to Saved Places",
            leadingIcon = RadrIcons.Upload,
            onClick = actions.onImportGpx,
        )
    }

    SectionHeading("Sidecar Link Diagnostics")
    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatRow("Live ticks sent (this ride)", "${diagnostics.liveTicks} RPCs")
            StatRow("Durable snapshots", "${diagnostics.durableSnapshots} DataItems")
            StatRow("Cloud sync events", diagnostics.cloudEvents)
            StatRow("Downloaded regions", "${diagnostics.regionCount}")
            FilledTonalButton(onClick = actions.onForceResync, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text("Force Full Watch Resync")
            }
        }
    }
}

val ATTRIBUTION_LINES: List<Pair<String, String>> = listOf(
    "Map Data" to "(c) OpenStreetMap contributors (ODbL)",
    "Offline Basemap" to "Protomaps PMTiles basemap",
    "Online Basemap" to "OpenFreeMap (c) OpenMapTiles",
    "Map Renderer" to "MapLibre Native 13.8.0 (BSD-2-Clause)",
    "Map Font" to "Noto Sans glyphs (SIL Open Font License 1.1)",
    "Navigation Core" to "Ferrostar 0.61.0 (BSD-3-Clause)",
    "Routing & Search" to "Valhalla / Pelias (offline packs + optional online fallback)",
)

@Composable
private fun AttributionScreen(settings: RadrSettings) {
    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ATTRIBUTION_LINES.forEach { (label, value) ->
                Text("$label: $value", style = MaterialTheme.typography.bodyMedium)
            }
            if (settings.basemap.sourceType == BasemapSourceType.TILE_SERVER && settings.basemap.tileServerAttribution.isNotBlank()) {
                Text("Active Tile Server: ${settings.basemap.tileServerAttribution}", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Privacy Commitment", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            Text(
                "Zero third-party analytics or crash-reporting SDKs. Offline navigation and the watch sidecar run entirely on your devices without an account. Location is only used while the app is open or when a ride or Watch Free-Roam session is active in the foreground service; Radr never requests background location.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Outside your downloaded regions, map tiles load from OpenFreeMap. It can see your IP address and the map area on screen. Map tiles that lie fully inside a downloaded region are never requested.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
