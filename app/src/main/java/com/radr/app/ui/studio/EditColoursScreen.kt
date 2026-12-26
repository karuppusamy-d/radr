package com.radr.app.ui.studio

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.radr.app.data.settings.ThemeStudioReducer
import com.radr.app.data.settings.ThemeStudioState
import com.radr.app.data.settings.ThemeTarget
import com.radr.app.ui.components.GroupDivider
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.SurfaceGroup
import com.radr.app.ui.components.SwatchDot
import com.radr.core.protocol.SidecarColors
import com.radr.core.protocol.ThemeTokens
import com.radr.core.protocol.WatchHudStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditColoursScreen(
    draft: StudioDraft,
    studio: ThemeStudioState,
    canUse: Boolean,
    hudStyle: WatchHudStyle,
    actions: StudioActions,
    onSaved: (key: String) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable { mutableStateOf<TokenField?>(TokenField.GLOW) }
    // What the rider typed while it is not a colour yet. It never reaches the draft.
    var unfinishedCode by rememberSaveable { mutableStateOf<String?>(null) }
    var askDiscard by rememberSaveable { mutableStateOf(false) }
    var askName by rememberSaveable { mutableStateOf(false) }

    fun change(tokens: ThemeTokens) {
        unfinishedCode = null
        actions.onDraft(draft.copy(tokens = tokens))
    }
    fun leave() = if (draft.isChanged || unfinishedCode != null) askDiscard = true else actions.onDraft(null)
    BackHandler(onBack = ::leave)

    // The Turn HUD only uses the accent, so every other colour is shown on the radar while it is edited.
    val unseen = draft.target == ThemeTarget.WATCH && hudStyle == WatchHudStyle.TURN_ONLY && open != null && open != TokenField.HUD

    Column(modifier.fillMaxSize().padding(bottom = contentPadding.calculateBottomPadding()).imePadding()) {
        TopAppBar(
            title = { Text("Edit colours", fontWeight = FontWeight.SemiBold) },
            navigationIcon = { IconButton(onClick = ::leave) { Icon(RadrIcons.Back, contentDescription = "Back") } },
            actions = { TextButton(onClick = { change(draft.base) }, enabled = draft.isChanged || unfinishedCode != null) { Text("Reset") } },
        )
        ThemeSample(
            draft.target,
            draft.tokens,
            if (unseen) WatchHudStyle.CHASE_RADAR_3D else hudStyle,
            tag = if (unseen) "Shown on the radar" else "Your changes",
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                "${if (draft.isOwnTheme) "Editing" else "Based on"} ${draft.base.label}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text("Nothing changes on your ${draft.target.device} until you save", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            tokenGroups(draft.target).forEach { group ->
                SectionHeading(group.title)
                SurfaceGroup {
                    group.rows.forEachIndexed { index, spec ->
                        if (index > 0) GroupDivider()
                        val expanded = open == spec.field
                        ColourRow(spec, TokenAccess.color(draft.tokens, spec.field), expanded) {
                            unfinishedCode = null
                            open = if (expanded) null else spec.field
                        }
                        if (expanded) ColourControls(spec, draft.tokens, unfinishedCode, onCode = { unfinishedCode = it }, onChange = ::change)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val ready = unfinishedCode == null
            val button = Modifier.weight(1f).heightIn(min = 48.dp)
            if (draft.isOwnTheme) {
                OutlinedButton(onClick = { askName = true }, enabled = ready, contentPadding = PAIRED_BUTTON_PADDING, modifier = button) { ButtonLabel("Save as new") }
                Button(
                    onClick = {
                        actions.onSaveChanges(draft)
                        onSaved(draft.base.id)
                    },
                    enabled = ready && draft.isChanged,
                    contentPadding = PAIRED_BUTTON_PADDING,
                    modifier = button,
                ) { ButtonLabel("Save changes") }
            } else {
                Button(onClick = { askName = true }, enabled = ready, modifier = button) { Text("Save as new theme") }
            }
        }
    }

    if (askName) {
        SaveThemeSheet(
            studio = studio,
            saveLabel = if (canUse) "Save and use on ${draft.target.device}" else "Save",
            onSave = { name ->
                askName = false
                val key = ThemeStudioReducer.keyFor(studio, name)
                actions.onSaveNew(draft, name, canUse)
                onSaved(key)
            },
            onDismiss = { askName = false },
        )
    }
    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text("Discard your changes?") },
            text = { Text("The colours you changed are not saved yet.") },
            confirmButton = { Button(onClick = { askDiscard = false }) { Text("Keep editing") } },
            dismissButton = { TextButton(onClick = { actions.onDraft(null) }) { Text("Discard") } },
        )
    }
}

