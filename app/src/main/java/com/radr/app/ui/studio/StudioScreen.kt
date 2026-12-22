package com.radr.app.ui.studio

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.radr.app.data.settings.ThemeStudioState
import com.radr.app.data.settings.ThemeTarget
import com.radr.app.ui.components.GroupDivider
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.SurfaceGroup
import com.radr.app.ui.components.SwatchDot
import com.radr.core.protocol.LayerStyleToken
import com.radr.core.protocol.SidecarColors
import com.radr.core.protocol.ThemeTokens
import java.util.Locale
import kotlin.math.roundToInt

private val QUICK_SWATCHES = listOf("#39FF14", "#00F0FF", "#FF6B00", "#FF2EDB", "#FACC15", "#FFFFFF", "#000000")

fun hexColor(hex: String, alpha: Float = 1f): Color = Color(SidecarColors.toArgb(hex, alpha))

fun Color.toHex(): String = String.format(Locale.US, "#%06X", toArgb() and 0xFFFFFF)

enum class TokenField { HUD, BG, MAJOR, MEDIUM, MINOR, GLOW, ROUTE, WATER, BUILDINGS, LABELS, BIKE, HAZARDS }

data class SliderSpec(val label: String, val isWidth: Boolean, val min: Float, val max: Float, val step: Float)

data class TokenRowSpec(val field: TokenField, val label: String, val slider: SliderSpec? = null, val swatches: Boolean = false)

// The twelve editable tokens in prototype order, with the same slider ranges so presets stay in range.
val TOKEN_ROWS: List<TokenRowSpec> = listOf(
    TokenRowSpec(TokenField.HUD, "HUD Accent & Watch Chevron", swatches = true),
    TokenRowSpec(TokenField.BG, "Map Canvas Background"),
    TokenRowSpec(TokenField.MAJOR, "Major Highways", SliderSpec("Width", true, 2f, 7.5f, 0.5f), swatches = true),
    TokenRowSpec(TokenField.MEDIUM, "Medium Arteries", SliderSpec("Width", true, 1f, 5f, 0.4f)),
    TokenRowSpec(TokenField.MINOR, "Minor Street Grid", SliderSpec("Opacity", false, 0.1f, 1f, 0.1f)),
    TokenRowSpec(TokenField.GLOW, "Active Route Glow", SliderSpec("Width", true, 3.5f, 8.5f, 0.5f), swatches = true),
    TokenRowSpec(TokenField.ROUTE, "Active Route Core Line"),
    TokenRowSpec(TokenField.WATER, "Water & Coastline", SliderSpec("Opacity", false, 0.2f, 1f, 0.1f)),
    TokenRowSpec(TokenField.BUILDINGS, "3D Building Footprints", SliderSpec("Opacity", false, 0.1f, 1f, 0.1f)),
    TokenRowSpec(TokenField.LABELS, "Street & Area Labels", SliderSpec("Opacity", false, 0.2f, 1f, 0.1f)),
    TokenRowSpec(TokenField.BIKE, "Bike & Scenic Corridors", SliderSpec("Width", true, 1.5f, 5f, 0.5f)),
    TokenRowSpec(TokenField.HAZARDS, "Cameras & Hazard Blips"),
)

object TokenAccess {
    fun color(t: ThemeTokens, f: TokenField): String = when (f) {
        TokenField.HUD -> t.hudAccent
        TokenField.BG -> t.background
        else -> layer(t, f)!!.color
    }

    fun layer(t: ThemeTokens, f: TokenField): LayerStyleToken? = when (f) {
        TokenField.HUD, TokenField.BG -> null
        TokenField.MAJOR -> t.majorRoads
        TokenField.MEDIUM -> t.mediumRoads
        TokenField.MINOR -> t.minorRoads
        TokenField.GLOW -> t.routeGlow
        TokenField.ROUTE -> t.routeCore
        TokenField.WATER -> t.water
        TokenField.BUILDINGS -> t.buildings
        TokenField.LABELS -> t.labels
        TokenField.BIKE -> t.bikeLanes
        TokenField.HAZARDS -> t.hazards
    }

    fun withColor(t: ThemeTokens, f: TokenField, hex: String): ThemeTokens = when (f) {
        TokenField.HUD -> t.copy(hudAccent = hex)
        TokenField.BG -> t.copy(background = hex)
        else -> withLayer(t, f, layer(t, f)!!.copy(color = hex))
    }

