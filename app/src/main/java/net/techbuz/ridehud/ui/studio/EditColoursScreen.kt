package net.techbuz.ridehud.ui.studio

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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.settings.ThemeStudioReducer
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.data.settings.ThemeTarget
import net.techbuz.ridehud.ui.components.ButtonLabel
import net.techbuz.ridehud.ui.components.DialogText
import net.techbuz.ridehud.ui.components.FitButtonPadding
import net.techbuz.ridehud.ui.components.FitRow
import net.techbuz.ridehud.ui.components.GroupDivider
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.SectionHeading
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.ui.components.SwatchDot
import net.techbuz.ridehud.ui.components.TextWithTrailing
import net.techbuz.ridehud.core.protocol.SidecarColors
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.core.protocol.WatchHudStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditColoursScreen(
    draft: StudioDraft,
    studio: ThemeStudioState,
    hudStyle: WatchHudStyle,
    actions: StudioActions,
    onSaved: (key: String) -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    var open by rememberSaveable { mutableStateOf<TokenField?>(TokenField.GLOW) }
    // What the rider typed while it is not a color yet. It never reaches the draft.
    var unfinishedCode by rememberSaveable { mutableStateOf<String?>(null) }
    var askDiscard by rememberSaveable { mutableStateOf(false) }
    var askName by rememberSaveable { mutableStateOf(false) }

    fun change(tokens: ThemeTokens) {
        unfinishedCode = null
        actions.onDraft(draft.copy(tokens = tokens))
    }
    fun leave() = if (draft.isChanged || unfinishedCode != null) askDiscard = true else actions.onDraft(null)
    BackHandler(onBack = ::leave)

    // The Turn HUD only uses the accent, so every other color is shown on the radar while it is edited.
    val unseen = draft.target == ThemeTarget.WATCH && hudStyle == WatchHudStyle.TURN_ONLY && open != null && open != TokenField.HUD

    Column(modifier.fillMaxSize().padding(bottom = contentPadding.calculateBottomPadding()).imePadding()) {
        TopAppBar(
            title = { Text(stringResource(R.string.studio_edit_colors), fontWeight = FontWeight.SemiBold) },
            navigationIcon = {
                IconButton(onClick = ::leave) {
                    Icon(RideHudIcons.Back, contentDescription = stringResource(R.string.common_back))
                }
            },
            actions = {
                TextButton(onClick = { change(draft.base) }, enabled = draft.isChanged || unfinishedCode != null) {
                    Text(stringResource(R.string.common_reset))
                }
            },
        )
        ThemeSample(
            draft.target,
            draft.preview,
            if (unseen) WatchHudStyle.CHASE_RADAR_3D else hudStyle,
            tag = stringResource(if (unseen) R.string.studio_shown_on_radar else R.string.studio_your_changes),
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                stringResource(
                    if (draft.isOwnTheme) R.string.studio_editing_theme else R.string.studio_based_on_theme,
                    draft.base.label,
                ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                stringResource(
                    if (draft.target == ThemeTarget.PHONE) R.string.studio_edit_hint_phone else R.string.studio_edit_hint_watch,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            tokenGroups(draft.target).forEach { group ->
                SectionHeading(stringResource(group.titleRes))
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
        FitRow(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), mainActionLast = true) {
            val ready = unfinishedCode == null
            val button = Modifier.heightIn(min = 48.dp)
            if (draft.isOwnTheme) {
                OutlinedButton(onClick = { askName = true }, enabled = ready, contentPadding = FitButtonPadding, modifier = button) {
                    ButtonLabel(stringResource(R.string.studio_save_as_new))
                }
                Button(
                    onClick = {
                        actions.onSaveChanges(draft) { onSaved(draft.base.id) }
                    },
                    enabled = ready && draft.isChanged,
                    contentPadding = FitButtonPadding,
                    modifier = button,
                ) { ButtonLabel(stringResource(R.string.studio_save_changes)) }
            } else {
                Button(onClick = { askName = true }, enabled = ready, modifier = button) {
                    ButtonLabel(stringResource(R.string.studio_save_as_new_theme))
                }
            }
        }
    }

    if (askName) {
        SaveThemeSheet(
            studio = studio,
            saveLabel = stringResource(
                if (draft.target == ThemeTarget.PHONE) R.string.studio_save_and_use_phone else R.string.studio_save_and_use_watch,
            ),
            onSave = { name ->
                askName = false
                val key = ThemeStudioReducer.keyFor(studio, name)
                actions.onSaveNew(draft, name) { onSaved(key) }
            },
            onDismiss = { askName = false },
        )
    }
    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text(stringResource(R.string.studio_discard_title)) },
            text = { DialogText(stringResource(R.string.studio_discard_body)) },
            confirmButton = { Button(onClick = { askDiscard = false }) { Text(stringResource(R.string.studio_keep_editing)) } },
            dismissButton = { TextButton(onClick = { actions.onDraft(null) }) { Text(stringResource(R.string.studio_discard)) } },
        )
    }
}

