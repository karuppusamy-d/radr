package net.techbuz.ridehud.ui.saved

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.packing.PackingItem
import net.techbuz.ridehud.data.packing.PackingKind
import net.techbuz.ridehud.data.packing.PackingListStore
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.ButtonLabel
import net.techbuz.ridehud.ui.components.DialogText
import net.techbuz.ridehud.ui.components.FitRow
import net.techbuz.ridehud.ui.components.GroupDivider
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.ui.components.TextWithTrailing

data class PackingActions(
    val onAdd: (PackingKind, String) -> Unit = { _, _ -> },
    val onRename: (PackingKind, id: String, String) -> Unit = { _, _, _ -> },
    val onRemove: (PackingKind, id: String) -> Unit = { _, _ -> },
    val onCheck: (PackingKind, id: String, Boolean) -> Unit = { _, _, _ -> },
    val onUncheckAll: (PackingKind) -> Unit = {},
    val onReset: (PackingKind) -> Unit = {},
    // Called when the rider closes a list they used.
    val onUsed: () -> Unit = {},
)

@Composable
internal fun packingProgress(items: List<PackingItem>): String {
    val locale = AppLocales.effectiveLocale(LocalContext.current)
    return stringResource(R.string.packing_progress, RideHudFormat.formatInt(items.count { it.checked }, locale), RideHudFormat.formatInt(items.size, locale))
}

@Composable
internal fun PackingListPage(
    kind: PackingKind,
    items: List<PackingItem>,
    locked: Boolean,
    contentPadding: PaddingValues,
    actions: PackingActions,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var typed by rememberSaveable(kind) { mutableStateOf("") }
    var editingId by rememberSaveable(kind) { mutableStateOf<String?>(null) }
    var askReset by rememberSaveable(kind) { mutableStateOf(false) }
    var used by rememberSaveable(kind) { mutableStateOf(false) }

    fun change(action: () -> Unit) {
        used = true
        action()
    }

    fun add() {
        if (locked || typed.isBlank()) return
        change { actions.onAdd(kind, typed) }
        typed = ""
    }

    SavedPage(
        title = stringResource(kind.titleRes),
        onBack = {
            onBack()
            if (used) actions.onUsed()
        },
        contentPadding = contentPadding,
        modifier = modifier,
    ) {
        Text(lockedOr(locked, packingProgress(items)), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        SurfaceGroup {
            if (items.isEmpty()) EmptyText(stringResource(R.string.packing_empty))
            items.forEachIndexed { index, item ->
                if (index > 0) GroupDivider()
                val name = item.name(context)
                RideHudListItem(
                    title = name,
                    // The whole row is the check box, so TalkBack must read it as one.
                    modifier = Modifier.semantics {
                        role = Role.Checkbox
                        toggleableState = ToggleableState(item.checked)
                    },
                    leading = { Checkbox(checked = item.checked, onCheckedChange = null, enabled = !locked, modifier = Modifier.clearAndSetSemantics {}) },
                    onClick = { change { actions.onCheck(kind, item.id, !item.checked) } }.takeUnless { locked },
                    trailing = {
                        IconButton(onClick = { editingId = item.id }, enabled = !locked) {
                            Icon(RideHudIcons.Edit, contentDescription = stringResource(R.string.packing_cd_edit, name))
                        }
                    },
                )
            }
        }
        if (items.size >= PackingListStore.MAX_ITEMS) {
            Text(stringResource(R.string.packing_full, RideHudFormat.formatInt(PackingListStore.MAX_ITEMS, AppLocales.effectiveLocale(context))), style = MaterialTheme.typography.bodySmall)
        } else {
            TextWithTrailing(
                trailing = { TextButton(onClick = ::add, enabled = !locked && typed.isNotBlank()) { Text(stringResource(R.string.journal_tag_add)) } },
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it.take(PackingListStore.MAX_LABEL_CHARS) },
                    label = { Text(stringResource(R.string.packing_new_item)) },
                    readOnly = locked,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        FitRow {
            TextButton(onClick = { change { actions.onUncheckAll(kind) } }, enabled = !locked && items.any { it.checked }) { ButtonLabel(stringResource(R.string.packing_uncheck_all)) }
            TextButton(onClick = { askReset = true }, enabled = !locked) { ButtonLabel(stringResource(R.string.packing_reset)) }
        }
    }

    items.firstOrNull { it.id == editingId }?.takeUnless { locked }?.let { item ->
        EditPackingItemDialog(
            name = item.name(context),
            onSave = {
                editingId = null
                change { actions.onRename(kind, item.id, it) }
            },
            onDelete = {
                editingId = null
                change { actions.onRemove(kind, item.id) }
            },
            onDismiss = { editingId = null },
        )
    }
    if (askReset && !locked) {
        ResetPackingListDialog(
            onReset = {
                askReset = false
                change { actions.onReset(kind) }
            },
            onDismiss = { askReset = false },
        )
    }
}

@Composable
internal fun EditPackingItemDialog(name: String, onSave: (String) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf(name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.packing_edit_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(PackingListStore.MAX_LABEL_CHARS) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        // An unchanged name is not saved, because our own items would stop following the app language.
        confirmButton = { Button(onClick = { if (text == name) onDismiss() else onSave(text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.explore_action_save)) } },
        dismissButton = { TextButton(onClick = onDelete) { Text(stringResource(R.string.packing_delete), color = MaterialTheme.colorScheme.error) } },
    )
}

@Composable
internal fun ResetPackingListDialog(onReset: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.packing_reset_title)) },
        text = { DialogText(stringResource(R.string.packing_reset_body)) },
        confirmButton = { Button(onClick = onReset) { Text(stringResource(R.string.packing_reset)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.explore_action_cancel)) } },
    )
}
