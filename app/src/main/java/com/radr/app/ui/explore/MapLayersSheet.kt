package com.radr.app.ui.explore

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import com.radr.app.ui.studio.watchStatus
import com.radr.core.protocol.WatchHudStyle
import kotlinx.coroutines.flow.collectLatest

private val DETAILS: List<Triple<MapOverlay, String, ImageVector>> = listOf(
    Triple(MapOverlay.POIS, "Rider stops", RadrIcons.Fuel),
    Triple(MapOverlay.LABELS, "Names", RadrIcons.Names),
    Triple(MapOverlay.HAZARDS, "Hazards", RadrIcons.Hazard),
    Triple(MapOverlay.BIKE_LANES, "Cycleways", RadrIcons.Bicycle),
    Triple(MapOverlay.PMTILES_BOUNDS, "Offline areas", RadrIcons.Frame),
)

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
                SheetTitle("Map layers", onDismiss)
                LayerList(settings, studio, watch, showProBadgeForStudio, showMore, { showMore = !showMore }, { allOf = it }, actions)
            } else {
                BackHandler { allOf = null }
                SheetTitle(if (target == ThemeTarget.PHONE) "Phone map" else "Watch theme", onDismiss, onBack = { allOf = null })
                if (target == ThemeTarget.WATCH) {
                    Text(
                        "${studio.activeTokens.label}. ${studio.watchStatus(watch)}.",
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
        if (onBack != null) IconButton(onClick = onBack) { Icon(RadrIcons.Back, contentDescription = "Back to map layers") }
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).semantics { heading() })
        IconButton(onClick = onDismiss) { Icon(RadrIcons.Close, contentDescription = "Close map layers") }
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
        SectionHeading("Show on map", inset)
        val details: List<DetailTile> = listOf(DetailTile("3D view", RadrIcons.Cube, settings.camera3d, actions.onToggleCamera)) +
            DETAILS.map { (overlay, label, icon) -> DetailTile(label, icon, overlay in settings.mapOverlays) { actions.onToggleOverlay(overlay) } }
        // Three in a row would break "Cycleways" in two once the text is large.
        details.chunked(if (LocalDensity.current.fontScale > 1.3f) 2 else 3).forEach { row ->
            Row(inset.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { row.forEach { DetailTileCard(it, Modifier.weight(1f)) } }
        }
        val phoneKey = studio.keyInUse(ThemeTarget.PHONE, settings.mapBaseStyle)
        ThemeStrip(ThemeTarget.PHONE, "Phone map", if (phoneKey == null) "Colours from a quick preset" else studio.phoneActiveTokens.label, studio, phoneKey, settings.hudStyle, actions, onShowAll)
        if (watch == WatchPresence.NEVER) {
            RadrListItem("Watch theme", subtitle = "No watch connected yet. Choose one for later.", leadingIcon = RadrIcons.Watch, onClick = { onShowAll(ThemeTarget.WATCH) })
        } else {
            val status = if (watch == WatchPresence.AWAY) studio.watchStatus(watch) else studio.activeTokens.label
            ThemeStrip(ThemeTarget.WATCH, "Watch theme", status, studio, studio.activeKey, settings.hudStyle, actions, onShowAll)
        }
        RadrListItem(
            title = "More map settings",
            subtitle = "Map source, presets, watch hazards",
            leadingIcon = RadrIcons.Settings,
            onClick = onToggleMore,
            trailing = { Icon(if (showMore) RadrIcons.ChevronUp else RadrIcons.ChevronDown, contentDescription = if (showMore) "Hide" else "Show", modifier = Modifier.size(20.dp)) },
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
            TextButton(onClick = { onShowAll(target) }, modifier = Modifier.alignByBaseline()) { Text("All ${themes.size}") }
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
    SectionHeading("Quick presets", Modifier.padding(horizontal = 16.dp))
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MapLayerPreset.entries.forEach { preset ->
            FilterChip(selected = settings.mapPreset == preset, onClick = { actions.onApplyPreset(preset) }, label = { Text(preset.title) })
        }
    }
    val source = when (settings.basemap.sourceType) {
        BasemapSourceType.AUTOMATIC -> "downloaded regions, then OpenFreeMap"
        BasemapSourceType.CUSTOM_PMTILES -> settings.basemap.customPmtilesPath.substringAfterLast('/').ifBlank { "Custom .pmtiles" }
        BasemapSourceType.TILE_SERVER -> settings.basemap.tileServerLabel.ifBlank { settings.basemap.tileServerUrl }
    }
    SwitchRow("3D buildings", MapOverlay.BUILDINGS in settings.mapOverlays, { actions.onToggleOverlay(MapOverlay.BUILDINGS) }, subtitle = "Raised in the 3D view")
    SwitchRow("Hazards on the watch", settings.mirrorHazards, actions.onMirrorHazards, subtitle = "Shows them on the watch radar too")
    RadrListItem("Map source", subtitle = "${settings.basemap.sourceType.title}: $source", leadingIcon = RadrIcons.Globe, onClick = actions.onOpenBasemaps)
    RadrListItem(
        "Theme Studio",
        subtitle = "Compare themes and make your own",
        leadingIcon = RadrIcons.Palette,
        onClick = actions.onOpenStudio,
        trailing = { if (showProBadgeForStudio) SyncBadge("PRO", SyncTone.QUEUED) },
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
