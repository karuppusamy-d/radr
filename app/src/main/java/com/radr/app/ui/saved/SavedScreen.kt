package com.radr.app.ui.saved

import android.content.Context
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.radr.app.data.map.InstalledRegion
import com.radr.app.data.pins.SavedPin
import com.radr.app.data.ridelog.RideLogEntry
import com.radr.app.ui.RadrFormat
import com.radr.app.ui.components.GroupDivider
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.components.SurfaceGroup
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.UnitSystem
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class SavedTab(val title: String) { PINS("Saved Pins"), MAPS("Offline Maps"), RIDES("Ride Log") }

data class SavedActions(
    val onTab: (SavedTab) -> Unit,
    val onRouteToPin: (SavedPin) -> Unit,
    val onRemovePin: (String) -> Unit,
    val onDropPin: () -> Unit,
    val onImportGpx: () -> Unit,
    val onSelectRegion: (String) -> Unit,
    val onDeleteRegion: (String) -> Unit,
    val onImportRegion: () -> Unit,
    val onExportRide: (String) -> Unit,
    val onRemoveRide: (String) -> Unit,
    val onOpenAccount: () -> Unit,
)

// Matches the prototype's storage budget bar; imports are not blocked at this size, it is a guide only.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedScreen(
    tab: SavedTab,
    pins: List<SavedPin>,
    regions: List<InstalledRegion>,
    activeRegionName: String?,
    rides: List<RideLogEntry>,
    units: UnitSystem,
    syncLabel: String,
    actions: SavedActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    var confirmDelete by remember { mutableStateOf<String?>(null) }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Saved & Maps", fontWeight = FontWeight.SemiBold) },
            actions = { TextButton(onClick = actions.onOpenAccount) { Text(syncLabel) } },
        )
        PrimaryTabRow(selectedTabIndex = tab.ordinal) {
            SavedTab.entries.forEach { t ->
                Tab(selected = t == tab, onClick = { actions.onTab(t) }, text = { Text(t.title) })
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = contentPadding.calculateBottomPadding() + 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (tab) {
                SavedTab.PINS -> PinsTab(pins, actions)
                SavedTab.MAPS -> MapsTab(regions, activeRegionName, actions, onDelete = { confirmDelete = it })
                SavedTab.RIDES -> RidesTab(rides, units, actions)
            }
        }
    }

    confirmDelete?.let { name ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete $name?") },
            text = { Text("The offline map file is removed from this phone. You can import it again later.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    actions.onDeleteRegion(name)
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun EmptyText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(18.dp))
}

@Composable
private fun PinsTab(pins: List<SavedPin>, actions: SavedActions) {
    SurfaceGroup {
        if (pins.isEmpty()) {
            EmptyText("No saved pins yet. Long-press the Explore map, then tap the bookmark to save a destination.")
        }
        pins.forEachIndexed { index, pin ->
            if (index > 0) GroupDivider()
            val source = when (pin.source) {
                SavedPin.SOURCE_GPX -> "GPX"
                SavedPin.SOURCE_SEARCH -> "Search"
                else -> "Map pin"
            }
            RadrListItem(
                title = pin.label,
                subtitle = String.format(Locale.US, "%s | %.4f, %.4f", source, pin.latitude, pin.longitude),
                leadingIcon = RadrIcons.Bookmark,
                onClick = { actions.onRouteToPin(pin) },
                trailing = {
                    IconButton(onClick = { actions.onRemovePin(pin.id) }) {
                        Icon(RadrIcons.Trash, contentDescription = "Remove ${pin.label}", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
            )
        }
    }
    FilledTonalButton(onClick = actions.onDropPin, modifier = Modifier.fillMaxWidth()) { Text("Drop New Pin on Explore Map") }
    TextButton(onClick = actions.onImportGpx, modifier = Modifier.fillMaxWidth()) { Text("Import GPX Waypoints") }
}

// Counts cache the system may clear for us, which plain usable space leaves out.
private fun allocatableBytes(context: Context): Long = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val storage = context.getSystemService(StorageManager::class.java)
        storage.getAllocatableBytes(storage.getUuidForPath(context.filesDir))
    } else {
        StatFs(context.filesDir.path).availableBytes
    }
}.getOrDefault(0L)

@Composable
private fun MapsTab(regions: List<InstalledRegion>, activeRegionName: String?, actions: SavedActions, onDelete: (String) -> Unit) {
    val totalBytes = regions.sumOf { it.sizeBytes }
    // Regions share app storage with everything else, so the bar shows their share of what this phone can still hold.
    val context = LocalContext.current
    val freeBytes by produceState(initialValue = 0L, regions) {
        value = withContext(Dispatchers.IO) { allocatableBytes(context) }
    }
    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Offline Storage", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    if (freeBytes > 0) "${RadrFormat.storage(totalBytes)} used, ${RadrFormat.storage(freeBytes)} free" else "${RadrFormat.storage(totalBytes)} used",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            LinearProgressIndicator(
                progress = { if (totalBytes + freeBytes > 0) (totalBytes.toFloat() / (totalBytes + freeBytes)).coerceIn(0f, 1f) else 0f },
                modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                drawStopIndicator = {},
            )
            Text(
                "Maps stay on this phone for zero-signal riding. The active region renders through MapLibre and feeds the watch radar corridor.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    SurfaceGroup {
        if (regions.isEmpty()) EmptyText("No offline regions installed yet.")
        regions.forEachIndexed { index, region ->
            if (index > 0) GroupDivider()
            val active = region.fileName == activeRegionName
            RadrListItem(
                title = if (active) "${region.fileName} (Active)" else region.fileName,
                subtitle = "${RadrFormat.megabytes(region.sizeBytes)} | PMTiles v3 verified",
                leadingIcon = RadrIcons.Map,
                titleColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                onClick = { actions.onSelectRegion(region.fileName) },
                trailing = {
                    IconButton(onClick = { onDelete(region.fileName) }) {
                        Icon(RadrIcons.Trash, contentDescription = "Delete ${region.fileName}", tint = MaterialTheme.colorScheme.error)
                    }
                },
            )
        }
    }
    Button(onClick = actions.onImportRegion, modifier = Modifier.fillMaxWidth()) { Text("Import .pmtiles Region") }
}

@Composable
private fun RidesTab(rides: List<RideLogEntry>, units: UnitSystem, actions: SavedActions) {
    SurfaceGroup {
        if (rides.isEmpty()) EmptyText("No rides yet. Rides started with Start GPS are recorded here on this phone; replays are not logged.")
        rides.forEachIndexed { index, ride ->
            if (index > 0) GroupDivider()
            val profile = if (ride.riderProfile == RiderProfile.BICYCLE) "Bike" else "Moto"
            RadrListItem(
                title = ride.destinationLabel.ifBlank { "Ride" },
                subtitle = "${RadrFormat.rideDate(ride.startedAtEpochMs)} | ${RadrFormat.distance(ride.distanceMeters, units)} | ${(ride.durationSeconds + 59) / 60} min | $profile",
                leadingIcon = RadrIcons.Clock,
                trailing = {
                    TextButton(onClick = { actions.onExportRide(ride.id) }) { Text("GPX") }
                    IconButton(onClick = { actions.onRemoveRide(ride.id) }) {
                        Icon(RadrIcons.Trash, contentDescription = "Delete ride", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
            )
        }
    }
}
