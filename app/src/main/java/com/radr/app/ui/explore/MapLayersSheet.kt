package com.radr.app.ui.explore

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.radr.app.data.settings.BasemapSourceType
import com.radr.app.data.settings.MapLayerPreset
import com.radr.app.data.settings.MapOverlay
import com.radr.app.data.settings.RadrSettings
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.SyncBadge
import com.radr.app.ui.components.SyncTone
import com.radr.app.ui.studio.hexColor
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.ThemeTokens

private val MAIN_STYLES = listOf(ThemeId.ATLAS_DAY to "Day", ThemeId.ATLAS_NIGHT to "Night", ThemeId.DUSK_SLATE to "Dusk", ThemeId.PHOSPHOR to "Phosphor")
private val MORE_STYLES = listOf(ThemeId.WIREFRAME, ThemeId.WET_ASPHALT)

private val DETAILS: List<Triple<MapOverlay, String, ImageVector>> = listOf(
    Triple(MapOverlay.POIS, "Rider stops", RadrIcons.Fuel),
    Triple(MapOverlay.LABELS, "Names", RadrIcons.Names),
    Triple(MapOverlay.HAZARDS, "Hazards", RadrIcons.Hazard),
    Triple(MapOverlay.BIKE_LANES, "Cycleways", RadrIcons.Bicycle),
    Triple(MapOverlay.PMTILES_BOUNDS, "Offline areas", RadrIcons.Frame),
)

data class MapLayerActions(
    val onSelectTheme: (String) -> Unit,
    val onToggleCamera: () -> Unit,
    val onToggleOverlay: (MapOverlay) -> Unit,
    val onApplyPreset: (MapLayerPreset) -> Unit,
    val onMirrorHazards: (Boolean) -> Unit,
    val onOpenBasemaps: () -> Unit,
    val onOpenStudio: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MapLayersSheet(settings: RadrSettings, themeKey: String, showProBadgeForStudio: Boolean, actions: MapLayerActions, onDismiss: () -> Unit) {
    var showMore by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        // The map stays clear behind the sheet, because every tile changes it at once.
        scrimColor = Color.Transparent,
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 12.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Map layers", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).semantics { heading() })
                IconButton(onClick = onDismiss) { Icon(RadrIcons.Close, contentDescription = "Close map layers") }
            }
            SectionHeading("Map style")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().selectableGroup()) {
                MAIN_STYLES.forEach { (id, label) ->
                    val theme = ThemeCatalog.forThemeId(id)
                    StyleTile(theme, label, themeKey == theme.id, { actions.onSelectTheme(theme.id) }, Modifier.weight(1f))
                }
            }
            SectionHeading("Show on map")
            val details: List<DetailTile> = listOf(DetailTile("3D view", RadrIcons.Cube, settings.camera3d, actions.onToggleCamera)) +
                DETAILS.map { (overlay, label, icon) -> DetailTile(label, icon, overlay in settings.mapOverlays) { actions.onToggleOverlay(overlay) } }
            details.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) { row.forEach { DetailTileCard(it, Modifier.weight(1f)) } }
            }
            RadrListItem(
                title = "More map settings",
                subtitle = "Map source, themes, watch hazards",
                leadingIcon = RadrIcons.Settings,
                onClick = { showMore = !showMore },
                trailing = { Icon(if (showMore) RadrIcons.ChevronUp else RadrIcons.ChevronDown, contentDescription = if (showMore) "Hide" else "Show", modifier = Modifier.size(20.dp)) },
            )
            if (showMore) MoreMapSettings(settings, themeKey, showProBadgeForStudio, actions)
        }
    }
}

@Composable
private fun MoreMapSettings(settings: RadrSettings, themeKey: String, showProBadgeForStudio: Boolean, actions: MapLayerActions) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
        MORE_STYLES.forEach { id ->
            val theme = ThemeCatalog.forThemeId(id)
            StyleTile(theme, theme.label, themeKey == theme.id, { actions.onSelectTheme(theme.id) }, Modifier.width(96.dp))
        }
    }
    SectionHeading("Quick presets")
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
        subtitle = "Change every colour on the map",
        leadingIcon = RadrIcons.Palette,
        onClick = actions.onOpenStudio,
        trailing = { if (showProBadgeForStudio) SyncBadge("PRO", SyncTone.QUEUED) },
    )
}

private class DetailTile(val label: String, val icon: ImageVector, val on: Boolean, val onToggle: () -> Unit)

@Composable
private fun DetailTileCard(tile: DetailTile, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier.clip(shape).toggleable(value = tile.on, role = Role.Switch, onValueChange = { tile.onToggle() }).padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Colour alone would not tell every rider which tiles are on, so the border changes as well.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .background(if (tile.on) scheme.primaryContainer else scheme.surfaceContainerHighest, shape)
                .border(if (tile.on) 2.dp else 0.dp, if (tile.on) scheme.primary else Color.Transparent, shape),
            contentAlignment = Alignment.Center,
        ) { Icon(tile.icon, contentDescription = null, tint = if (tile.on) scheme.onPrimaryContainer else scheme.onSurfaceVariant) }
        TileLabel(tile.label, tile.on)
    }
}

@Composable
private fun StyleTile(theme: ThemeTokens, label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(14.dp)
    val water = hexColor(theme.water.color)
    val major = hexColor(theme.majorRoads.color)
    val minor = hexColor(theme.minorRoads.color)
    val route = hexColor(theme.hudAccent)
    Column(
        modifier = modifier.clip(shape).selectable(selected = selected, role = Role.RadioButton, onClick = onClick).padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .clip(shape)
                .background(hexColor(theme.background))
                .border(if (selected) 3.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape),
        ) {
            fun at(x: Float, y: Float) = Offset(size.width * x, size.height * y)
            drawLine(water, at(-0.1f, 1f), at(1.1f, 0.82f), strokeWidth = size.height * 0.3f)
            drawLine(minor, at(0.12f, 0f), at(0.32f, 1f), strokeWidth = 5f, cap = StrokeCap.Round)
            drawLine(minor, at(0.7f, 0f), at(0.82f, 1f), strokeWidth = 5f, cap = StrokeCap.Round)
            drawLine(major, at(0f, 0.62f), at(0.47f, 0.42f), strokeWidth = 9f, cap = StrokeCap.Round)
            drawLine(major, at(0.47f, 0.42f), at(1f, 0.12f), strokeWidth = 9f, cap = StrokeCap.Round)
            drawCircle(route, radius = size.height * 0.1f, center = at(0.47f, 0.42f))
        }
        TileLabel(label, selected)
    }
}

@Composable
private fun TileLabel(text: String, on: Boolean) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}
