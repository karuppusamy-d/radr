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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.radr.app.R
import com.radr.app.data.settings.BasemapSourceType
import com.radr.app.data.settings.CURATED_TILE_SERVER_PRESETS
import com.radr.app.data.settings.CustomBasemapConfig
import com.radr.app.data.settings.TileServerKind
import com.radr.app.ui.components.GroupDivider
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.SurfaceGroup
import com.radr.app.ui.i18n.descriptionRes
import com.radr.app.ui.i18n.titleRes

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

    SectionHeading(stringResource(R.string.basemaps_section_active_source))
    SurfaceGroup {
        BasemapSourceType.entries.forEachIndexed { index, type ->
            if (index > 0) GroupDivider()
            val selected = sourceType == type
            RadrListItem(
                title = stringResource(type.titleRes()),
                subtitle = stringResource(type.descriptionRes()),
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
                    Text(stringResource(R.string.basemaps_auto_title), fontWeight = FontWeight.SemiBold)
                    Text(
                        stringResource(R.string.basemaps_auto_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(onClick = onOpenOfflineMaps, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.basemaps_manage_offline))
                    }
                }
            }
        }

        BasemapSourceType.CUSTOM_PMTILES -> {
            SectionHeading(stringResource(R.string.basemaps_section_custom_pmtiles))
            SurfaceGroup {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = pmtilesPath,
                        onValueChange = { pmtilesPath = it.take(512) },
                        label = { Text(stringResource(R.string.basemaps_pmtiles_label)) },
                        placeholder = { Text(stringResource(R.string.basemaps_pmtiles_placeholder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onImportCustomPmtiles, modifier = Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.basemaps_import_local_file),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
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
                            Text(
                                stringResource(R.string.basemaps_apply_pmtiles),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Text(
                        stringResource(R.string.basemaps_pmtiles_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        BasemapSourceType.TILE_SERVER -> {
            SectionHeading(stringResource(R.string.basemaps_section_presets))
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

            SectionHeading(stringResource(R.string.basemaps_section_server_config))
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
                                label = { Text(stringResource(kind.titleRes())) },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = tileUrl,
                        onValueChange = { tileUrl = it.take(512) },
                        label = {
                            Text(
                                stringResource(
                                    when (tileKind) {
                                        TileServerKind.RASTER -> R.string.basemaps_url_label_raster
                                        TileServerKind.TILEJSON -> R.string.basemaps_url_label_tilejson
                                        TileServerKind.VECTOR -> R.string.basemaps_url_label_vector
                                    },
                                ),
                            )
                        },
                        placeholder = {
                            Text(
                                stringResource(
                                    when (tileKind) {
                                        TileServerKind.RASTER -> R.string.basemaps_url_placeholder_raster
                                        TileServerKind.TILEJSON -> R.string.basemaps_url_placeholder_tilejson
                                        TileServerKind.VECTOR -> R.string.basemaps_url_placeholder_vector
                                    },
                                ),
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = tileAttribution,
                        onValueChange = { tileAttribution = it.take(120) },
                        label = { Text(stringResource(R.string.basemaps_attribution_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val customServerFallback = stringResource(R.string.basemaps_custom_server_fallback)
                    Button(
                        onClick = {
                            val trimmedUrl = tileUrl.trim()
                            val resolvedLabel = tileLabel.trim().ifBlank {
                                CURATED_TILE_SERVER_PRESETS.firstOrNull { it.url == trimmedUrl }?.label ?: customServerFallback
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
                        Text(stringResource(R.string.basemaps_apply_tile_server))
                    }
                }
            }
        }
    }

    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(R.string.basemaps_notes_title),
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                stringResource(R.string.basemaps_notes_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
