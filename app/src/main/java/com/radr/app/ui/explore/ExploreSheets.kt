package com.radr.app.ui.explore

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedFilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.radr.app.data.navigation.NearbyPlace
import com.radr.app.data.pins.PinRole
import com.radr.app.data.pins.SavedPlaceList
import com.radr.app.data.settings.BasemapSourceType
import com.radr.app.data.settings.MapLayerPreset
import com.radr.app.data.settings.MapOverlay
import com.radr.app.data.settings.OVERLAYS_WITHOUT_OFFLINE_DATA
import com.radr.app.data.settings.RadrSettings
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.SearchResult
import com.radr.app.map.MapTokenPaint
import com.radr.app.ui.SearchState
import com.radr.app.ui.components.GroupDivider
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.SurfaceGroup
import com.radr.app.ui.components.SyncBadge
import com.radr.app.ui.components.SyncTone
import com.radr.app.ui.studio.hexColor
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.ThemeTokens
import com.radr.offline.valhalla.search.SqlitePlaceSearch

data class PinUi(
    val id: String,
    val label: String,
    val subtitle: String,
    val point: GeoPoint,
    val role: PinRole = PinRole.NONE,
    val listName: String? = null,
)

private val QUICK_PHONE_THEMES: List<ThemeTokens> = listOf(
    ThemeCatalog.forThemeId(ThemeId.ATLAS_DAY),
    ThemeCatalog.forThemeId(ThemeId.ATLAS_NIGHT),
    ThemeCatalog.forThemeId(ThemeId.DUSK_SLATE),
    ThemeCatalog.forThemeId(ThemeId.PHOSPHOR),
    ThemeCatalog.forThemeId(ThemeId.WIREFRAME),
    ThemeCatalog.forThemeId(ThemeId.WET_ASPHALT),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapOptionsSheet(
    settings: RadrSettings,
    activePhoneThemeKey: String,
    showProBadgeForStudio: Boolean,
    onDismiss: () -> Unit,
    onSelectPhoneTheme: (String) -> Unit,
    onToggleCamera: () -> Unit,
    onOpenBasemaps: () -> Unit,
    onToggleOverlay: (MapOverlay) -> Unit,
    onApplyPreset: (MapLayerPreset) -> Unit,
    onMirrorHazards: (Boolean) -> Unit,
    onOpenStudio: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Map Options & Layers", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Done") }
            }

            SectionHeading("Phone Map Theme")
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                QUICK_PHONE_THEMES.forEach { theme ->
                    ThemeThumbCard(
                        theme = theme,
                        selected = activePhoneThemeKey == theme.id,
                        onClick = { onSelectPhoneTheme(theme.id) },
                    )
                }
            }

            SectionHeading("Camera & Basemap")
            SurfaceGroup {
                RadrListItem(
                    title = "3D Perspective Camera",
                    subtitle = if (settings.camera3d) "Tilted 3D horizon with buildings" else "Flat top-down 2D map",
                    leadingIcon = RadrIcons.Map,
                    onClick = onToggleCamera,
                    trailing = { Switch(checked = settings.camera3d, onCheckedChange = { onToggleCamera() }) },
                )
                GroupDivider()
                val basemapSummary = when (settings.basemap.sourceType) {
                    BasemapSourceType.AUTOMATIC -> "downloaded regions, then OpenFreeMap"
                    BasemapSourceType.CUSTOM_PMTILES -> settings.basemap.customPmtilesPath.substringAfterLast('/').ifBlank { "Custom .pmtiles" }
                    BasemapSourceType.TILE_SERVER -> settings.basemap.tileServerLabel.ifBlank { settings.basemap.tileServerUrl }
                }
                RadrListItem(
                    title = "Basemap Source",
                    subtitle = "${settings.basemap.sourceType.title}: $basemapSummary",
                    leadingIcon = RadrIcons.Globe,
                    onClick = onOpenBasemaps,
                )
            }

            SectionHeading("Quick Presets")
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MapLayerPreset.entries.forEach { preset ->
                    FilterChip(selected = settings.mapPreset == preset, onClick = { onApplyPreset(preset) }, label = { Text(preset.title) })
                }
            }

            SectionHeading("Map Overlays")
            SurfaceGroup {
                MapOverlay.entries.forEachIndexed { index, overlay ->
                    if (index > 0) GroupDivider()
                    val on = overlay in settings.mapOverlays
                    val subtitle = if (overlay in OVERLAYS_WITHOUT_OFFLINE_DATA) "${overlay.description}. No offline data yet." else overlay.description
                    RadrListItem(
                        title = overlay.title,
                        subtitle = subtitle,
                        onClick = { onToggleOverlay(overlay) },
                        trailing = { Switch(checked = on, onCheckedChange = { onToggleOverlay(overlay) }) },
                    )
                }
                GroupDivider()
                RadrListItem(
                    title = "Mirror Hazards to Watch",
                    subtitle = "Project hazard blips onto the watch Chase Radar",
                    onClick = { onMirrorHazards(!settings.mirrorHazards) },
                    trailing = { Switch(checked = settings.mirrorHazards, onCheckedChange = onMirrorHazards) },
                )
            }

            FilledTonalButton(onClick = onOpenStudio, modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(RadrIcons.Palette, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("Customize in Theme Studio")
                    if (showProBadgeForStudio) {
                        SyncBadge("PRO", SyncTone.QUEUED)
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeThumbCard(theme: ThemeTokens, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val bg = hexColor(theme.background)
    val major = hexColor(theme.majorRoads.color)
    val minor = hexColor(theme.minorRoads.color)
    val route = hexColor(theme.hudAccent)
    Column(
        modifier = Modifier
            .width(96.dp)
            .clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer)
            .border(2.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(38.dp).clip(RoundedCornerShape(8.dp)).background(bg)) {
            val sx = size.width / 80f
            val sy = size.height / 36f
            drawLine(minor, Offset(8 * sx, 8 * sy), Offset(72 * sx, 28 * sy), strokeWidth = 1.5f * sx, cap = StrokeCap.Round)
            drawLine(major, Offset(6 * sx, 30 * sy), Offset(42 * sx, 18 * sy), strokeWidth = 2.6f * sx, cap = StrokeCap.Round)
            drawLine(major, Offset(42 * sx, 18 * sy), Offset(74 * sx, 6 * sy), strokeWidth = 2.6f * sx, cap = StrokeCap.Round)
            drawCircle(route, radius = 3.5f * sx, center = Offset(42 * sx, 18 * sy))
        }
        Text(
            text = theme.label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
        )
    }
}

// The dot repeats the colour of that place's marker on the map.
@Composable
fun NearbyChips(selected: NearbyPlace?, onSelect: (NearbyPlace) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        NearbyPlace.entries.forEach { place ->
            ElevatedFilterChip(
                selected = place == selected,
                onClick = { onSelect(place) },
                leadingIcon = {
                    val color = hexColor(MapTokenPaint.POI_KIND_COLORS[place.kind] ?: MapTokenPaint.POI_DEFAULT_COLOR)
                    Box(Modifier.size(10.dp).border(2.dp, color, CircleShape))
                },
                label = { Text(place.label) },
            )
        }
    }
}

// Expands inline from the top search bar (Google Maps pattern) instead of opening a separate modal popover.
@Composable
fun InlineSearchOverlay(
    search: SearchState,
    isMotionLocked: Boolean,
    pins: List<PinUi>,
    homePin: PinUi?,
    workPin: PinUi?,
    onDismiss: () -> Unit,
    onQuery: (String) -> Unit,
    onSearchOnline: (String) -> Unit,
    onNearby: (NearbyPlace) -> Unit,
    onResult: (SearchResult) -> Unit,
    onPin: (PinUi) -> Unit,
    onSetHomeOrWorkHint: () -> Unit,
    choosingStop: Boolean = false,
) {
    var query by rememberSaveable { mutableStateOf(search.query) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .height(52.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(RadrIcons.Back, contentDescription = "Close search")
                    }
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                text = when {
                                    isMotionLocked -> "Search locked while riding"
                                    choosingStop -> "Search for a stop..."
                                    else -> "Search places, addresses, POIs..."
                                },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { next ->
                                if (!isMotionLocked) {
                                    // Long enough for a pasted map link.
                                    query = next.take(500)
                                    onQuery(query)
                                }
                            },
                            enabled = !isMotionLocked,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                if (!isMotionLocked && query.isNotBlank()) onSearchOnline(query)
                            }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                    }
                    if (search.isSearching) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(end = 12.dp).size(18.dp))
                    } else if (query.isNotEmpty()) {
                        IconButton(onClick = {
                            query = ""
                            onQuery("")
                        }) {
                            Icon(RadrIcons.Close, contentDescription = "Clear search")
                        }
                    }
                }
            }

            if (!isMotionLocked) {
                // A nearby button already answers the search, so the keyboard would only cover the results.
                LaunchedEffect(Unit) { if (search.nearby == null) runCatching { focus.requestFocus() } }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AssistChip(
                    onClick = { if (homePin != null) onPin(homePin) else onSetHomeOrWorkHint() },
                    label = { Text(if (homePin != null) "Home: ${homePin.label}" else "Set Home", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(RadrIcons.Home, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
                AssistChip(
                    onClick = { if (workPin != null) onPin(workPin) else onSetHomeOrWorkHint() },
                    label = { Text(if (workPin != null) "Work: ${workPin.label}" else "Set Work", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(RadrIcons.Briefcase, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
            }

            NearbyChips(
                selected = search.nearby,
                onSelect = { place ->
                    query = ""
                    keyboard?.hide()
                    onNearby(place)
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isMotionLocked) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Text(
                            "Motion lockout active (>= 8 km/h). Stop riding before typing an address, or tap Home, Work, or a saved place below.",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                search.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

                if (!isMotionLocked && search.results.isNotEmpty()) {
                    SectionHeading(search.nearby?.let { "Nearest ${it.plural}" } ?: "Search Results")
                    SurfaceGroup {
                        search.results.forEachIndexed { index, result ->
                            if (index > 0) GroupDivider()
                            RadrListItem(
                                title = result.title,
                                subtitle = result.subtitle,
                                leadingIcon = RadrIcons.Pin,
                                onClick = { onResult(result) },
                            )
                        }
                    }
                } else if (!isMotionLocked && search.nearby != null && !search.isSearching && search.error == null) {
                    Text(
                        "No ${search.nearby.plural} within ${SqlitePlaceSearch.NEAREST_MAX_RADIUS_KM.toInt()} km in your installed maps.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (!isMotionLocked && query.trim().length >= 2 && !search.isSearching && search.error == null && search.query == query.trim()) {
                    val empty = if (search.canSearchOnline) "No places found in your installed maps." else "No places found."
                    Text(empty, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                if (!isMotionLocked && search.canSearchOnline && !search.isSearching && search.query == query.trim()) {
                    SurfaceGroup {
                        RadrListItem(
                            title = "Search online for \"${search.query}\"",
                            subtitle = "Shops, landmarks and addresses beyond your installed maps",
                            leadingIcon = RadrIcons.Search,
                            onClick = { onSearchOnline(query) },
                        )
                    }
                }

                // Saved places stay tappable during motion lockout so one tap routes without typing.
                if (pins.isNotEmpty() && ((query.isBlank() && search.nearby == null) || isMotionLocked)) {
                    SectionHeading("Saved Places")
                    SurfaceGroup {
                        pins.take(10).forEachIndexed { index, pin ->
                            if (index > 0) GroupDivider()
                            val icon = when (pin.role) {
                                PinRole.HOME -> RadrIcons.Home
                                PinRole.WORK -> RadrIcons.Briefcase
                                PinRole.NONE -> RadrIcons.Bookmark
                            }
                            val subtitle = listOfNotNull(pin.listName, pin.subtitle).joinToString(" | ")
                            RadrListItem(
                                title = pin.label,
                                subtitle = subtitle,
                                leadingIcon = icon,
                                onClick = { onPin(pin) },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
fun SavePlaceDialog(
    initialLabel: String,
    lists: List<SavedPlaceList>,
    onDismiss: () -> Unit,
    onSave: (label: String, listId: String, role: PinRole) -> Unit,
) {
    var label by rememberSaveable(initialLabel) { mutableStateOf(initialLabel) }
    var selectedListId by rememberSaveable { mutableStateOf(lists.firstOrNull()?.id ?: SavedPlaceList.FAVORITES_ID) }
    var selectedRole by rememberSaveable { mutableStateOf(PinRole.NONE) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save Place") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(80) },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Pin shortcut (optional)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedRole == PinRole.NONE,
                        onClick = { selectedRole = PinRole.NONE },
                        label = { Text("Place") },
                    )
                    FilterChip(
                        selected = selectedRole == PinRole.HOME,
                        onClick = { selectedRole = PinRole.HOME },
                        label = { Text("Home") },
                        leadingIcon = { Icon(RadrIcons.Home, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    )
                    FilterChip(
                        selected = selectedRole == PinRole.WORK,
                        onClick = { selectedRole = PinRole.WORK },
                        label = { Text("Work") },
                        leadingIcon = { Icon(RadrIcons.Briefcase, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    )
                }
                if (selectedRole == PinRole.NONE) {
                    Text("Save to list", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        lists.forEach { list ->
                            FilterChip(
                                selected = selectedListId == list.id,
                                onClick = { selectedListId = list.id },
                                label = { Text(list.name) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(label.trim().ifEmpty { initialLabel }, selectedListId, selectedRole) },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