@Composable
private fun ColourRow(spec: TokenRowSpec, hex: String, expanded: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = if (expanded) "Close" else "Change colour", onClick = onClick)
            .semantics { stateDescription = if (expanded) "Open" else "Closed" }
            .heightIn(min = 52.dp)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(spec.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Text(hex, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val square = MaterialTheme.shapes.small
        Box(Modifier.size(28.dp).clip(square).background(hexColor(hex)).border(1.dp, MaterialTheme.colorScheme.outline, square))
    }
}

@Composable
private fun ColourControls(spec: TokenRowSpec, tokens: ThemeTokens, unfinishedCode: String?, onCode: (String?) -> Unit, onChange: (ThemeTokens) -> Unit) {
    val hex = TokenAccess.color(tokens, spec.field)
    // Greys have no hue and black has no strength, so the sliders remember where the rider left them.
    var slid by remember(spec.field) { mutableStateOf(Hsv.of(hex)) }
    val hsv = if (slid.toHex() == hex) slid else Hsv.of(hex)
    fun use(colour: String) = onChange(TokenAccess.withColor(tokens, spec.field, colour))
    fun slide(next: Hsv) {
        slid = next
        use(next.toHex())
    }

    Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth()) {
            QUICK_COLOURS.forEach { (colour, name) ->
                Box(
                    Modifier.weight(1f).height(48.dp).clip(CircleShape).clickable { use(colour) }.semantics { contentDescription = "Use $name for ${spec.label}" },
                    contentAlignment = Alignment.Center,
                ) { SwatchDot(hexColor(colour), size = 30, selected = colour == hex) }
            }
        }
        LabeledSlider("Hue", hsv.hue, 0f..360f) { slide(hsv.copy(hue = it)) }
        LabeledSlider("Strength", hsv.strength, 0f..1f) { slide(hsv.copy(strength = it)) }
        LabeledSlider("Brightness", hsv.brightness, 0f..1f) { slide(hsv.copy(brightness = it)) }
        spec.slider?.let { slider ->
            val layer = TokenAccess.layer(tokens, spec.field)!!
            LabeledSlider(slider.label, if (slider.isWidth) layer.width else layer.opacity, slider.min..slider.max) {
                val value = slider.snap(it)
                onChange(TokenAccess.withLayer(tokens, spec.field, if (slider.isWidth) layer.copy(width = value) else layer.copy(opacity = value)))
            }
        }
        OutlinedTextField(
            value = unfinishedCode ?: hex,
            onValueChange = { typed ->
                val code = cleanColourCode(typed)
                if (SidecarColors.isValid(code)) use(code) else onCode(code)
            },
            label = { Text("Colour code") },
            isError = unfinishedCode != null,
            supportingText = unfinishedCode?.let { { Text("Use # and six letters or digits, like #39FF14") } },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(80.dp))
        Slider(
            value = value.coerceIn(range),
            onValueChange = onChange,
            valueRange = range,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = label },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SaveThemeSheet(studio: ThemeStudioState, saveLabel: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val canSave = ThemeStudioReducer.canSaveAs(studio, name)
    val note = when {
        name.isBlank() -> null
        ThemeStudioReducer.sameName(studio, name) != null -> "You have a theme with this name. Saving replaces it."
        !canSave -> "You have ${ThemeStudioReducer.MAX_CUSTOM_THEMES} saved themes, the most Radr keeps. Use an existing name to replace one."
        else -> null
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), dragHandle = null) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).navigationBarsPadding().imePadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Save theme", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) { Icon(RadrIcons.Close, contentDescription = "Cancel") }
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(ThemeTokens.MAX_LABEL_CHARS) },
                label = { Text("Theme name") },
                supportingText = note?.let { { Text(it) } },
                isError = name.isNotBlank() && !canSave,
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (canSave) onSave(name) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
            Button(onClick = { onSave(name) }, enabled = canSave, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(saveLabel) }
        }
    }
}
