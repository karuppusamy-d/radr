package com.radr.app.ui.explore

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.radr.app.R
import com.radr.app.data.settings.BasemapSourceType
import com.radr.app.data.settings.MapLayerPreset
import com.radr.app.data.settings.MapOverlay
import com.radr.app.data.settings.RadrSettings
import com.radr.app.data.settings.ThemeStudioState
import com.radr.app.data.settings.ThemeTarget
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.SyncBadge
import com.radr.app.ui.components.SyncTone
import com.radr.app.ui.studio.ThemeGrid
import com.radr.app.ui.studio.ThemeTile
import com.radr.app.ui.studio.WatchPresence
import com.radr.app.ui.studio.keyInUse
import com.radr.app.ui.studio.watchStatusRes
import com.radr.core.protocol.WatchHudStyle
import kotlinx.coroutines.flow.collectLatest

private val DETAILS: List<Triple<MapOverlay, Int, ImageVector>> = listOf(
    Triple(MapOverlay.POIS, R.string.map_layers_detail_pois, RadrIcons.Fuel),
    Triple(MapOverlay.LABELS, R.string.map_layers_detail_labels, RadrIcons.Names),
    Triple(MapOverlay.HAZARDS, R.string.map_layers_detail_hazards, RadrIcons.Hazard),
    Triple(MapOverlay.BIKE_LANES, R.string.map_layers_detail_bike_lanes, RadrIcons.Bicycle),
    Triple(MapOverlay.PMTILES_BOUNDS, R.string.map_layers_detail_offline_areas, RadrIcons.Frame),
)

// File-local mappers avoid symbol collisions with SettingsLabels in the shared i18n package.
@StringRes
private fun MapLayerPreset.localTitleRes(): Int = when (this) {
    MapLayerPreset.STEALTH_HUD -> R.string.map_layers_preset_stealth_hud
    MapLayerPreset.MOTO_TOURING -> R.string.map_layers_preset_moto_touring
    MapLayerPreset.URBAN_BIKE -> R.string.map_layers_preset_urban_bike
    MapLayerPreset.DAYLIGHT -> R.string.map_layers_preset_daylight
}

@StringRes
private fun BasemapSourceType.localTitleRes(): Int = when (this) {
    BasemapSourceType.AUTOMATIC -> R.string.map_layers_source_auto
    BasemapSourceType.CUSTOM_PMTILES -> R.string.map_layers_source_custom_pmtiles
    BasemapSourceType.TILE_SERVER -> R.string.map_layers_source_tile_server
}

data class MapLayerActions(
    val onSelectTheme: (ThemeTarget, String) -> Unit,
    val onToggleCamera: () -> Unit,
    val onToggleOverlay: (MapOverlay) -> Unit,
    val onApplyPreset: (MapLayerPreset) -> Unit,
    val onMirrorHazards: (Boolean) -> Unit,
    val onOpenBasemaps: () -> Unit,
    val onOpenStudio: () -> Unit,
)

// Tall enough to work in, and short enough to leave the map in view, because every tile changes it at once.
private val SHEET_HEIGHT = 540.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MapLayersSheet(
    settings: RadrSettings,
    studio: ThemeStudioState,
    watch: WatchPresence,
    showProBadgeForStudio: Boolean,
    actions: MapLayerActions,
    onDismiss: () -> Unit,
) {
    var showMore by rememberSaveable { mutableStateOf(false) }
    var allOf by rememberSaveable { mutableStateOf<ThemeTarget?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        scrimColor = Color.Transparent,
        dragHandle = null,
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = SHEET_HEIGHT).padding(top = 8.dp)) {
            val target = allOf
            if (target == null) {
                SheetTitle(stringResource(R.string.map_layers_title), onDismiss)
                LayerList(settings, studio, watch, showProBadgeForStudio, showMore, { showMore = !showMore }, { allOf = it }, actions)
            } else {
                BackHandler { allOf = null }
                SheetTitle(stringResource(if (target == ThemeTarget.PHONE) R.string.map_layers_phone_map else R.string.map_layers_watch_theme), onDismiss, onBack = { allOf = null })
                if (target == ThemeTarget.WATCH) {
                    Text(
                        stringResource(R.string.map_layers_watch_status_format, studio.activeTokens.label, stringResource(studio.watchStatusRes(watch))),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                ThemeGrid(
                    target,
                    studio,
                    settings.hudStyle,
                    selectedKey = studio.keyInUse(target, settings.mapBaseStyle),
                    inUseKey = studio.keyInUse(target, settings.mapBaseStyle),
                    onPick = { actions.onSelectTheme(target, it) },
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 12.dp + navigationBarHeight()),
                )
            }
        }
    }
}

