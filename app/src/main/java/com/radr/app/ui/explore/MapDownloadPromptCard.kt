package com.radr.app.ui.explore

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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
    var pickedId by rememberSaveable { mutableStateOf<String?>(null) }
    val single = entries.singleOrNull()
    val picked = single ?: entries.firstOrNull { it.regionId == pickedId }
    BottomCard {
        CardTitle(if (single != null) "Download ${single.displayName} for offline rides?" else "Which region do you want offline?")
        CardBody("You're on the online map now. A download keeps the map, directions and search working without signal.")
        if (single != null) {
            CardBody(sizeLine(single))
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
            Text(if (picked != null) "Download ${picked.displayName}" else "Choose a region")
        }
        if (waitsForWifi) CardBody("You're on mobile data, so this waits for Wi-Fi.")
        ReminderButtons(actions)
    }
}

@Composable
private fun RegionChoice(entry: RegionCatalogEntry, selected: Boolean, onSelect: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(16.dp),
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
                Text(sizeLine(entry), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun LimitCard(freeRegionQuota: Int, actions: MapPromptActions) {
    val used = if (freeRegionQuota == 2) "both of your free regions" else "all $freeRegionQuota of your free regions"
    val upgrade = if (actions.onOpenPlans != null) ", or get unlimited regions with Radr Pro" else ""
    BottomCard {
        CardTitle("No offline map for this area")
        CardBody("You've used $used. Delete one to make room$upgrade. The online map keeps working here.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = actions.onManageMaps, modifier = Modifier.weight(1f)) { Text("Manage maps") }
            actions.onOpenPlans?.let { open ->
                OutlinedButton(onClick = open, modifier = Modifier.weight(1f)) { Text("See Radr Pro") }
            }
        }
        ReminderButtons(actions)
    }
}

@Composable
private fun ProgressCard(progress: RegionDownloadProgress, actions: MapPromptActions) {
    val stopped = progress.status == RegionDownloadStatus.PAUSED || progress.status == RegionDownloadStatus.FAILED
    val barModifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape)
    BottomCard {
        CardTitle(progressTitle(progress))
        CardBody(statusLine(progress), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (progress.status == RegionDownloadStatus.VERIFYING || progress.status == RegionDownloadStatus.EXTRACTING) {
            LinearProgressIndicator(modifier = barModifier)
        } else {
            LinearProgressIndicator(progress = { progress.progressFraction }, modifier = barModifier, drawStopIndicator = {})
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = { actions.onCancelDownload(progress.regionId) }) { Text("Cancel") }
            FilledTonalButton(onClick = { actions.onHideDownload(progress.regionId) }) { Text("Hide") }
            if (stopped) Button(onClick = { actions.onResumeDownload(progress.regionId) }) { Text("Resume") }
        }
    }
}

@Composable
private fun ReminderButtons(actions: MapPromptActions) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = actions.onNotNow, modifier = Modifier.weight(1f)) { Text("Not now") }
        TextButton(onClick = actions.onNeverAsk, modifier = Modifier.weight(1f)) { Text("Don't remind me") }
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

private fun sizeLine(entry: RegionCatalogEntry): String =
    "${RadrFormat.storage(entry.resolvedDownloadBytes)} download, ${RadrFormat.storage(entry.resolvedInstallBytes)} on your phone"

internal fun progressTitle(progress: RegionDownloadProgress): String = when (progress.status) {
    RegionDownloadStatus.PAUSED -> "${progress.displayName} download is paused"
    RegionDownloadStatus.FAILED -> "${progress.displayName} did not download"
    else -> "Downloading ${progress.displayName}"
}

internal fun statusLine(progress: RegionDownloadProgress): String {
    val percent = (progress.progressFraction * 100).toInt()
    return when (progress.status) {
        RegionDownloadStatus.QUEUED ->
            if (progress.requiresWifi) "Waiting for Wi-Fi. It starts by itself." else "Waiting to start. It starts by itself."
        RegionDownloadStatus.PAUSED -> "Paused at $percent%"
        RegionDownloadStatus.FAILED -> progress.errorMessage ?: "Download failed"
        RegionDownloadStatus.VERIFYING -> "Checking the download..."
        RegionDownloadStatus.EXTRACTING -> "Getting directions and search ready..."
        else -> "${RadrFormat.storage(progress.downloadedBytes)} of ${RadrFormat.storage(progress.totalBytes)} ($percent%)"
    }
}
