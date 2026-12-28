package net.techbuz.ridehud.ui.explore

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.map.download.MapDownloadPrompt
import net.techbuz.ridehud.data.map.download.RegionDownloadProgress
import net.techbuz.ridehud.data.map.download.RegionDownloadStatus
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.ButtonLabel
import net.techbuz.ridehud.ui.components.FitButtonPadding
import net.techbuz.ridehud.ui.components.FitRow
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.i18n.joinWithAnd

data class MapPromptActions(
    val onDownload: (List<RegionCatalogEntry>) -> Unit = {},
    val onNotNow: () -> Unit = {},
    val onNeverAsk: () -> Unit = {},
    val onManageMaps: () -> Unit = {},
    val onOpenPlans: (() -> Unit)? = null,
    val onCancelDownload: (String) -> Unit = {},
    val onResumeDownload: (String) -> Unit = {},
    val onHideDownload: (String) -> Unit = {},
    // Leaves a card about the route without an answer, so the trip and its Start button are never locked away.
    val onClose: (() -> Unit)? = null,
)

@Composable
fun MapDownloadPromptCard(prompt: MapDownloadPrompt, waitsForWifi: Boolean, actions: MapPromptActions, modifier: Modifier = Modifier) {
    Box(modifier) {
        when (prompt) {
            MapDownloadPrompt.Hidden -> Unit
            is MapDownloadPrompt.Offer -> OfferCard(prompt.entries, waitsForWifi, actions)
            is MapDownloadPrompt.RouteOffer -> RouteOfferCard(prompt, waitsForWifi, actions)
            is MapDownloadPrompt.LimitReached -> LimitCard(prompt, actions)
            is MapDownloadPrompt.InProgress -> ProgressCard(prompt.progress, actions)
        }
    }
}

@Composable
private fun OfferCard(entries: List<RegionCatalogEntry>, waitsForWifi: Boolean, actions: MapPromptActions) {
    val context = LocalContext.current
    var pickedId by rememberSaveable { mutableStateOf<String?>(null) }
    val single = entries.singleOrNull()
    val picked = single ?: entries.firstOrNull { it.regionId == pickedId }
    BottomCard {
        CardTitle(
            if (single != null) stringResource(R.string.map_prompt_offer_title_single, single.displayName)
            else stringResource(R.string.map_prompt_offer_title_multiple),
        )
        ScrollingBody {
            CardBody(stringResource(R.string.map_prompt_offer_body))
            if (single != null) {
                CardBody(sizeLine(context, single))
            } else {
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    entries.forEach { entry -> RegionChoice(entry, selected = entry == picked, onSelect = { pickedId = entry.regionId }) }
                }
            }
        }
        Button(onClick = { picked?.let { actions.onDownload(listOf(it)) } }, enabled = picked != null, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            ButtonLabel(
                if (picked != null) stringResource(R.string.map_prompt_action_download_region, picked.displayName)
                else stringResource(R.string.map_prompt_action_choose_region),
            )
        }
        if (waitsForWifi) CardBody(stringResource(R.string.map_prompt_waits_for_wifi))
        ReminderButtons(actions)
    }
}

@Composable
private fun RouteOfferCard(offer: MapDownloadPrompt.RouteOffer, waitsForWifi: Boolean, actions: MapPromptActions) {
    val context = LocalContext.current
    val rows = offer.needed + offer.possible
    val choosing = offer.possible.isNotEmpty()
    // Null until the rider changes something. A download that starts meanwhile takes room, but only the ticks that no longer fit go.
    var changed by rememberSaveable(rows.map { it.regionId }) { mutableStateOf<List<String>?>(null) }
    val ticked = (changed ?: offer.needed.map { it.regionId }).take(offer.room)
    val picked = rows.filter { it.regionId in ticked }
    BottomCard {
        CardTitle(stringResource(R.string.map_prompt_route_title), actions.onClose)
        ScrollingBody {
            CardBody(stringResource(if (choosing) R.string.map_prompt_route_choose else R.string.map_prompt_route_body))
            // The right region may be one of these, and without the hint the rider would pick a wrong one.
            offer.loading.forEach { LoadingLine(it, actions.onResumeDownload) }
            if (choosing) {
                if (offer.needsMore) CardBody(stringResource(R.string.map_prompt_route_needs_more))
                if (offer.room < rows.size) CardBody(pluralStringResource(R.plurals.map_prompt_route_room, offer.room, offer.room))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    rows.forEach { entry ->
                        val selected = entry in picked
                        RegionChoice(entry, selected, many = true, enabled = selected || picked.size < offer.room, onSelect = {
                            changed = if (selected) ticked - entry.regionId else ticked + entry.regionId
                        })
                    }
                }
            } else {
                picked.forEach { entry ->
                    Column {
                        Text(entry.displayName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                        CardBody(sizeLine(context, entry))
                    }
                }
                if (offer.needsMore) CardBody(noRoomLine(context, rows - picked.toSet()))
            }
        }
        Button(onClick = { actions.onDownload(picked) }, enabled = picked.isNotEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            ButtonLabel(
                when (picked.size) {
                    0 -> stringResource(R.string.map_prompt_action_choose_region)
                    1 -> stringResource(R.string.map_prompt_action_download_region, picked.single().displayName)
                    else -> pluralStringResource(R.plurals.map_prompt_action_download_regions, picked.size, picked.size)
                },
            )
        }
        if (waitsForWifi) CardBody(stringResource(R.string.map_prompt_waits_for_wifi))
        ReminderButtons(actions)
    }
}

