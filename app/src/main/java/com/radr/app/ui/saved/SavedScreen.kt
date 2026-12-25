package com.radr.app.ui.saved

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.radr.app.data.pins.PinRole
import com.radr.app.data.pins.SavedPin
import com.radr.app.data.pins.SavedPlaceList
import com.radr.app.data.ridelog.RideLogEntry
import com.radr.app.ui.RadrFormat
import com.radr.app.ui.components.GroupDivider
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.SurfaceGroup
import com.radr.app.ui.components.SyncBadge
import com.radr.app.ui.components.SyncTone
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.UnitSystem
import java.util.Locale

enum class SavedTab(val title: String) { PLACES("Places"), RIDES("Ride Log") }

data class SavedActions(
    val onTab: (SavedTab) -> Unit,
    val onOpenPin: (SavedPin) -> Unit,
    val onRouteToPin: (SavedPin) -> Unit,
    val onSetPinRole: (String, PinRole) -> Unit,
    val onMovePinToList: (String, String) -> Unit,
    val onCreateList: (String) -> Unit,
    val onDeleteList: (String) -> Unit,
    val onRemovePin: (String) -> Unit,
    val onDropPin: () -> Unit,
    val onImportGpx: () -> Unit,
    val onExportRide: (String) -> Unit,
    val onRemoveRide: (String) -> Unit,
    val onOpenAccount: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedScreen(
    tab: SavedTab,
    pins: List<SavedPin>,
    placeLists: List<SavedPlaceList>,
    homePin: SavedPin?,
    workPin: SavedPin?,
    rides: List<RideLogEntry>,
    units: UnitSystem,
    syncLabel: String,
    actions: SavedActions,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("Saved", fontWeight = FontWeight.SemiBold) },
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
                SavedTab.PLACES -> PlacesTab(pins, placeLists, homePin, workPin, actions)
                SavedTab.RIDES -> RidesTab(rides, units, actions)
            }
        }
    }
}

@Composable
private fun EmptyText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(18.dp))
}