    fun withLayer(t: ThemeTokens, f: TokenField, l: LayerStyleToken): ThemeTokens = when (f) {
        TokenField.HUD, TokenField.BG -> t
        TokenField.MAJOR -> t.copy(majorRoads = l)
        TokenField.MEDIUM -> t.copy(mediumRoads = l)
        TokenField.MINOR -> t.copy(minorRoads = l)
        TokenField.GLOW -> t.copy(routeGlow = l)
        TokenField.ROUTE -> t.copy(routeCore = l)
        TokenField.WATER -> t.copy(water = l)
        TokenField.BUILDINGS -> t.copy(buildings = l)
        TokenField.LABELS -> t.copy(labels = l)
        TokenField.BIKE -> t.copy(bikeLanes = l)
        TokenField.HAZARDS -> t.copy(hazards = l)
    }
}

data class StudioActions(
    val onSelect: (ThemeTarget, String) -> Unit,
    val onEdit: (ThemeTarget, ThemeTokens) -> Unit,
    val onSave: (ThemeTarget, String) -> Unit,
    val onDelete: (String) -> Unit,
    val onReset: (ThemeTarget) -> Unit,
    val onCopyToOther: (ThemeTarget) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StudioScreen(
    studio: ThemeStudioState,
    actions: StudioActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    var target by rememberSaveable { mutableStateOf(ThemeTarget.PHONE) }
    val activeKey = studio.activeKeyFor(target)
    val activeTokens = studio.activeTokensFor(target)
    val isUnsaved = studio.isUnsavedFor(target)
    // Slider drags edit a local draft and persist once on release, so DataStore and the watch see one write per gesture.
    var draft by remember(target, activeTokens) { mutableStateOf(activeTokens) }
    var pickerFor by remember { mutableStateOf<TokenField?>(null) }
    var customName by rememberSaveable { mutableStateOf("") }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Theme Studio", fontWeight = FontWeight.SemiBold) },
            navigationIcon = {
                if (onBack != null) {
                    IconButton(onClick = onBack) { Icon(RadrIcons.Back, contentDescription = "Back") }
                }
            },
            actions = { TextButton(onClick = { actions.onReset(target) }) { Text("Reset") } },
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = contentPadding.calculateBottomPadding() + 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ThemeTarget.entries.forEachIndexed { index, item ->
                        SegmentedButton(
                            selected = target == item,
                            onClick = { target = item },
                            shape = SegmentedButtonDefaults.itemShape(index, ThemeTarget.entries.size),
                        ) {
                            Text(item.label)
                        }
                    }
                }
            }
            item { StudioPreviewBar(draft, target) }
            item {
                FilledTonalButton(
                    onClick = { actions.onCopyToOther(target) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (target == ThemeTarget.PHONE) "Copy Theme to Watch HUD" else "Copy Theme to Phone Map")
                }
            }
            item {
                SectionHeading(if (target == ThemeTarget.PHONE) "Phone Map Themes" else "Watch OLED HUD Themes")
            }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    studio.themesFor(target).forEach { theme ->
                        ThemeChip(theme, selected = activeKey == theme.id) { actions.onSelect(target, theme.id) }
                    }
                    if (isUnsaved) {
                        ThemeChip(activeTokens.copy(label = "Custom (unsaved)"), selected = true) {}
                    }
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = customName,
                        onValueChange = { customName = it.take(ThemeTokens.MAX_LABEL_CHARS) },
                        placeholder = { Text("Save as custom theme...") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = {
                            if (customName.isNotBlank()) {
                                actions.onSave(target, customName)
                                customName = ""
                            }
                        }),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            actions.onSave(target, customName)
                            customName = ""
                        },
                        enabled = customName.isNotBlank(),
                    ) { Text("Save") }
                }
            }
            if (activeKey.startsWith(ThemeTokens.CUSTOM_PREFIX)) {
                item {
                    TextButton(onClick = { actions.onDelete(activeKey) }) {
                        Text("Delete \"${activeTokens.label}\"", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            item { SectionHeading("Per-Layer Style Tokens") }
            item {
                SurfaceGroup {
                    TOKEN_ROWS.forEachIndexed { index, spec ->
                        if (index > 0) GroupDivider()
                        TokenEditorRow(
                            spec = spec,
                            tokens = draft,
                            onOpenPicker = { pickerFor = spec.field },
                            onQuickColor = { hex -> actions.onEdit(target, TokenAccess.withColor(draft, spec.field, hex)) },
                            onSliderChange = { draft = it },
                            onSliderCommit = { actions.onEdit(target, draft) },
                        )
                    }
                }
            }
        }
    }

    pickerFor?.let { field ->
        val spec = TOKEN_ROWS.first { it.field == field }
        ColorPickerDialog(
            title = spec.label,
            initialHex = TokenAccess.color(draft, field),
            onDismiss = { pickerFor = null },
            onConfirm = { hex ->
                pickerFor = null
                actions.onEdit(target, TokenAccess.withColor(draft, field, hex))
            },
        )
    }
}

// Cashew-style honor-system soft paywall: invites riders to support Radr Pro while allowing immediate free access.
@Composable
fun StudioUpgradeDialog(
    onDismiss: () -> Unit,
    onUpgrade: (() -> Unit)?,
    onContinueWithoutUpgrading: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(RadrIcons.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(if (onUpgrade == null) "Theme Studio" else "Support Radr Pro") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Theme Studio lets you customize every road layer, route glow, and watch HUD accent independently for phone and watch.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (onUpgrade != null) SurfaceGroup {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Radr Pro includes:", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                        Text("- Unlimited offline regional packs & monthly updates", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("- Full Phone & Watch Theme Studio with custom presets", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("- Funds open-source map hosting & offline routing builds", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    if (onUpgrade == null) "This build has no store. You can use Theme Studio for free." else "We believe every rider deserves a safe, readable HUD. Upgrade if you can, or continue without upgrading.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                if (onUpgrade != null) Button(onClick = onUpgrade, modifier = Modifier.fillMaxWidth()) {
                    Text("Upgrade to Radr Pro")
                }
                OutlinedButton(onClick = onContinueWithoutUpgrading, modifier = Modifier.fillMaxWidth()) {
                    Text("Continue without upgrading")
                }
            }
        },
    )
}

