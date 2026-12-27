package com.radr.app.ui.saved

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
import com.radr.app.R
import com.radr.app.data.ridelog.RideJournal
import com.radr.app.data.ridelog.RideLogEntry
import com.radr.app.i18n.AppLocales
import com.radr.app.ui.RadrFormat
import com.radr.app.ui.components.DialogText
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.TextWithTrailing
import com.radr.core.protocol.UnitSystem

private val TagsSaver = listSaver<List<String>, String>(save = { it }, restore = { it })

@Composable
internal fun RideJournalPage(
    ride: RideLogEntry,
    knownTags: List<String>,
    units: UnitSystem,
    locked: Boolean,
    contentPadding: PaddingValues,
    onSave: (note: String, tags: List<String>) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var note by rememberSaveable(ride.id) { mutableStateOf(ride.note) }
    var tags by rememberSaveable(ride.id, stateSaver = TagsSaver) { mutableStateOf(ride.tags) }
    var typed by rememberSaveable(ride.id) { mutableStateOf("") }
    var askDiscard by rememberSaveable { mutableStateOf(false) }

    // A tag still in the field counts, because riders forget to press Add before Save.
    val allTags = RideJournal.cleanTags(tags + typed)
    val changed = RideJournal.cleanNote(note) != ride.note || allTags != ride.tags
    val full = tags.size >= RideJournal.MAX_TAGS

    fun add(tag: String) {
        tags = RideJournal.cleanTags(tags + tag)
        typed = ""
    }

    fun leave() {
        if (changed) askDiscard = true else onBack()
    }

    SavedPage(stringResource(R.string.journal_title), onBack = ::leave, contentPadding = contentPadding, modifier = modifier) {
        Text(ride.destinationLabel.ifBlank { stringResource(R.string.saved_ride_default_title) }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(rideSubtitle(context, ride, units), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (locked) Text(stringResource(R.string.ride_locked_while_riding), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)

        OutlinedTextField(
            value = note,
            onValueChange = { note = it.take(RideJournal.MAX_NOTE_CHARS) },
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
                    onClick = { tags = tags - tag },
                    label = { Text(tag) },
                    trailingIcon = { Icon(RadrIcons.Close, contentDescription = stringResource(R.string.journal_tag_remove, tag), modifier = Modifier.size(16.dp)) },
                )
            }
        }
        if (full) {
            Text(stringResource(R.string.journal_tags_full, RadrFormat.formatInt(RideJournal.MAX_TAGS, AppLocales.effectiveLocale(context))), style = MaterialTheme.typography.bodySmall)
        } else {
            TextWithTrailing(
                trailing = { TextButton(onClick = { add(typed) }, enabled = !locked && RideJournal.cleanTag(typed).isNotEmpty()) { Text(stringResource(R.string.journal_tag_add)) } },
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it.take(RideJournal.MAX_TAG_CHARS + 1) },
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
                    others.forEach { tag -> SuggestionChip(onClick = { tags = RideJournal.cleanTags(tags + tag) }, enabled = !locked, label = { Text(tag) }) }
                }
            }
        }

        Text(stringResource(R.string.journal_private), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick = { onSave(RideJournal.cleanNote(note), allTags) }, enabled = changed && !locked, modifier = Modifier.fillMaxWidth()) {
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
