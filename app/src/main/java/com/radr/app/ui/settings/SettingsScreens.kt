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
    NAV("Navigation & Rider"),
    WATCH("Watch Sidecar & Haptics"),
    EXTRAS("Extras, GPX & Diagnostics"),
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
    val activeRegionName: String?,
)

data class SettingsActions(
    val onOpenSub: (SettingsSub) -> Unit,
    val onBack: () -> Unit,
    val onOpenStudio: () -> Unit,
    val onOpenOfflineMaps: () -> Unit,
    val onImportGpx: () -> Unit,
    val onShowSafetyNotice: () -> Unit,
    val onForceResync: () -> Unit,
    val onRefreshWatch: () -> Unit,
    val onDarkTheme: (Boolean) -> Unit,
    val onSeed: (AppSeed) -> Unit,
    val onProfile: (RiderProfile) -> Unit,
    val onUnits: (UnitSystem) -> Unit,
    val onTts: (Boolean) -> Unit,
    val onMotionLockout: (Boolean) -> Unit,
    val onHaptics: (Boolean) -> Unit,
    val onMirrorHazards: (Boolean) -> Unit,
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
    account: AccountSummary,
    watchLink: WatchLinkStatus,
    diagnostics: SettingsDiagnostics,
    actions: SettingsActions,
    contentPadding: PaddingValues,
    accountContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    permissionState: PhonePermissionState = PhonePermissionState(),
) {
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
                null -> SettingsRoot(settings, account, watchLink, actions)
                SettingsSub.ACCOUNT -> accountContent()
                SettingsSub.NAV -> NavigationSettings(settings, actions)
                SettingsSub.WATCH -> WatchSettings(settings, watchLink, permissionState, actions)
                SettingsSub.EXTRAS -> ExtrasSettings(diagnostics, actions)
                SettingsSub.ATTRIBUTION -> AttributionScreen()
            }
        }
    }
}

@Composable
private fun SettingsRoot(settings: RadrSettings, account: AccountSummary, watchLink: WatchLinkStatus, actions: SettingsActions) {
    SurfaceGroup {
        RadrListItem(
            title = account.title,
            subtitle = account.subtitle,
            leading = { AvatarBadge(account.initials, size = 44) },
            onClick = { actions.onOpenSub(SettingsSub.ACCOUNT) },
            trailing = { SyncBadge(account.badge, account.tone) },
        )
    }

    SectionHeading("Riding & Hardware")
    SurfaceGroup {
        val units = if (settings.unitSystem == UnitSystem.IMPERIAL) "Imperial (mi)" else "Metric (km)"
        RadrListItem(
            title = "Navigation & Rider",
            subtitle = "${RadrFormat.profile(settings.riderProfile)} | $units | TTS ${if (settings.ttsEnabled) "On" else "Off"}",
            leadingIcon = RadrIcons.Navigation,
            onClick = { actions.onOpenSub(SettingsSub.NAV) },
        )
        GroupDivider()
        RadrListItem(
            title = "Watch Sidecar & Haptics",
            subtitle = "${RadrFormat.hudStyle(settings.hudStyle)} | ${watchLink.nodeName ?: if (watchLink.checked) "No watch connected" else "Checking watch..."}",
            leadingIcon = RadrIcons.Watch,
            onClick = { actions.onOpenSub(SettingsSub.WATCH) },
        )
        GroupDivider()
        RadrListItem(
            title = "Map Layers & Theme Studio",
            subtitle = "Per-layer colours, widths & custom presets",
            leadingIcon = RadrIcons.Layers,
            onClick = actions.onOpenStudio,
        )
    }

    SectionHeading("Material You Appearance")
    SurfaceGroup {
        RadrListItem(
            title = "App Theme",
            subtitle = "Material Design 3 tonal surfaces",
            trailing = {
                FilterChip(selected = settings.darkTheme, onClick = { actions.onDarkTheme(true) }, label = { Text("Dark") })
                FilterChip(selected = !settings.darkTheme, onClick = { actions.onDarkTheme(false) }, label = { Text("Light") })
            },
        )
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

    SectionHeading("Extras")
    SurfaceGroup {
        RadrListItem(
            title = "Extras, GPX & Diagnostics",
            subtitle = "GPX tools, Sidecar health, licences & safety",
            leadingIcon = RadrIcons.Activity,
            onClick = { actions.onOpenSub(SettingsSub.EXTRAS) },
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
        SwitchRow("Motion Search Lockout", "Disable keyboard address entry at speeds >= 8 km/h", settings.motionLockout, actions.onMotionLockout)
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
                        watchLink.radrConfirmed -> "Connected via Wearable Data Layer v1"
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
private fun ExtrasSettings(diagnostics: SettingsDiagnostics, actions: SettingsActions) {
    SectionHeading("Routes & Data Tools")
    SurfaceGroup {
        RadrListItem(
            title = "Import GPX Route File",
            subtitle = "Add GPX waypoints and track end points to Saved Pins",
            leadingIcon = RadrIcons.Upload,
            onClick = actions.onImportGpx,
        )
        GroupDivider()
        RadrListItem(
            title = "Offline PMTiles Storage",
            subtitle = "${diagnostics.regionCount} region${if (diagnostics.regionCount == 1) "" else "s"} installed (${diagnostics.activeRegionName ?: "none"})",
            leadingIcon = RadrIcons.Database,
            onClick = actions.onOpenOfflineMaps,
        )
    }

    SectionHeading("Sidecar Link Diagnostics")
    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatRow("Live ticks sent (this ride)", "${diagnostics.liveTicks} RPCs")
            StatRow("Durable snapshots", "${diagnostics.durableSnapshots} DataItems")
            StatRow("Cloud sync events", diagnostics.cloudEvents)
            FilledTonalButton(onClick = actions.onForceResync, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text("Force Full Watch Resync")
            }
        }
    }

    SectionHeading("Legal & Safety")
    SurfaceGroup {
        RadrListItem(title = "Rider Safety Notice", subtitle = "Review hands-free operating terms", leadingIcon = RadrIcons.Shield, onClick = actions.onShowSafetyNotice)
        GroupDivider()
        RadrListItem(
            title = "Map Attribution & Open Source",
            subtitle = "OSM, Protomaps, MapLibre, Ferrostar, Privacy",
            leadingIcon = RadrIcons.Info,
            onClick = { actions.onOpenSub(SettingsSub.ATTRIBUTION) },
        )
    }
}

val ATTRIBUTION_LINES: List<Pair<String, String>> = listOf(
    "Map Data" to "(c) OpenStreetMap contributors (ODbL)",
    "Basemap" to "Protomaps PMTiles basemap",
    "Map Renderer" to "MapLibre Native 13.8.0 (BSD-2-Clause)",
    "Map Font" to "Noto Sans glyphs (SIL Open Font License 1.1)",
    "Navigation Core" to "Ferrostar 0.61.0 (BSD-3-Clause)",
    "Routing & Search" to "Stadia Maps (Valhalla / Pelias)",
)

@Composable
private fun AttributionScreen() {
    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ATTRIBUTION_LINES.forEach { (label, value) ->
                Text("$label: $value", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Privacy Commitment", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
            Text(
                "Zero third-party analytics or crash-reporting SDKs. Offline navigation and the watch sidecar run entirely on your devices without an account. Location is only used while a ride is active in the foreground service; Radr never requests background location.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