@Composable
private fun ThemeChip(theme: ThemeTokens, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(theme.label) },
        leadingIcon = { SwatchDot(hexColor(theme.hudAccent), size = 10) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
    )
}

@Composable
fun StudioPreviewBar(tokens: ThemeTokens, target: ThemeTarget = ThemeTarget.WATCH, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(74.dp)
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            .semantics { contentDescription = "Live preview of ${tokens.label} for ${target.label}" },
    ) {
        Canvas(
            modifier = Modifier
                .weight(1.55f)
                .fillMaxHeight()
                .background(hexColor(tokens.background))
                .padding(6.dp),
        ) {
            val sx = size.width / 180f
            val sy = size.height / 50f
            fun p(x: Float, y: Float) = Offset(x * sx, y * sy)
            drawRect(hexColor(tokens.water.color, tokens.water.opacity), topLeft = p(128f, -6f), size = androidx.compose.ui.geometry.Size(52f * sx, 62f * sy))
            fun polyline(points: List<Offset>, color: Color, width: Float) {
                val path = Path().apply {
                    moveTo(points[0].x, points[0].y)
                    points.drop(1).forEach { lineTo(it.x, it.y) }
                }
                drawPath(path, color, style = Stroke(width = width * sx, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            polyline(listOf(p(10f, 42f), p(85f, 24f), p(156f, 12f)), hexColor(tokens.majorRoads.color, tokens.majorRoads.opacity), tokens.majorRoads.width)
            polyline(listOf(p(18f, 14f), p(120f, 38f)), hexColor(tokens.mediumRoads.color, tokens.mediumRoads.opacity), tokens.mediumRoads.width)
            val route = listOf(p(26f, 42f), p(85f, 24f), p(132f, 28f))
            polyline(route, hexColor(tokens.routeGlow.color, 0.6f * tokens.routeGlow.opacity), tokens.routeGlow.width)
            polyline(route, hexColor(tokens.routeCore.color, tokens.routeCore.opacity), 2.4f)
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .background(Color.Black)
                .padding(6.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(hexColor(tokens.hudAccent)))
                Text(tokens.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            Text("${target.label} | ${tokens.inspiration.ifBlank { "Custom" }}", color = Color(0xFF9CA3AF), fontSize = 10.sp, maxLines = 1)
        }
    }
}

@Composable
private fun TokenEditorRow(
    spec: TokenRowSpec,
    tokens: ThemeTokens,
    onOpenPicker: () -> Unit,
    onQuickColor: (String) -> Unit,
    onSliderChange: (ThemeTokens) -> Unit,
    onSliderCommit: () -> Unit,
) {
    val hex = TokenAccess.color(tokens, spec.field)
    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(spec.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Text(hex.uppercase(), fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Box(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .size(width = 32.dp, height = 26.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(hexColor(hex))
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(6.dp))
                    .clickable(onClickLabel = "Edit ${spec.label} colour", onClick = onOpenPicker),
            )
        }
        spec.slider?.let { slider ->
            val layer = TokenAccess.layer(tokens, spec.field)!!
            val value = if (slider.isWidth) layer.width else layer.opacity
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(slider.label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(48.dp))
                Slider(
                    value = value.coerceIn(slider.min, slider.max),
                    onValueChange = { v ->
                        val snapped = (((v - slider.min) / slider.step).roundToInt() * slider.step + slider.min).coerceIn(slider.min, slider.max)
                        val updated = if (slider.isWidth) layer.copy(width = snapped) else layer.copy(opacity = snapped)
                        onSliderChange(TokenAccess.withLayer(tokens, spec.field, updated))
                    },
                    onValueChangeFinished = onSliderCommit,
                    valueRange = slider.min..slider.max,
                    modifier = Modifier.weight(1f),
                )
                Text(String.format(Locale.US, "%.1f", value), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(28.dp))
            }
        }
        if (spec.swatches) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QUICK_SWATCHES.forEach { swatch ->
                    SwatchDot(
                        color = hexColor(swatch),
                        size = 22,
                        selected = swatch.equals(hex, ignoreCase = true),
                        onClick = { onQuickColor(swatch) },
                        contentDescription = "Use $swatch",
                    )
                }
            }
        }
    }
}

