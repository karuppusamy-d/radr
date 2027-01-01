package net.techbuz.ridehud.ui.saved

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.ridelog.RideJournal
import net.techbuz.ridehud.data.ridelog.RideLogEntry
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.DialogText
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.SectionHeading
import net.techbuz.ridehud.ui.components.TextWithTrailing
import net.techbuz.ridehud.core.protocol.UnitSystem

// What the rider wrote so far. Held above the Saved tab, so looking at another tab does not lose it.
data class JournalDraft(val rideId: String, val note: String, val tags: List<String>, val typedTag: String = "") {
    // A tag still in the field counts, because riders forget to press Add before Save.
    val allTags: List<String> get() = RideJournal.cleanTags(tags + typedTag)

    fun changes(ride: RideLogEntry): Boolean = RideJournal.cleanNote(note) != ride.note || allTags != ride.tags

    companion object {
        fun of(ride: RideLogEntry) = JournalDraft(ride.id, ride.note, ride.tags)

        val Saver = listSaver<JournalDraft?, String>(
            save = { draft -> draft?.let { listOf(it.rideId, it.note, it.typedTag) + it.tags }.orEmpty() },
            restore = { saved -> if (saved.isEmpty()) null else JournalDraft(saved[0], saved[1], saved.drop(3), saved[2]) },
        )
    }
}

// Closes the page, unless the rider typed more while it was saving.
internal fun JournalDraft?.afterSaving(saved: JournalDraft): JournalDraft? = takeIf { it != saved }

@Composable
internal fun RideJournalPage(
    ride: RideLogEntry,
    draft: JournalDraft,
    knownTags: List<String>,
    units: UnitSystem,
    locked: Boolean,
    contentPadding: PaddingValues,
    onDraft: (JournalDraft) -> Unit,
    onSave: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val tags = draft.tags
    val typed = draft.typedTag
    var askDiscard by rememberSaveable { mutableStateOf(false) }

    val changed = draft.changes(ride)
    val full = tags.size >= RideJournal.MAX_TAGS

    fun add(tag: String) = onDraft(draft.copy(tags = RideJournal.cleanTags(tags + tag), typedTag = ""))

    fun leave() {
        if (changed) askDiscard = true else onBack()
    }

    SavedPage(stringResource(R.string.journal_title), onBack = ::leave, contentPadding = contentPadding, modifier = modifier) {
        Text(ride.destinationLabel.ifBlank { stringResource(R.string.saved_ride_default_title) }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(rideSubtitle(context, ride, units), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (locked) Text(stringResource(R.string.ride_locked_while_riding), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)

        OutlinedTextField(
            value = draft.note,
            onValueChange = { onDraft(draft.copy(note = it.take(RideJournal.MAX_NOTE_CHARS))) },
            label = { Text(stringResource(R.string.journal_note_label)) },
            placeholder = { Text(stringResource(R.string.journal_note_hint)) },
            readOnly = locked,
            minLines = 4,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth(),
        )

        SectionHeading(stringResource(R.string.journal_tags_label))
        if (tags.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            tags.forEach { tag ->
                InputChip(
                    selected = true,
                    enabled = !locked,
                    onClick = { onDraft(draft.copy(tags = tags - tag)) },
                    label = { Text(tag) },
                    trailingIcon = { Icon(RideHudIcons.Close, contentDescription = stringResource(R.string.journal_tag_remove, tag), modifier = Modifier.size(16.dp)) },
                )
            }
        }
        if (full) {
            Text(stringResource(R.string.journal_tags_full, RideHudFormat.formatInt(RideJournal.MAX_TAGS, AppLocales.effectiveLocale(context))), style = MaterialTheme.typography.bodySmall)
        } else {
            TextWithTrailing(
                trailing = { TextButton(onClick = { add(typed) }, enabled = !locked && RideJournal.cleanTag(typed).isNotEmpty()) { Text(stringResource(R.string.journal_tag_add)) } },
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { onDraft(draft.copy(typedTag = it.take(RideJournal.MAX_TAG_CHARS + 1))) },
                    label = { Text(stringResource(R.string.journal_tag_new)) },
                    readOnly = locked,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add(typed) }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            val others = knownTags.filter { known -> tags.none { RideJournal.sameTag(it, known) } }.take(SUGGESTIONS)
            if (others.isNotEmpty()) {
                Text(stringResource(R.string.journal_tags_used), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    others.forEach { tag -> SuggestionChip(onClick = { onDraft(draft.copy(tags = RideJournal.cleanTags(tags + tag))) }, enabled = !locked, label = { Text(tag) }) }
                }
            }
        }

        Text(stringResource(R.string.journal_private), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = onSave, enabled = changed && !locked, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.journal_save))
        }
    }

    if (askDiscard) {
        DiscardChangesDialog(
            onLeave = {
                askDiscard = false
                onBack()
            },
            onKeep = { askDiscard = false },
        )
    }
}

@Composable
internal fun DiscardChangesDialog(onLeave: () -> Unit, onKeep: () -> Unit) {
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text(stringResource(R.string.journal_discard_title)) },
        text = { DialogText(stringResource(R.string.journal_discard_body)) },
        confirmButton = { Button(onClick = onKeep) { Text(stringResource(R.string.journal_discard_keep)) } },
        dismissButton = { TextButton(onClick = onLeave) { Text(stringResource(R.string.journal_discard_leave)) } },
    )
}

private const val SUGGESTIONS = 12
