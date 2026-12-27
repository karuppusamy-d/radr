package net.techbuz.ridehud.ui.studio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.ThemeStudioReducer
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.data.settings.ThemeTarget
import net.techbuz.ridehud.ui.components.ButtonLabel
import net.techbuz.ridehud.ui.components.ChoiceGroup
import net.techbuz.ridehud.ui.components.DialogText
import net.techbuz.ridehud.ui.components.FitButtonPadding
import net.techbuz.ridehud.ui.components.FitRow
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.ui.components.TextWithTrailing
import net.techbuz.ridehud.ui.i18n.labelRes
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.core.protocol.WatchHudStyle

data class StudioActions(
    val onUse: (ThemeTarget, String) -> Unit,
    val onUseBoth: (String) -> Unit,
    // onSaved runs only once the theme is stored, so a failed save keeps the draft open.
    val onSaveNew: (StudioDraft, name: String, onSaved: () -> Unit) -> Unit,
    val onSaveChanges: (StudioDraft, onSaved: () -> Unit) -> Unit,
    val onDelete: (String) -> Unit,
    val onAskToUpgrade: () -> Unit,
    val onDraft: (StudioDraft?) -> Unit,
)

// Picking and looking are free. Only changing colours asks for RideHud Pro, through canEdit.
@Composable
fun StudioScreen(
    studio: ThemeStudioState,
    watch: WatchPresence,
    baseStyle: MapBaseStyle,
    hudStyle: WatchHudStyle,
    canEdit: Boolean,
    draft: StudioDraft?,
    actions: StudioActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
) {
    var target by rememberSaveable { mutableStateOf(draft?.target ?: ThemeTarget.PHONE) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }

    if (draft != null) {
        EditColoursScreen(
            draft = draft,
            studio = studio,
            hudStyle = hudStyle,
            actions = actions,
            onSaved = { key ->
                target = draft.target
                picked = key
                actions.onDraft(null)
            },
            contentPadding = contentPadding,
            modifier = modifier,
        )
    } else {
        ThemeGallery(
            studio = studio,
            watch = watch,
            baseStyle = baseStyle,
            hudStyle = hudStyle,
            canEdit = canEdit,
            target = target,
            onTarget = {
                target = it
                picked = null
            },
            picked = picked,
            onPick = { picked = it },
            actions = actions,
            contentPadding = contentPadding,
            modifier = modifier,
            onBack = onBack,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ThemeGallery(
    studio: ThemeStudioState,
    watch: WatchPresence,
    baseStyle: MapBaseStyle,
    hudStyle: WatchHudStyle,
    canEdit: Boolean,
    target: ThemeTarget,
    onTarget: (ThemeTarget) -> Unit,
    picked: String?,
    onPick: (String?) -> Unit,
    actions: StudioActions,
    contentPadding: PaddingValues,
    modifier: Modifier,
    onBack: (() -> Unit)?,
) {
    val current = studio.activeTokensFor(target)
    // A theme saved a moment ago may not be in the list yet, and a deleted one no longer is.
    val shown = picked?.let { studio.themeFor(target, it) } ?: current
    val view = GalleryView.of(studio, target, shown, watch, baseStyle)
    var wantsCompare by rememberSaveable(target, shown.id, view.canCompare) { mutableStateOf(false) }
    // A watch that comes back takes the theme, and then there is nothing left to compare.
    val comparing = wantsCompare && view.canCompare
    val onDevice = if (target == ThemeTarget.WATCH) studio.shownOnWatch ?: current else baseStyle.applyTo(current)
    var showMenu by remember { mutableStateOf(false) }
    var showFull by rememberSaveable { mutableStateOf(false) }
    var editAfterUpgrade by rememberSaveable(target, shown.id) { mutableStateOf(false) }

    fun edit() = when {
        !shown.id.startsWith(ThemeTokens.CUSTOM_PREFIX) && studio.customThemes.size >= ThemeStudioReducer.MAX_CUSTOM_THEMES -> showFull = true
        canEdit -> actions.onDraft(StudioDraft(target, shown))
        else -> {
            editAfterUpgrade = true
            actions.onAskToUpgrade()
        }
    }
    LaunchedEffect(canEdit) {
        if (canEdit && editAfterUpgrade) actions.onDraft(StudioDraft(target, shown))
    }

    val context = LocalContext.current
    Column(modifier.fillMaxSize().padding(bottom = contentPadding.calculateBottomPadding())) {
        TopAppBar(
            title = { Text(stringResource(R.string.studio_title), fontWeight = FontWeight.SemiBold) },
            navigationIcon = {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(RideHudIcons.Back, contentDescription = stringResource(R.string.common_back))
                    }
                }
            },
            actions = {
                Box {
                    IconButton(onClick = { showMenu = true }) {
                        Icon(RideHudIcons.Options, contentDescription = stringResource(R.string.common_more_options))
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.studio_use_both)) },
                            enabled = !comparing && studio.allThemes.any { it.id == shown.id },
                            onClick = {
                                showMenu = false
                                actions.onUseBoth(shown.id)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.studio_delete_theme)) },
                            enabled = !comparing && studio.customThemes.any { it.id == shown.id },
                            onClick = {
                                showMenu = false
                                actions.onDelete(shown.id)
                                onPick(null)
                            },
                        )
                    }
                }
            },
        )
        val intro = @Composable { side: Dp ->
            Column {
                ChoiceGroup(ThemeTarget.entries, target, onTarget, label = { stringResource(it.labelRes()) }, modifier = Modifier.padding(horizontal = side))
                ThemeSample(
                    target,
                    if (comparing) onDevice else shown,
                    hudStyle,
                    tag = if (comparing) stringResource(R.string.studio_in_use_now) else null,
                    modifier = Modifier.padding(start = side, end = side, top = 10.dp),
                )
                TextWithTrailing(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = side, vertical = 6.dp),
                    trailing = if (!view.canCompare) null else {
                        {
                            FilterChip(
                                selected = comparing,
                                onClick = { wantsCompare = !comparing },
                                label = {
                                    Text(
                                        stringResource(if (comparing) R.string.studio_back_to_preview else R.string.studio_compare_with_current),
                                    )
                                },
                            )
                        }
                    },
                ) {
                    Text(if (comparing) onDevice.label else shown.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        when {
                            !comparing -> view.statusText(context, shown)
                            target == ThemeTarget.WATCH && watch == WatchPresence.AWAY -> stringResource(R.string.studio_last_seen_watch)
                            target == ThemeTarget.PHONE -> stringResource(R.string.studio_on_phone_now)
                            else -> stringResource(R.string.studio_on_watch_now)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f)) {
            // On a short phone or with large text the parts above would take the room of the themes, so they scroll with them.
            // Always counts two rows of buttons: picking a theme changes their labels, which must not change the layout.
            val roomy = maxHeight >= 414.dp + 190.dp * LocalDensity.current.fontScale
            Column {
                if (roomy) intro(16.dp)
                key(target) {
                    ThemeGrid(
                        target,
                        studio,
                        hudStyle,
                        shown.id,
                        studio.keyInUse(target, baseStyle),
                        onPick = { onPick(it) },
                        Modifier.weight(1f),
                        PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        // The grid already pads 12 of the 16 dp.
                        intro = if (roomy) null else { { intro(4.dp) } },
                    )
                }
                FitRow(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), mainActionLast = true) {
                    OutlinedButton(onClick = ::edit, enabled = !comparing, contentPadding = FitButtonPadding, modifier = Modifier.heightIn(min = 48.dp)) {
                        ButtonLabel(stringResource(R.string.studio_edit_colors), RideHudIcons.Edit)
                    }
                    Button(onClick = { actions.onUse(target, shown.id) }, enabled = view.canUse && !comparing, contentPadding = FitButtonPadding, modifier = Modifier.heightIn(min = 48.dp)) {
                        ButtonLabel(stringResource(view.useLabelRes))
                    }
                }
            }
        }
    }

    if (showFull) {
        AlertDialog(
            onDismissRequest = { showFull = false },
            title = {
                Text(
                    pluralStringResource(
                        R.plurals.studio_max_themes_title,
                        ThemeStudioReducer.MAX_CUSTOM_THEMES,
                        ThemeStudioReducer.MAX_CUSTOM_THEMES,
                    ),
                )
            },
            text = { DialogText(stringResource(R.string.studio_max_themes_body)) },
            confirmButton = {
                FilledTonalButton(onClick = { showFull = false }) { Text(stringResource(R.string.studio_back_to_themes)) }
            },
        )
    }
}

// Cashew-style honor-system soft paywall: invites riders to support RideHud Pro while allowing immediate free access.
@Composable
fun StudioUpgradeDialog(
    onDismiss: () -> Unit,
    onUpgrade: (() -> Unit)?,
    onContinueWithoutUpgrading: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(RideHudIcons.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = {
            Text(stringResource(if (onUpgrade == null) R.string.studio_title else R.string.studio_upgrade_title_support))
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(R.string.studio_upgrade_body),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (onUpgrade != null) SurfaceGroup {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.studio_upgrade_includes_title), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.studio_upgrade_bullet_packs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(stringResource(R.string.studio_upgrade_bullet_studio), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(stringResource(R.string.studio_upgrade_bullet_funding), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(
                    stringResource(if (onUpgrade == null) R.string.studio_upgrade_no_store else R.string.studio_upgrade_honor_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                if (onUpgrade != null) Button(onClick = onUpgrade, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.studio_upgrade_cta))
                }
                OutlinedButton(onClick = onContinueWithoutUpgrading, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.studio_upgrade_continue))
                }
            }
        },
    )
}