@Composable
private fun PlacesTab(
    pins: List<SavedPin>,
    placeLists: List<SavedPlaceList>,
    homePin: SavedPin?,
    workPin: SavedPin?,
    actions: SavedActions,
) {
    var selectedListId by rememberSaveable { mutableStateOf<String?>(null) }
    var showCreateList by rememberSaveable { mutableStateOf(false) }
    var managingPin by remember { mutableStateOf<SavedPin?>(null) }
    val listById = remember(placeLists) { placeLists.associateBy { it.id } }
    val activeSelectedList = selectedListId?.let { listById[it] }
    val filteredPins = remember(pins, activeSelectedList) {
        if (activeSelectedList == null) pins else pins.filter { it.listId == activeSelectedList.id }
    }

    SectionHeading("Pinned Shortcuts")
    SurfaceGroup {
        RadrListItem(
            title = "Home",
            subtitle = homePin?.label ?: "Not set - long-press map or tap a saved place to pin",
            leadingIcon = RadrIcons.Home,
            titleColor = if (homePin != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            onClick = { if (homePin != null) actions.onOpenPin(homePin) else actions.onDropPin() },
            trailing = {
                if (homePin != null) {
                    IconButton(onClick = { actions.onSetPinRole(homePin.id, PinRole.NONE) }) {
                        Icon(RadrIcons.Close, contentDescription = "Unpin Home", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
        )
        GroupDivider()
        RadrListItem(
            title = "Work",
            subtitle = workPin?.label ?: "Not set - long-press map or tap a saved place to pin",
            leadingIcon = RadrIcons.Briefcase,
            titleColor = if (workPin != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            onClick = { if (workPin != null) actions.onOpenPin(workPin) else actions.onDropPin() },
            trailing = {
                if (workPin != null) {
                    IconButton(onClick = { actions.onSetPinRole(workPin.id, PinRole.NONE) }) {
                        Icon(RadrIcons.Close, contentDescription = "Unpin Work", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SectionHeading("Lists")
        TextButton(onClick = { showCreateList = true }) { Text("+ New List") }
    }

    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = activeSelectedList == null,
            onClick = { selectedListId = null },
            label = { Text("All (${pins.size})") },
        )
        placeLists.forEach { list ->
            val count = pins.count { it.listId == list.id }
            FilterChip(
                selected = activeSelectedList?.id == list.id,
                onClick = { selectedListId = if (activeSelectedList?.id == list.id) null else list.id },
                leadingIcon = { Icon(RadrIcons.Folder, contentDescription = null, modifier = Modifier.size(15.dp)) },
                label = { Text("${list.name} ($count)") },
            )
        }
    }

    if (activeSelectedList != null && !activeSelectedList.builtIn) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = {
                actions.onDeleteList(activeSelectedList.id)
                selectedListId = null
            }) {
                Text("Delete \"${activeSelectedList.name}\"", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    SurfaceGroup {
        if (filteredPins.isEmpty()) {
            EmptyText(
                if (activeSelectedList == null) {
                    "No saved places yet. Tap a place on the Explore map, then tap the bookmark to save it."
                } else {
                    "No places in ${activeSelectedList.name} yet."
                },
            )
        }
        filteredPins.forEachIndexed { index, pin ->
            if (index > 0) GroupDivider()
            val listName = listById[pin.listId]?.name ?: "Favorites"
            val source = when (pin.source) {
                SavedPin.SOURCE_GPX -> "GPX"
                SavedPin.SOURCE_SEARCH -> "Search"
                else -> "Map"
            }
            val icon = when (pin.role) {
                PinRole.HOME -> RadrIcons.Home
                PinRole.WORK -> RadrIcons.Briefcase
                PinRole.NONE -> RadrIcons.Bookmark
            }
            RadrListItem(
                title = pin.label,
                subtitle = String.format(Locale.US, "%s | %s | %.4f, %.4f", listName, source, pin.latitude, pin.longitude),
                leadingIcon = icon,
                onClick = { actions.onOpenPin(pin) },
                trailing = {
                    if (pin.role == PinRole.HOME) SyncBadge("Home", SyncTone.OK)
                    if (pin.role == PinRole.WORK) SyncBadge("Work", SyncTone.OK)
                    TextButton(onClick = { managingPin = pin }) { Text("Edit") }
                },
            )
        }
    }

    FilledTonalButton(onClick = actions.onDropPin, modifier = Modifier.fillMaxWidth()) { Text("Drop New Pin on Explore Map") }
    TextButton(onClick = actions.onImportGpx, modifier = Modifier.fillMaxWidth()) { Text("Import GPX Waypoints") }

    if (showCreateList) {
        CreateListDialog(
            onDismiss = { showCreateList = false },
            onCreate = { name ->
                showCreateList = false
                actions.onCreateList(name)
            },
        )
    }

    managingPin?.let { pin ->
        ManagePlaceDialog(
            pin = pin,
            lists = placeLists,
            onDismiss = { managingPin = null },
            onRoute = {
                managingPin = null
                actions.onRouteToPin(pin)
            },
            onSetRole = { role ->
                managingPin = null
                actions.onSetPinRole(pin.id, role)
            },
            onMoveToList = { listId ->
                managingPin = null
                actions.onMovePinToList(pin.id, listId)
            },
            onDelete = {
                managingPin = null
                actions.onRemovePin(pin.id)
            },
        )
    }
}

@Composable
private fun CreateListDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Place List") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(40) },
                label = { Text("List name") },
                placeholder = { Text("Mountain Passes, Coffee Stops...") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(onClick = { onCreate(name.trim()) }, enabled = name.isNotBlank()) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ManagePlaceDialog(
    pin: SavedPin,
    lists: List<SavedPlaceList>,
    onDismiss: () -> Unit,
    onRoute: () -> Unit,
    onSetRole: (PinRole) -> Unit,
    onMoveToList: (String) -> Unit,
    onDelete: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pin.label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Pin shortcut", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = pin.role == PinRole.HOME,
                        onClick = { onSetRole(if (pin.role == PinRole.HOME) PinRole.NONE else PinRole.HOME) },
                        leadingIcon = { Icon(RadrIcons.Home, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text(if (pin.role == PinRole.HOME) "Unpin Home" else "Pin Home") },
                    )
                    FilterChip(
                        selected = pin.role == PinRole.WORK,
                        onClick = { onSetRole(if (pin.role == PinRole.WORK) PinRole.NONE else PinRole.WORK) },
                        leadingIcon = { Icon(RadrIcons.Briefcase, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text(if (pin.role == PinRole.WORK) "Unpin Work" else "Pin Work") },
                    )
                }
                Text("Move to list", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    lists.forEach { list ->
                        FilterChip(
                            selected = pin.listId == list.id,
                            onClick = { onMoveToList(list.id) },
                            label = { Text(list.name) },
                        )
                    }
                }
                OutlinedButton(onClick = onRoute, modifier = Modifier.fillMaxWidth()) { Text("Route Here") }
            }
        },
        confirmButton = {
            TextButton(onClick = onDelete) { Text("Delete Place", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
    )
}

@Composable
private fun RidesTab(rides: List<RideLogEntry>, units: UnitSystem, actions: SavedActions) {
    SurfaceGroup {
        if (rides.isEmpty()) EmptyText("No rides yet. Rides started with Start Navigation are recorded here on this phone; replays are not logged.")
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
