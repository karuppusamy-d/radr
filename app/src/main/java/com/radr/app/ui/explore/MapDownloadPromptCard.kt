package com.radr.app.ui.explore

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.radr.app.R
import com.radr.app.data.map.catalog.RegionCatalogEntry
import com.radr.app.data.map.download.MapDownloadPrompt
import com.radr.app.data.map.download.RegionDownloadProgress
import com.radr.app.data.map.download.RegionDownloadStatus
import com.radr.app.ui.RadrFormat

data class MapPromptActions(
    val onDownload: (RegionCatalogEntry) -> Unit = {},
    val onNotNow: () -> Unit = {},
    val onNeverAsk: () -> Unit = {},
    val onManageMaps: () -> Unit = {},
    val onOpenPlans: (() -> Unit)? = null,
    val onCancelDownload: (String) -> Unit = {},
    val onResumeDownload: (String) -> Unit = {},
    val onHideDownload: (String) -> Unit = {},
)

@Composable
fun MapDownloadPromptCard(prompt: MapDownloadPrompt, waitsForWifi: Boolean, actions: MapPromptActions, modifier: Modifier = Modifier) {
    Box(modifier) {
        when (prompt) {
            MapDownloadPrompt.Hidden -> Unit
            is MapDownloadPrompt.Offer -> OfferCard(prompt.entries, waitsForWifi, actions)
            is MapDownloadPrompt.LimitReached -> LimitCard(prompt.freeRegionQuota, actions)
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
        CardBody(stringResource(R.string.map_prompt_offer_body))
        if (single != null) {
            CardBody(sizeLine(context, single))
        } else {
            // Large text or many matches must not push the buttons off the screen.
            Column(
                modifier = Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                entries.forEach { entry -> RegionChoice(entry, selected = entry == picked, onSelect = { pickedId = entry.regionId }) }
            }
        }
        Button(onClick = { picked?.let(actions.onDownload) }, enabled = picked != null, modifier = Modifier.fillMaxWidth()) {
            Text(
                if (picked != null) stringResource(R.string.map_prompt_action_download_region, picked.displayName)
                else stringResource(R.string.map_prompt_action_choose_region),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (waitsForWifi) CardBody(stringResource(R.string.map_prompt_waits_for_wifi))
        ReminderButtons(actions)
    }
}

@Composable
private fun RegionChoice(entry: RegionCatalogEntry, selected: Boolean, onSelect: () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (selected) scheme.secondaryContainer else scheme.surfaceContainerHigh,
        contentColor = if (selected) scheme.onSecondaryContainer else scheme.onSurface,
        border = if (selected) BorderStroke(1.dp, scheme.primary) else null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            RadioButton(selected = selected, onClick = null)
            Column {
                Text(entry.displayName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(sizeLine(context, entry), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun LimitCard(freeRegionQuota: Int, actions: MapPromptActions) {
    val hasPlans = actions.onOpenPlans != null
    val body = when {
        freeRegionQuota == 2 && hasPlans -> stringResource(R.string.map_prompt_limit_body_two_with_pro)
        freeRegionQuota == 2 -> stringResource(R.string.map_prompt_limit_body_two)
        hasPlans -> pluralStringResource(R.plurals.map_prompt_limit_body_with_pro, freeRegionQuota, freeRegionQuota)
        else -> pluralStringResource(R.plurals.map_prompt_limit_body, freeRegionQuota, freeRegionQuota)
    }
    BottomCard {
        CardTitle(stringResource(R.string.map_prompt_limit_title))
        CardBody(body)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = actions.onManageMaps, modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.map_prompt_action_manage_maps), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            actions.onOpenPlans?.let { open ->
                OutlinedButton(onClick = open, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.map_prompt_action_see_pro), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        ReminderButtons(actions)
    }
}

@Composable
private fun ProgressCard(progress: RegionDownloadProgress, actions: MapPromptActions) {
    val context = LocalContext.current
    val stopped = progress.status == RegionDownloadStatus.PAUSED || progress.status == RegionDownloadStatus.FAILED
    val barModifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape)
    BottomCard {
        CardTitle(progressTitle(context, progress))
        CardBody(statusLine(context, progress), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (progress.status == RegionDownloadStatus.VERIFYING || progress.status == RegionDownloadStatus.EXTRACTING) {
            LinearProgressIndicator(modifier = barModifier)
        } else {
            LinearProgressIndicator(progress = { progress.progressFraction }, modifier = barModifier, drawStopIndicator = {})
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = { actions.onCancelDownload(progress.regionId) }) {
                Text(stringResource(R.string.explore_action_cancel), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            FilledTonalButton(onClick = { actions.onHideDownload(progress.regionId) }) {
                Text(stringResource(R.string.map_prompt_action_hide), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (stopped) {
                Button(onClick = { actions.onResumeDownload(progress.regionId) }) {
                    Text(stringResource(R.string.explore_action_resume), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ReminderButtons(actions: MapPromptActions) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = actions.onNotNow, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.map_prompt_action_not_now), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = actions.onNeverAsk, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.map_prompt_action_dont_remind), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun CardTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
}

@Composable
private fun CardBody(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

private fun sizeLine(context: Context, entry: RegionCatalogEntry): String =
    context.getString(
        R.string.map_prompt_size_line,
        RadrFormat.storage(context, entry.resolvedDownloadBytes),
        RadrFormat.storage(context, entry.resolvedInstallBytes),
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
            RadrFormat.storage(context, progress.downloadedBytes),
            RadrFormat.storage(context, progress.totalBytes),
            percent,
        )
    }
}