@Composable
private fun LoadingLine(progress: RegionDownloadProgress, onResume: (String) -> Unit) {
    val context = LocalContext.current
    val title = progressTitle(context, progress)
    val resume = stringResource(R.string.explore_action_resume)
    // The button moves below the text where both do not fit.
    FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            CardBody(statusLine(context, progress))
        }
        if (progress.waitsForRider) {
            // Several lines can have this button, so a screen reader hears which region it is for.
            TextButton(onClick = { onResume(progress.regionId) }, modifier = Modifier.semantics { contentDescription = "$resume, $title" }) { ButtonLabel(resume) }
        }
    }
}

@Composable
private fun RegionChoice(entry: RegionCatalogEntry, selected: Boolean, onSelect: () -> Unit, many: Boolean = false, enabled: Boolean = true) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (selected) scheme.secondaryContainer else scheme.surfaceContainerHigh,
        contentColor = (if (selected) scheme.onSecondaryContainer else scheme.onSurface).let { if (enabled) it else it.copy(alpha = 0.6f) },
        border = if (selected) BorderStroke(1.dp, scheme.primary) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .then(
                    if (many) Modifier.toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onSelect() })
                    else Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
                )
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (many) Checkbox(checked = selected, onCheckedChange = null, enabled = enabled) else RadioButton(selected = selected, onClick = null)
            Column {
                Text(entry.displayName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(sizeLine(context, entry), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

// Large text or many regions must not push the buttons off the screen.
@Composable
private fun ColumnScope.ScrollingBody(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.weight(1f, fill = false).heightIn(max = 300.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)

@Composable
private fun LimitCard(limit: MapDownloadPrompt.LimitReached, actions: MapPromptActions) {
    val context = LocalContext.current
    val freeRegionQuota = limit.freeRegionQuota
    val hasPlans = actions.onOpenPlans != null
    val body = when {
        limit.routeNeedsMore && limit.routeNeeds.isEmpty() -> stringResource(R.string.map_prompt_route_needs_more)
        limit.routeNeedsMore -> noRoomLine(context, limit.routeNeeds)
        freeRegionQuota == 2 && hasPlans -> stringResource(R.string.map_prompt_limit_body_two_with_pro)
        freeRegionQuota == 2 -> stringResource(R.string.map_prompt_limit_body_two)
        hasPlans -> pluralStringResource(R.plurals.map_prompt_limit_body_with_pro, freeRegionQuota, freeRegionQuota)
        else -> pluralStringResource(R.plurals.map_prompt_limit_body, freeRegionQuota, freeRegionQuota)
    }
    BottomCard {
        CardTitle(stringResource(if (limit.aboutRoute) R.string.map_prompt_route_title else R.string.map_prompt_limit_title), actions.onClose)
        ScrollingBody { CardBody(body) }
        FitRow {
            Button(onClick = actions.onManageMaps, contentPadding = FitButtonPadding) {
                ButtonLabel(stringResource(R.string.map_prompt_action_manage_maps))
            }
            actions.onOpenPlans?.let { open ->
                OutlinedButton(onClick = open, contentPadding = FitButtonPadding) {
                    ButtonLabel(stringResource(R.string.map_prompt_action_see_pro))
                }
            }
        }
        ReminderButtons(actions)
    }
}

@Composable
private fun ProgressCard(progress: RegionDownloadProgress, actions: MapPromptActions) {
    val context = LocalContext.current
    val barModifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape)
    BottomCard {
        CardTitle(progressTitle(context, progress), actions.onClose)
        CardBody(statusLine(context, progress), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (progress.status == RegionDownloadStatus.VERIFYING || progress.status == RegionDownloadStatus.EXTRACTING) {
            LinearProgressIndicator(modifier = barModifier)
        } else {
            LinearProgressIndicator(progress = { progress.progressFraction }, modifier = barModifier, drawStopIndicator = {})
        }
        FlowRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = { actions.onCancelDownload(progress.regionId) }) {
                ButtonLabel(stringResource(R.string.explore_action_cancel))
            }
            FilledTonalButton(onClick = { actions.onHideDownload(progress.regionId) }) {
                ButtonLabel(stringResource(R.string.map_prompt_action_hide))
            }
            if (progress.waitsForRider) {
                Button(onClick = { actions.onResumeDownload(progress.regionId) }) {
                    ButtonLabel(stringResource(R.string.explore_action_resume))
                }
            }
        }
    }
}

@Composable
private fun ReminderButtons(actions: MapPromptActions) {
    FitRow {
        FilledTonalButton(onClick = actions.onNotNow, contentPadding = FitButtonPadding) {
            ButtonLabel(stringResource(R.string.map_prompt_action_not_now))
        }
        TextButton(onClick = actions.onNeverAsk, contentPadding = FitButtonPadding) {
            ButtonLabel(stringResource(R.string.map_prompt_action_dont_remind))
        }
    }
}

@Composable
private fun CardTitle(text: String, onClose: (() -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).semantics { heading() })
        if (onClose != null) IconButton(onClick = onClose) { Icon(RideHudIcons.Close, contentDescription = stringResource(R.string.common_close)) }
    }
}

