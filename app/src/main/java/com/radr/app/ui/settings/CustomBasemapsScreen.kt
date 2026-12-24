package com.radr.app.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.radr.app.data.settings.BasemapSourceType
import com.radr.app.data.settings.CURATED_TILE_SERVER_PRESETS
import com.radr.app.data.settings.CustomBasemapConfig
import com.radr.app.data.settings.TileServerKind
import com.radr.app.ui.components.GroupDivider
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.SurfaceGroup

@Composable
fun CustomBasemapsContent(
    basemap: CustomBasemapConfig,
    onApply: (CustomBasemapConfig) -> Unit,
    onImportCustomPmtiles: () -> Unit,
    onOpenOfflineMaps: () -> Unit,
) {
    var sourceType by rememberSaveable(basemap.sourceType) { mutableStateOf(basemap.sourceType) }
    var pmtilesPath by rememberSaveable(basemap.customPmtilesPath) { mutableStateOf(basemap.customPmtilesPath) }
    var tileKind by rememberSaveable(basemap.tileServerKind) { mutableStateOf(basemap.tileServerKind) }
    var tileUrl by rememberSaveable(basemap.tileServerUrl) { mutableStateOf(basemap.tileServerUrl) }
    var tileLabel by rememberSaveable(basemap.tileServerLabel) { mutableStateOf(basemap.tileServerLabel) }
    var tileAttribution by rememberSaveable(basemap.tileServerAttribution) { mutableStateOf(basemap.tileServerAttribution) }

    SectionHeading("Active Map Source")
    SurfaceGroup {
        BasemapSourceType.entries.forEachIndexed { index, type ->
            if (index > 0) GroupDivider()
            val selected = sourceType == type
            RadrListItem(
                title = type.title,
                subtitle = type.description,
                leadingIcon = when (type) {
                    BasemapSourceType.AUTOMATIC -> RadrIcons.Database
                    BasemapSourceType.CUSTOM_PMTILES -> RadrIcons.Map
                    BasemapSourceType.TILE_SERVER -> RadrIcons.Globe
                },
                onClick = {
                    sourceType = type
                    if (type == BasemapSourceType.AUTOMATIC) {
                        onApply(basemap.copy(sourceType = BasemapSourceType.AUTOMATIC))
                    }
                },
                trailing = {
                    RadioButton(selected = selected, onClick = {
                        sourceType = type
                        if (type == BasemapSourceType.AUTOMATIC) {
                            onApply(basemap.copy(sourceType = BasemapSourceType.AUTOMATIC))
                        }
                    })
                },
            )
        }
    }

    when (sourceType) {
        BasemapSourceType.AUTOMATIC -> {
            SurfaceGroup {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("How Automatic works", fontWeight = FontWeight.SemiBold)
                    Text(
                        "All your downloaded regions show together, so there is nothing to switch. Outside them the map comes from OpenFreeMap when you have signal. Both use your map theme.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(onClick = onOpenOfflineMaps, modifier = Modifier.fillMaxWidth()) {
                        Text("Manage Offline Maps")
                    }
                }
            }
        }

        BasemapSourceType.CUSTOM_PMTILES -> {
            SectionHeading("Custom .pmtiles Archive")
            SurfaceGroup {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = pmtilesPath,
                        onValueChange = { pmtilesPath = it.take(512) },
                        label = { Text("Local file path or https:// URL") },
                        placeholder = { Text("https://example.com/region.pmtiles or /path/map.pmtiles") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onImportCustomPmtiles, modifier = Modifier.weight(1f)) {
                            Text("Import Local File")
                        }
                        Button(
                            onClick = {
                                onApply(
                                    basemap.copy(
                                        sourceType = BasemapSourceType.CUSTOM_PMTILES,
                                        customPmtilesPath = pmtilesPath.trim(),
                                    ),
                                )
                            },
                            enabled = pmtilesPath.isNotBlank(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Apply PMTiles")
                        }
                    }
                    Text(
                        "Custom .pmtiles archives should follow the Protomaps v4 vector schema for full Theme Studio layer coloring.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        BasemapSourceType.TILE_SERVER -> {
            SectionHeading("Curated Presets")
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CURATED_TILE_SERVER_PRESETS.forEach { preset ->
                    FilterChip(
                        selected = tileUrl.trim() == preset.url,
                        onClick = {
                            tileKind = preset.kind
                            tileUrl = preset.url
                            tileLabel = preset.label
                            tileAttribution = preset.attribution
                        },
                        label = { Text(preset.label) },
                    )
                }
            }

            SectionHeading("Tile Server Configuration")
            SurfaceGroup {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TileServerKind.entries.forEach { kind ->
                            FilterChip(
                                selected = tileKind == kind,
                                onClick = { tileKind = kind },
                                label = { Text(kind.title) },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = tileUrl,
                        onValueChange = { tileUrl = it.take(512) },
                        label = {
                            Text(
                                when (tileKind) {
                                    TileServerKind.RASTER -> "XYZ Raster URL ({z}/{x}/{y})"
                                    TileServerKind.TILEJSON -> "TileJSON URL (Protomaps v4 vector source)"
                                    TileServerKind.VECTOR -> "MapLibre Style JSON or Vector {z}/{x}/{y} URL"
                                },
                            )
                        },
                        placeholder = {
                            Text(
                                when (tileKind) {
                                    TileServerKind.RASTER -> "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
                                    TileServerKind.TILEJSON -> "https://example.com/tiles.json"
                                    TileServerKind.VECTOR -> "https://tiles.openfreemap.org/styles/liberty"
                                },
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = tileAttribution,
                        onValueChange = { tileAttribution = it.take(120) },
                        label = { Text("Map attribution") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = {
                            val trimmedUrl = tileUrl.trim()
                            val resolvedLabel = tileLabel.trim().ifBlank {
                                CURATED_TILE_SERVER_PRESETS.firstOrNull { it.url == trimmedUrl }?.label ?: "Custom Server"
                            }
                            onApply(
                                basemap.copy(
                                    sourceType = BasemapSourceType.TILE_SERVER,
                                    tileServerKind = tileKind,
                                    tileServerUrl = trimmedUrl,
                                    tileServerLabel = resolvedLabel,
                                    tileServerAttribution = tileAttribution.trim(),
                                ),
                            )
                        },
                        enabled = tileUrl.trim().startsWith("http://") || tileUrl.trim().startsWith("https://"),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Apply Tile Server")
                    }
                }
            }
        }
    }

    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Offline & Watch Notes", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            Text(
                "The watch Chase Radar draws roads from your downloaded regions, whichever map the phone shows. Where you have none, it shows the route line only. OpenFreeMap has no speed camera or traffic signal points, so hazards appear only inside downloaded regions. Raster tile servers cannot be recolored in Theme Studio.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
