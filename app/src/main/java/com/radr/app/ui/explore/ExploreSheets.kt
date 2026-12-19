package com.radr.app.ui.explore

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.radr.app.data.settings.MapBaseStyle
import com.radr.app.data.settings.MapLayerPreset
import com.radr.app.data.settings.MapOverlay
import com.radr.app.data.settings.OVERLAYS_WITHOUT_OFFLINE_DATA
import com.radr.app.data.settings.RadrSettings
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.SearchResult
import com.radr.app.ui.SearchState
import com.radr.app.ui.components.GroupDivider
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.SurfaceGroup

data class PinUi(val id: String, val label: String, val subtitle: String, val point: GeoPoint)

private data class StyleThumb(val bg: Color, val major: Color, val minor: Color)

private fun MapBaseStyle.thumb(): StyleThumb = when (this) {
    MapBaseStyle.OLED_STEALTH -> StyleThumb(Color.Black, Color(0xFF39FF14), Color(0xFF15803D))
    MapBaseStyle.SLATE_NIGHT -> StyleThumb(Color(0xFF0B1118), Color(0xFF60A5FA), Color(0xFF334155))
    MapBaseStyle.DAY_CONTRAST -> StyleThumb(Color(0xFFEEF2F6), Color(0xFF1E293B), Color(0xFF94A3B8))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LayersSheet(
    settings: RadrSettings,
    onDismiss: () -> Unit,
    onToggleOverlay: (MapOverlay) -> Unit,
    onApplyPreset: (MapLayerPreset) -> Unit,
    onBaseStyle: (MapBaseStyle) -> Unit,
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
                Text("Map Layers", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Done") }
            }
            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MapLayerPreset.entries.forEach { preset ->
                    FilterChip(selected = settings.mapPreset == preset, onClick = { onApplyPreset(preset) }, label = { Text(preset.title) })
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MapBaseStyle.entries.forEach { style ->
                    StyleCard(style, selected = settings.mapBaseStyle == style, onClick = { onBaseStyle(style) }, modifier = Modifier.weight(1f))
                }
            }
            SurfaceGroup {
                MapOverlay.entries.forEachIndexed { index, overlay ->
                    if (index > 0) GroupDivider()
                    val on = overlay in settings.mapOverlays
                    val subtitle = if (overlay in OVERLAYS_WITHOUT_OFFLINE_DATA) "${overlay.description}. No offline data yet, so nothing renders." else overlay.description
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
                    subtitle = "Show hazard blips on the watch Chase Radar",
                    onClick = { onMirrorHazards(!settings.mirrorHazards) },
                    trailing = { Switch(checked = settings.mirrorHazards, onCheckedChange = onMirrorHazards) },
                )
            }
            FilledTonalButton(onClick = onOpenStudio, modifier = Modifier.fillMaxWidth()) { Text("Customize Layer Colors in Theme Studio") }
        }
    }
}

@Composable
private fun StyleCard(style: MapBaseStyle, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(14.dp)
    val thumb = style.thumb()
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer)
            .border(2.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxWidth().height(36.dp).clip(RoundedCornerShape(8.dp)).background(thumb.bg)) {
            val sx = size.width / 80f
            val sy = size.height / 36f
            drawLine(thumb.minor, Offset(10 * sx, 8 * sy), Offset(70 * sx, 28 * sy), strokeWidth = 1.5f * sx, cap = StrokeCap.Round)
            drawLine(thumb.major, Offset(5 * sx, 30 * sy), Offset(42 * sx, 18 * sy), strokeWidth = 2.5f * sx, cap = StrokeCap.Round)
            drawLine(thumb.major, Offset(42 * sx, 18 * sy), Offset(76 * sx, 6 * sy), strokeWidth = 2.5f * sx, cap = StrokeCap.Round)
        }
        Text(
            style.title,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchSheet(
    search: SearchState,
    isMotionLocked: Boolean,
    pins: List<PinUi>,
    onDismiss: () -> Unit,
    onQuery: (String) -> Unit,
    onResult: (SearchResult) -> Unit,
    onPin: (PinUi) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf(search.query) }
    val focus = remember { FocusRequester() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding()
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Search", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Close") }
            }
            if (isMotionLocked) {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer) {
                    Text(
                        "Motion lockout active (>= 8 km/h). Stop riding before typing an address.",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            } else {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it.take(120)
                        onQuery(query)
                    },
                    placeholder = { Text("Marina Beach, Anna Salai, Guindy...") },
                    leadingIcon = { androidx.compose.material3.Icon(RadrIcons.Search, contentDescription = null) },
                    trailingIcon = { if (search.isSearching) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(12.dp)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                search.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (search.results.isNotEmpty()) {
                    SurfaceGroup {
                        search.results.forEachIndexed { index, result ->
                            if (index > 0) GroupDivider()
                            RadrListItem(title = result.title, subtitle = result.subtitle, leadingIcon = RadrIcons.Pin, onClick = { onResult(result) })
                        }
                    }
                } else if (query.trim().length >= 2 && !search.isSearching && search.error == null && search.query == query.trim()) {
                    Text("No places found.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // Saved pins stay tappable during lockout: one tap routes without typing.
            if (pins.isNotEmpty() && (query.isBlank() || isMotionLocked)) {
                SectionHeading("Saved Pins")
                SurfaceGroup {
                    pins.take(8).forEachIndexed { index, pin ->
                        if (index > 0) GroupDivider()
                        RadrListItem(title = pin.label, subtitle = pin.subtitle, leadingIcon = RadrIcons.Bookmark, onClick = { onPin(pin) })
                    }
                }
            }
        }
    }
}