@Composable
private fun CardBody(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

private val RegionDownloadProgress.waitsForRider: Boolean get() = status == RegionDownloadStatus.PAUSED || status == RegionDownloadStatus.FAILED

private fun noRoomLine(context: Context, regions: List<RegionCatalogEntry>): String =
    context.getString(R.string.map_prompt_route_no_room, joinWithAnd(context, regions.map { it.displayName }))

// The one line in the trip sheet that opens the card.
internal fun routeMapNote(context: Context, prompt: MapDownloadPrompt): String = when (prompt) {
    is MapDownloadPrompt.InProgress -> progressTitle(context, prompt.progress)
    else -> context.getString(R.string.map_prompt_route_title)
}

private fun sizeLine(context: Context, entry: RegionCatalogEntry): String =
    context.getString(
        R.string.map_prompt_size_line,
        RideHudFormat.storage(context, entry.resolvedDownloadBytes),
        RideHudFormat.storage(context, entry.resolvedInstallBytes),
    )

internal fun progressTitle(context: Context, progress: RegionDownloadProgress): String = when (progress.status) {
    RegionDownloadStatus.PAUSED -> context.getString(R.string.map_prompt_progress_paused, progress.displayName)
    RegionDownloadStatus.FAILED -> context.getString(R.string.map_prompt_progress_failed, progress.displayName)
    else -> context.getString(R.string.map_prompt_progress_downloading, progress.displayName)
}

internal fun statusLine(context: Context, progress: RegionDownloadProgress): String {
    val percent = (progress.progressFraction * 100).toInt()
    return when (progress.status) {
        RegionDownloadStatus.QUEUED ->
            context.getString(if (progress.requiresWifi) R.string.map_prompt_status_waiting_wifi else R.string.map_prompt_status_waiting_start)
        RegionDownloadStatus.PAUSED -> context.getString(R.string.map_prompt_status_paused_percent, percent)
        RegionDownloadStatus.FAILED -> progress.errorMessage ?: context.getString(R.string.map_prompt_status_failed)
        RegionDownloadStatus.VERIFYING -> context.getString(R.string.map_prompt_status_verifying)
        RegionDownloadStatus.EXTRACTING -> context.getString(R.string.map_prompt_status_extracting)
        else -> context.getString(
            R.string.map_prompt_status_progress,
            RideHudFormat.storage(context, progress.downloadedBytes),
            RideHudFormat.storage(context, progress.totalBytes),
            percent,
        )
    }
}