@Composable
private fun navigationBarHeight() = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

@Composable
private fun SheetTitle(title: String, onDismiss: () -> Unit, onBack: (() -> Unit)? = null) {
    Row(Modifier.padding(start = if (onBack == null) 16.dp else 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(RadrIcons.Back, contentDescription = stringResource(R.string.map_layers_cd_back)) }
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).semantics { heading() })
        IconButton(onClick = onDismiss) { Icon(RadrIcons.Close, contentDescription = stringResource(R.string.map_layers_cd_close)) }
    }
}

@Composable
private fun LayerList(
    settings: RadrSettings,
    studio: ThemeStudioState,
    watch: WatchPresence,
    showProBadgeForStudio: Boolean,
    showMore: Boolean,
    onToggleMore: () -> Unit,
    onShowAll: (ThemeTarget) -> Unit,
    actions: MapLayerActions,
) {
    val scroll = rememberScrollState()
    // The extra settings open below the edge of the sheet, so the list moves up to show them.
    LaunchedEffect(showMore) {
        if (showMore) snapshotFlow { scroll.maxValue }.collectLatest { scroll.animateScrollTo(it) }
    }
    Column(Modifier.verticalScroll(scroll).padding(bottom = 12.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val inset = Modifier.padding(horizontal = 16.dp)
        SectionHeading(stringResource(R.string.map_layers_show_on_map), inset)
        val details: List<DetailTile> = listOf(DetailTile(stringResource(R.string.map_layers_detail_3d), RadrIcons.Cube, settings.camera3d, actions.onToggleCamera)) +
            DETAILS.map { (overlay, labelRes, icon) -> DetailTile(stringResource(labelRes), icon, overlay in settings.mapOverlays) { actions.onToggleOverlay(overlay) } }
        // Three in a row would break "Cycleways" in two once the text is large.
        details.chunked(if (LocalDensity.current.fontScale > 1.3f) 2 else 3).forEach { row ->
            Row(inset.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { row.forEach { DetailTileCard(it, Modifier.weight(1f)) } }
        }
        val phoneKey = studio.keyInUse(ThemeTarget.PHONE, settings.mapBaseStyle)
        val phoneLabel = if (phoneKey == null) stringResource(R.string.map_layers_preset_colors) else studio.phoneActiveTokens.label
        ThemeStrip(ThemeTarget.PHONE, stringResource(R.string.map_layers_phone_map), phoneLabel, studio, phoneKey, settings.hudStyle, actions, onShowAll)
        if (watch == WatchPresence.NEVER) {
            RadrListItem(stringResource(R.string.map_layers_watch_theme), subtitle = stringResource(R.string.map_layers_no_watch_subtitle), leadingIcon = RadrIcons.Watch, onClick = { onShowAll(ThemeTarget.WATCH) })
        } else {
            val status = if (watch == WatchPresence.AWAY) stringResource(studio.watchStatusRes(watch)) else studio.activeTokens.label
            ThemeStrip(ThemeTarget.WATCH, stringResource(R.string.map_layers_watch_theme), status, studio, studio.activeKey, settings.hudStyle, actions, onShowAll)
        }
        RadrListItem(
            title = stringResource(R.string.map_layers_more_settings),
            subtitle = stringResource(R.string.map_layers_more_settings_subtitle),
            leadingIcon = RadrIcons.Settings,
            onClick = onToggleMore,
            trailing = { Icon(if (showMore) RadrIcons.ChevronUp else RadrIcons.ChevronDown, contentDescription = stringResource(if (showMore) R.string.map_layers_cd_hide else R.string.map_layers_cd_show), modifier = Modifier.size(20.dp)) },
        )
        if (showMore) MoreMapSettings(settings, showProBadgeForStudio, actions)
    }
}

// Every theme in one row that scrolls sideways. One tap changes the phone or the watch straight away.
@Composable
private fun ThemeStrip(
    target: ThemeTarget,
    title: String,
    status: String,
    studio: ThemeStudioState,
    active: String?,
    hudStyle: WatchHudStyle,
    actions: MapLayerActions,
    onShowAll: (ThemeTarget) -> Unit,
) {
    val themes = studio.themesFor(target)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (themes.indexOfFirst { it.id == active } - 1).coerceAtLeast(0))
    // The theme can also change on the watch while this is open.
    LaunchedEffect(active) {
        val index = themes.indexOfFirst { it.id == active }
        if (index >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.animateScrollToItem((index - 1).coerceAtLeast(0))
    }
    Column {
        Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHeading(title, Modifier.alignByBaseline())
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).alignByBaseline().semantics { liveRegion = LiveRegionMode.Polite },
            )
            TextButton(onClick = { onShowAll(target) }, modifier = Modifier.alignByBaseline()) {
                Text(stringResource(R.string.map_layers_all_themes, themes.size), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        LazyRow(state = list, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.selectableGroup()) {
            items(themes, key = { it.id }) { theme ->
                val chosen = theme.id == active
                ThemeTile(target, theme, hudStyle, chosen, chosen, { actions.onSelectTheme(target, theme.id) }, Modifier.width(if (target == ThemeTarget.PHONE) 94.dp else 78.dp))
            }
        }
    }
}

@Composable
private fun MoreMapSettings(settings: RadrSettings, showProBadgeForStudio: Boolean, actions: MapLayerActions) {
    SectionHeading(stringResource(R.string.map_layers_quick_presets), Modifier.padding(horizontal = 16.dp))
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MapLayerPreset.entries.forEach { preset ->
            FilterChip(
                selected = settings.mapPreset == preset,
                onClick = { actions.onApplyPreset(preset) },
                label = { Text(stringResource(preset.localTitleRes()), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
    val source = when (settings.basemap.sourceType) {
        BasemapSourceType.AUTOMATIC -> stringResource(R.string.map_layers_source_auto_detail)
        BasemapSourceType.CUSTOM_PMTILES -> settings.basemap.customPmtilesPath.substringAfterLast('/').ifBlank { stringResource(R.string.map_layers_source_custom_pmtiles) }
        BasemapSourceType.TILE_SERVER -> settings.basemap.tileServerLabel.ifBlank { settings.basemap.tileServerUrl }
    }
    SwitchRow(stringResource(R.string.map_layers_3d_buildings), MapOverlay.BUILDINGS in settings.mapOverlays, { actions.onToggleOverlay(MapOverlay.BUILDINGS) }, subtitle = stringResource(R.string.map_layers_3d_buildings_subtitle))
    SwitchRow(stringResource(R.string.map_layers_watch_hazards), settings.mirrorHazards, actions.onMirrorHazards, subtitle = stringResource(R.string.map_layers_watch_hazards_subtitle))
    RadrListItem(
        stringResource(R.string.map_layers_map_source),
        subtitle = stringResource(R.string.map_layers_source_subtitle, stringResource(settings.basemap.sourceType.localTitleRes()), source),
        leadingIcon = RadrIcons.Globe,
        onClick = actions.onOpenBasemaps,
    )
    RadrListItem(
        stringResource(R.string.map_layers_theme_studio),
        subtitle = stringResource(R.string.map_layers_theme_studio_subtitle),
        leadingIcon = RadrIcons.Palette,
        onClick = actions.onOpenStudio,
        trailing = { if (showProBadgeForStudio) SyncBadge(stringResource(R.string.explore_badge_pro), SyncTone.QUEUED) },
    )
}

private class DetailTile(val label: String, val icon: ImageVector, val on: Boolean, val onToggle: () -> Unit)

@Composable
private fun DetailTileCard(tile: DetailTile, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.extraSmall
    // Colour alone would not tell every rider which tiles are on, so the border changes as well.
    Column(
        modifier = modifier
            .heightIn(min = 54.dp)
            .clip(shape)
            .background(if (tile.on) scheme.primaryContainer else scheme.surfaceContainerHighest)
            .border(if (tile.on) 2.dp else 0.dp, if (tile.on) scheme.primary else Color.Transparent, shape)
            .toggleable(value = tile.on, role = Role.Switch, onValueChange = { tile.onToggle() })
            .padding(vertical = 6.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        val ink = if (tile.on) scheme.onPrimaryContainer else scheme.onSurfaceVariant
        Icon(tile.icon, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        Text(
            tile.label,
            color = ink,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (tile.on) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