@Composable
fun ColorPickerDialog(title: String, initialHex: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    val hsv = remember(initialHex) {
        FloatArray(3).also { android.graphics.Color.colorToHSV(SidecarColors.toArgb(initialHex), it) }
    }
    var hue by remember(initialHex) { mutableFloatStateOf(hsv[0]) }
    var sat by remember(initialHex) { mutableFloatStateOf(hsv[1]) }
    var value by remember(initialHex) { mutableFloatStateOf(hsv[2]) }
    var hexText by remember(initialHex) { mutableStateOf(initialHex.uppercase()) }
    val current = Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, sat, value)))

    fun syncFromSliders(h: Float, s: Float, v: Float) {
        hue = h
        sat = s
        value = v
        hexText = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v))).toHex()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(current)
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp)),
                )
                LabeledSlider("Hue", hue, 0f..360f) { syncFromSliders(it, sat, value) }
                LabeledSlider("Saturation", sat, 0f..1f) { syncFromSliders(hue, it, value) }
                LabeledSlider("Brightness", value, 0f..1f) { syncFromSliders(hue, sat, it) }
                OutlinedTextField(
                    value = hexText,
                    onValueChange = { text ->
                        val cleaned = text.uppercase().filter { it == '#' || it.isDigit() || it in 'A'..'F' }.take(7)
                        hexText = cleaned
                        if (SidecarColors.isValid(cleaned)) {
                            android.graphics.Color.colorToHSV(SidecarColors.toArgb(cleaned), hsv)
                            hue = hsv[0]
                            sat = hsv[1]
                            value = hsv[2]
                        }
                    },
                    label = { Text("Hex") },
                    singleLine = true,
                    isError = !SidecarColors.isValid(hexText),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QUICK_SWATCHES.forEach { swatch ->
                        SwatchDot(hexColor(swatch), size = 24, selected = swatch == hexText, onClick = {
                            hexText = swatch
                            android.graphics.Color.colorToHSV(SidecarColors.toArgb(swatch), hsv)
                            hue = hsv[0]
                            sat = hsv[1]
                            value = hsv[2]
                        }, contentDescription = "Use $swatch")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(hexText) }, enabled = SidecarColors.isValid(hexText)) { Text("Apply") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(72.dp))
        Slider(value = value, onValueChange = onChange, valueRange = range, modifier = Modifier.weight(1f))
    }
}
