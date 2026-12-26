package com.radr.app.ui.settings

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import com.radr.app.i18n.AppLanguage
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
import com.radr.app.ui.i18n.labelRes
import com.radr.app.ui.i18n.shortLabelRes
import com.radr.app.ui.i18n.titleRes
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SidecarConstants
import com.radr.core.protocol.UnitSystem
import com.radr.core.protocol.WatchHudStyle

enum class SettingsSub(@StringRes val titleRes: Int) {
    ACCOUNT(R.string.settings_sub_account),
    OFFLINE_MAPS(R.string.settings_sub_offline_maps),
    BASEMAPS(R.string.settings_sub_basemaps),
    STUDIO(R.string.settings_sub_studio),
    NAV(R.string.settings_sub_nav),
    WATCH(R.string.settings_sub_watch),
    DEVELOPER(R.string.settings_sub_developer),
    ATTRIBUTION(R.string.settings_sub_attribution),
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
    val onLanguage: (AppLanguage) -> Unit = {},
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
    currentLanguage: AppLanguage = AppLanguage.SYSTEM,
) {
    // StudioScreen owns its own TopAppBar and LazyColumn so it mounts full-bleed without nested scroll.
    if (sub == SettingsSub.STUDIO) {
        studioContent()
        return
    }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(sub?.titleRes ?: R.string.settings_title), fontWeight = FontWeight.SemiBold) },
            navigationIcon = {
                if (sub != null) {
                    IconButton(onClick = actions.onBack) {
                        Icon(RadrIcons.Back, contentDescription = stringResource(R.string.common_back))
                    }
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
                null -> SettingsRoot(settings, isDarkTheme, account, watchLink, diagnostics, currentLanguage, actions)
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
    currentLanguage: AppLanguage,
    actions: SettingsActions,
) {
    val context = LocalContext.current
    var showLanguageDialog by rememberSaveable { mutableStateOf(false) }

    // Translated labels can exceed two lines when badges and icons share a compact screen.
    val settingsTextLines = 5
    SurfaceGroup {
        RadrListItem(
            maxTextLines = settingsTextLines,
            title = account.title,
            subtitle = account.subtitle,
            leading = { AvatarBadge(account.initials, size = 44) },
            onClick = { actions.onOpenSub(SettingsSub.ACCOUNT) },
            trailing = { SyncBadge(account.badge, account.tone) },
        )
        actions.onOpenPlans?.let { open ->
            GroupDivider()
            RadrListItem(
                maxTextLines = settingsTextLines,
                title = stringResource(R.string.brand_radr_pro),
                subtitle = stringResource(R.string.settings_current_plan, diagnostics.planName),
                leadingIcon = RadrIcons.Star,
                onClick = open,
            )
        }
    }

    SectionHeading(stringResource(R.string.settings_section_maps_appearance))
    SurfaceGroup {
        RadrListItem(
            maxTextLines = settingsTextLines,
            title = stringResource(R.string.settings_sub_offline_maps),
            subtitle = if (diagnostics.regionCount == 0) {
                stringResource(R.string.settings_offline_maps_none)
            } else {
                pluralStringResource(R.plurals.settings_offline_maps_count, diagnostics.regionCount, diagnostics.regionCount)
            },
            leadingIcon = RadrIcons.Download,
            onClick = { actions.onOpenSub(SettingsSub.OFFLINE_MAPS) },
        )
        GroupDivider()
        val basemapSubtitle = when (settings.basemap.sourceType) {
            BasemapSourceType.AUTOMATIC -> stringResource(R.string.settings_basemap_auto_subtitle)
            BasemapSourceType.CUSTOM_PMTILES -> stringResource(R.string.settings_basemap_custom_pmtiles_subtitle)
            BasemapSourceType.TILE_SERVER -> settings.basemap.tileServerLabel.ifBlank {
                stringResource(R.string.settings_basemap_tile_server_fallback)
            }
        }
        RadrListItem(
            maxTextLines = settingsTextLines,
            title = stringResource(R.string.settings_sub_basemaps),
            subtitle = stringResource(R.string.settings_basemap_row_subtitle, basemapSubtitle),
            leadingIcon = RadrIcons.Globe,
            onClick = { actions.onOpenSub(SettingsSub.BASEMAPS) },
        )
        GroupDivider()
        RadrListItem(
            maxTextLines = settingsTextLines,
            title = stringResource(R.string.settings_sub_studio),
            subtitle = stringResource(R.string.settings_theme_studio_subtitle, diagnostics.phoneThemeLabel, diagnostics.watchThemeLabel),
            leadingIcon = RadrIcons.Palette,
            onClick = actions.onOpenStudio,
            trailing = if (diagnostics.showProBadgeForStudio) {
                { SyncBadge(stringResource(R.string.badge_pro), SyncTone.QUEUED) }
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
                text = stringResource(R.string.settings_app_theme_title),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = if (settings.themeMode == AppThemeMode.AUTO) {
                    val modeLabel = stringResource(if (isDarkTheme) R.string.app_theme_mode_dark else R.string.app_theme_mode_light)
                    stringResource(R.string.settings_app_theme_auto_subtitle, modeLabel)
                } else {
                    stringResource(R.string.settings_app_theme_manual_subtitle)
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
                        Text(stringResource(mode.titleRes()), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        GroupDivider()
        RadrListItem(
            maxTextLines = settingsTextLines,
            title = stringResource(R.string.settings_seed_color_title),
            subtitle = stringResource(R.string.settings_seed_color_subtitle),
            trailing = {
                AppSeed.entries.forEach { seed ->
                    SwatchDot(
                        color = Color(seed.swatchHex),
                        size = 24,
                        selected = settings.seed == seed,
                        onClick = { actions.onSeed(seed) },
                        contentDescription = stringResource(R.string.settings_seed_color_cd, stringResource(seed.titleRes())),
                    )
                }
            },
        )
        GroupDivider()
        RadrListItem(
            maxTextLines = settingsTextLines,
            title = stringResource(R.string.settings_language_title),
            subtitle = currentLanguage.displayLabel(context),
            leadingIcon = RadrIcons.Globe,
            onClick = { showLanguageDialog = true },
        )
    }

    SectionHeading(stringResource(R.string.settings_section_riding_watch))
    SurfaceGroup {
        val units = stringResource(if (settings.unitSystem == UnitSystem.IMPERIAL) R.string.settings_units_imperial else R.string.settings_units_metric)
        val ttsState = stringResource(if (settings.ttsEnabled) R.string.common_on else R.string.common_off)
        RadrListItem(
            maxTextLines = settingsTextLines,
            title = stringResource(R.string.settings_sub_nav),
            subtitle = stringResource(R.string.settings_nav_subtitle, RadrFormat.profile(context, settings.riderProfile), units, ttsState),
            leadingIcon = RadrIcons.Navigation,
            onClick = { actions.onOpenSub(SettingsSub.NAV) },
        )
        GroupDivider()
        val freeRoamNote = stringResource(if (settings.watchFreeRoamMap) R.string.settings_free_roam_on else R.string.settings_free_roam_off)
        val watchName = watchLink.nodeName ?: stringResource(if (watchLink.checked) R.string.settings_watch_none else R.string.settings_watch_checking)
        RadrListItem(
            maxTextLines = settingsTextLines,
            title = stringResource(R.string.settings_sub_watch),
            subtitle = stringResource(R.string.settings_watch_subtitle, RadrFormat.hudStyle(context, settings.hudStyle), freeRoamNote, watchName),
            leadingIcon = RadrIcons.Watch,
            onClick = { actions.onOpenSub(SettingsSub.WATCH) },
        )
    }

    SectionHeading(stringResource(R.string.settings_section_tools_advanced))
    SurfaceGroup {
        val replayState = stringResource(if (settings.developerReplayEnabled) R.string.common_on else R.string.common_off)
        RadrListItem(
            maxTextLines = settingsTextLines,
            title = stringResource(R.string.settings_sub_developer),
            subtitle = stringResource(R.string.settings_developer_subtitle, replayState),
            leadingIcon = RadrIcons.Code,
            onClick = { actions.onOpenSub(SettingsSub.DEVELOPER) },
        )
        GroupDivider()
        RadrListItem(
            maxTextLines = settingsTextLines,
            title = stringResource(R.string.settings_safety_notice_title),
            subtitle = stringResource(R.string.settings_safety_notice_subtitle),
            leadingIcon = RadrIcons.Shield,
            onClick = actions.onShowSafetyNotice,
        )
        GroupDivider()
        RadrListItem(
            maxTextLines = settingsTextLines,
            title = stringResource(R.string.settings_sub_attribution),
            subtitle = stringResource(R.string.settings_attribution_subtitle),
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
        text = stringResource(R.string.settings_footer_version, BuildConfig.VERSION_NAME, SidecarConstants.PROTOCOL_VERSION),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )

    if (showLanguageDialog) {
        LanguagePickerDialog(
            currentLanguage = currentLanguage,
            onSelect = { selected ->
                showLanguageDialog = false
                actions.onLanguage(selected)
            },
            onDismiss = { showLanguageDialog = false },
        )
    }
}

@Composable
private fun LanguagePickerDialog(
    currentLanguage: AppLanguage,
    onSelect: (AppLanguage) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_language_dialog_title)) },
        text = {
            Column(
                modifier = Modifier
                    .selectableGroup()
                    .verticalScroll(rememberScrollState()),
            ) {
                AppLanguage.entries.forEach { language ->
                    val selected = language == currentLanguage
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(language) })
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Text(
                            text = language.displayLabel(context),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
        confirmButton = {},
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
    val activeLabel = stringResource(R.string.settings_selection_active)
    SectionHeading(stringResource(R.string.settings_nav_section_profile))
    SurfaceGroup {
        RadrListItem(
            title = stringResource(R.string.settings_profile_motorcycle_title),
            subtitle = stringResource(R.string.settings_profile_motorcycle_subtitle),
            onClick = { actions.onProfile(RiderProfile.MOTORCYCLE) },
            trailing = { SelectionLabel(settings.riderProfile == RiderProfile.MOTORCYCLE, activeLabel) },
        )
        GroupDivider()
        RadrListItem(
            title = stringResource(R.string.settings_profile_bicycle_title),
            subtitle = stringResource(R.string.settings_profile_bicycle_subtitle),
            onClick = { actions.onProfile(RiderProfile.BICYCLE) },
            trailing = { SelectionLabel(settings.riderProfile == RiderProfile.BICYCLE, activeLabel) },
        )
    }

    SectionHeading(stringResource(R.string.settings_nav_section_units_audio))
    SurfaceGroup {
        RadrListItem(
            title = stringResource(R.string.settings_distance_units_title),
            subtitle = stringResource(R.string.settings_distance_units_subtitle),
            trailing = {
                FilterChip(
                    selected = settings.unitSystem == UnitSystem.METRIC,
                    onClick = { actions.onUnits(UnitSystem.METRIC) },
                    label = { Text(stringResource(R.string.unit_km)) },
                )
                FilterChip(
                    selected = settings.unitSystem == UnitSystem.IMPERIAL,
                    onClick = { actions.onUnits(UnitSystem.IMPERIAL) },
                    label = { Text(stringResource(R.string.unit_mi)) },
                )
            },
        )
        GroupDivider()
        SwitchRow(
            stringResource(R.string.settings_tts_title),
            stringResource(R.string.settings_tts_subtitle),
            settings.ttsEnabled,
            actions.onTts,
        )
        GroupDivider()
        SwitchRow(
            stringResource(R.string.settings_motion_lockout_title),
            stringResource(R.string.settings_motion_lockout_subtitle),
            settings.motionLockout,
            actions.onMotionLockout,
        )
    }

    SectionHeading(stringResource(R.string.settings_nav_section_screen))
    SurfaceGroup {
        SwitchRow(
            stringResource(R.string.settings_keep_screen_on_title),
            stringResource(R.string.settings_keep_screen_on_subtitle),
            settings.keepScreenOn,
            actions.onKeepScreenOn,
        )
        GroupDivider()
        SwitchRow(
            stringResource(R.string.settings_ride_lock_screen_title),
            stringResource(R.string.settings_ride_lock_screen_subtitle),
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
                text = stringResource(R.string.settings_battery_saver_title),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = stringResource(R.string.settings_battery_saver_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.settings_battery_saver_delay_label),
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
                        Text(stringResource(delay.labelRes()), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Text(
                text = stringResource(R.string.settings_battery_saver_layout_label),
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
                        Text(stringResource(layout.shortLabelRes()), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Text(
                text = stringResource(R.string.settings_dim_map_motion_label),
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
                        Text(stringResource(motion.labelRes()), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Text(
                text = stringResource(R.string.settings_dim_map_motion_note),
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
                    text = watchLink.nodeName ?: stringResource(
                        if (watchLink.checked) R.string.settings_watch_disconnected else R.string.settings_watch_checking_long,
                    ),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(
                        when {
                            watchLink.radrConfirmed -> R.string.settings_watch_status_confirmed
                            watchLink.connected -> R.string.settings_watch_status_paired
                            else -> R.string.settings_watch_status_install
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (watchLink.connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(onClick = actions.onRefreshWatch) { Text(stringResource(R.string.common_refresh)) }
        }
    }

    SectionHeading(stringResource(R.string.settings_watch_section_free_roam))
    SurfaceGroup {
        SwitchRow(
            title = stringResource(R.string.settings_watch_free_roam_title),
            subtitle = stringResource(R.string.settings_watch_free_roam_subtitle),
            checked = settings.watchFreeRoamMap,
            onChange = actions.onWatchFreeRoamMap,
        )
    }

    SectionHeading(stringResource(R.string.settings_watch_section_hud_layout))
    val chase = settings.hudStyle != WatchHudStyle.TURN_ONLY
    val selectedLabel = stringResource(R.string.settings_selection_selected)
    val useLabel = stringResource(R.string.settings_selection_use)
    SurfaceGroup {
        RadrListItem(
            title = stringResource(R.string.settings_watch_chase_title),
            subtitle = stringResource(R.string.settings_watch_chase_subtitle),
            onClick = { actions.onHudStyle(if (settings.camera3d) WatchHudStyle.CHASE_RADAR_3D else WatchHudStyle.CHASE_RADAR_2D) },
            trailing = { SelectionLabel(chase, selectedLabel, useLabel) },
        )
        GroupDivider()
        RadrListItem(
            title = stringResource(R.string.settings_watch_turn_only_title),
            subtitle = stringResource(R.string.settings_watch_turn_only_subtitle),
            onClick = { actions.onHudStyle(WatchHudStyle.TURN_ONLY) },
            trailing = { SelectionLabel(!chase, selectedLabel, useLabel) },
        )
        GroupDivider()
        SwitchRow(
            title = stringResource(R.string.settings_watch_camera_3d_title),
            subtitle = stringResource(R.string.settings_watch_camera_3d_subtitle),
            checked = settings.camera3d,
            onChange = actions.onCamera3d,
        )
    }

    SectionHeading(stringResource(R.string.settings_watch_section_guidance))
    SurfaceGroup {
        SwitchRow(
            stringResource(R.string.settings_watch_haptics_title),
            stringResource(R.string.settings_watch_haptics_subtitle),
            settings.hapticsEnabled,
            actions.onHaptics,
        )
        GroupDivider()
        SwitchRow(
            stringResource(R.string.settings_watch_mirror_hazards_title),
            stringResource(R.string.settings_watch_mirror_hazards_subtitle),
            settings.mirrorHazards,
            actions.onMirrorHazards,
        )
    }

    SectionHeading(stringResource(R.string.settings_watch_section_permissions))
    val okLabel = stringResource(R.string.common_ok)
    val allowLabel = stringResource(R.string.settings_perm_allow)
    SurfaceGroup {
        RadrListItem(
            title = stringResource(R.string.settings_perm_location_title),
            subtitle = stringResource(
                when {
                    permissionState.fineLocationGranted -> R.string.settings_perm_granted
                    permissionState.coarseLocationGranted -> R.string.settings_perm_location_coarse
                    else -> R.string.settings_perm_location_required
                },
            ),
            onClick = actions.onRequestLocationPermission,
            trailing = { SelectionLabel(permissionState.fineLocationGranted, okLabel, allowLabel) },
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            GroupDivider()
            RadrListItem(
                title = stringResource(R.string.settings_perm_notifications_title),
                subtitle = stringResource(if (permissionState.notificationsGranted) R.string.settings_perm_granted else R.string.common_off),
                onClick = actions.onRequestNotificationPermission,
                trailing = { SelectionLabel(permissionState.notificationsGranted, okLabel, allowLabel) },
            )
        }
        GroupDivider()
        RadrListItem(
            title = stringResource(R.string.settings_perm_battery_title),
            subtitle = stringResource(
                if (permissionState.ignoringBatteryOptimizations) {
                    R.string.settings_perm_battery_unrestricted
                } else {
                    R.string.settings_perm_battery_optimized
                },
            ),
            onClick = actions.onOpenBatterySettings,
            trailing = {
                SelectionLabel(
                    permissionState.ignoringBatteryOptimizations,
                    okLabel,
                    stringResource(R.string.common_open),
                )
            },
        )
    }
}

@Composable
private fun DeveloperSettings(settings: RadrSettings, diagnostics: SettingsDiagnostics, actions: SettingsActions) {
    SectionHeading(stringResource(R.string.settings_dev_section_sim))
    SurfaceGroup {
        SwitchRow(
            title = stringResource(R.string.settings_dev_replay_title),
            subtitle = stringResource(R.string.settings_dev_replay_subtitle),
            checked = settings.developerReplayEnabled,
            onChange = actions.onDeveloperReplay,
        )
    }

    SectionHeading(stringResource(R.string.settings_dev_section_tools))
    SurfaceGroup {
        RadrListItem(
            title = stringResource(R.string.settings_dev_import_gpx_title),
            subtitle = stringResource(R.string.settings_dev_import_gpx_subtitle),
            leadingIcon = RadrIcons.Upload,
            onClick = actions.onImportGpx,
        )
    }

    SectionHeading(stringResource(R.string.settings_dev_section_diagnostics))
    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatRow(
                stringResource(R.string.settings_dev_stat_live_ticks),
                stringResource(R.string.settings_dev_stat_live_ticks_value, diagnostics.liveTicks),
            )
            StatRow(
                stringResource(R.string.settings_dev_stat_snapshots),
                stringResource(R.string.settings_dev_stat_snapshots_value, diagnostics.durableSnapshots),
            )
            StatRow(stringResource(R.string.settings_dev_stat_cloud_events), diagnostics.cloudEvents)
            StatRow(stringResource(R.string.settings_dev_stat_regions), diagnostics.regionCount.toString())
            FilledTonalButton(onClick = actions.onForceResync, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(stringResource(R.string.settings_dev_force_resync))
            }
        }
    }
}

private val ATTRIBUTION_ROWS: List<Pair<Int, Int>> = listOf(
    R.string.attribution_label_map_data to R.string.attribution_value_map_data,
    R.string.attribution_label_offline_basemap to R.string.attribution_value_offline_basemap,
    R.string.attribution_label_online_basemap to R.string.attribution_value_online_basemap,
    R.string.attribution_label_map_renderer to R.string.attribution_value_map_renderer,
    R.string.attribution_label_map_font to R.string.attribution_value_map_font,
    R.string.attribution_label_nav_core to R.string.attribution_value_nav_core,
    R.string.attribution_label_routing_search to R.string.attribution_value_routing_search,
)

@Composable
private fun AttributionScreen(settings: RadrSettings) {
    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ATTRIBUTION_ROWS.forEach { (labelRes, valueRes) ->
                Text(
                    stringResource(R.string.attribution_line_format, stringResource(labelRes), stringResource(valueRes)),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (settings.basemap.sourceType == BasemapSourceType.TILE_SERVER && settings.basemap.tileServerAttribution.isNotBlank()) {
                Text(
                    stringResource(R.string.attribution_active_tile_server, settings.basemap.tileServerAttribution),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(R.string.attribution_privacy_title),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                stringResource(R.string.attribution_privacy_body_1),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.attribution_privacy_body_2),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