@Composable
private fun ColourRow(spec: TokenRowSpec, hex: String, expanded: Boolean, onClick: () -> Unit) {
    val clickLabel = stringResource(if (expanded) R.string.studio_row_close else R.string.studio_row_change_color)
    val stateLabel = stringResource(if (expanded) R.string.studio_row_state_open else R.string.studio_row_state_closed)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = clickLabel, onClick = onClick)
            .semantics { stateDescription = stateLabel }
            .heightIn(min = 52.dp)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TextWithTrailing(
            modifier = Modifier.weight(1f),
            trailing = { Text(hex, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        ) { Text(stringResource(spec.labelRes), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold) }
        val square = MaterialTheme.shapes.small
        Box(Modifier.size(28.dp).clip(square).background(hexColor(hex)).border(1.dp, MaterialTheme.colorScheme.outline, square))
    }
}

@Composable
private fun ColourControls(spec: TokenRowSpec, tokens: ThemeTokens, unfinishedCode: String?, onCode: (String?) -> Unit, onChange: (ThemeTokens) -> Unit) {
    val hex = TokenAccess.color(tokens, spec.field)
    val rowLabel = stringResource(spec.labelRes)
    // Grays have no hue and black has no strength, so the sliders remember where the rider left them.
    var slid by remember(spec.field) { mutableStateOf(Hsv.of(hex)) }
    val hsv = if (slid.toHex() == hex) slid else Hsv.of(hex)
    fun use(colour: String) = onChange(TokenAccess.withColor(tokens, spec.field, colour))
    fun slide(next: Hsv) {
        slid = next
        use(next.toHex())
    }

    Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth()) {
            QUICK_COLOURS.forEach { (colour, nameRes) ->
                val colorCd = stringResource(R.string.studio_use_color_for, stringResource(nameRes), rowLabel)
                Box(
                    Modifier.weight(1f).height(48.dp).clip(CircleShape).clickable { use(colour) }.semantics { contentDescription = colorCd },
                    contentAlignment = Alignment.Center,
                ) { SwatchDot(hexColor(colour), size = 30, selected = colour == hex) }
            }
        }
        LabeledSlider(stringResource(R.string.studio_slider_hue), hsv.hue, 0f..360f) { slide(hsv.copy(hue = it)) }
        LabeledSlider(stringResource(R.string.studio_slider_strength), hsv.strength, 0f..1f) { slide(hsv.copy(strength = it)) }
        LabeledSlider(stringResource(R.string.studio_slider_brightness), hsv.brightness, 0f..1f) { slide(hsv.copy(brightness = it)) }
        spec.slider?.let { slider ->
            val layer = TokenAccess.layer(tokens, spec.field)!!
            LabeledSlider(stringResource(slider.labelRes), if (slider.isWidth) layer.width else layer.opacity, slider.min..slider.max) {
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
            label = { Text(stringResource(R.string.studio_color_code_label)) },
            isError = unfinishedCode != null,
            supportingText = unfinishedCode?.let { { Text(stringResource(R.string.studio_color_code_hint)) } },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
    }
}

@Composable
private fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 80.dp, max = 132.dp),
        )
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
        ThemeStudioReducer.sameName(studio, name) != null -> stringResource(R.string.studio_save_replaces_existing)
        !canSave -> pluralStringResource(
            R.plurals.studio_save_max_themes_note,
            ThemeStudioReducer.MAX_CUSTOM_THEMES,
            ThemeStudioReducer.MAX_CUSTOM_THEMES,
        )
        else -> null
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), dragHandle = null) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).navigationBarsPadding().imePadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.studio_save_theme_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = onDismiss) {
                    Icon(RideHudIcons.Close, contentDescription = stringResource(R.string.common_cancel))
                }
            }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(ThemeTokens.MAX_LABEL_CHARS) },
                label = { Text(stringResource(R.string.studio_theme_name_label)) },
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
