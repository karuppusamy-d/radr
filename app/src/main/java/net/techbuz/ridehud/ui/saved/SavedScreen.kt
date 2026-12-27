package net.techbuz.ridehud.ui.saved

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.trips.TripTemplate
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.packing.PackingKind
import net.techbuz.ridehud.data.packing.PackingLists
import net.techbuz.ridehud.data.pins.PinRole
import net.techbuz.ridehud.data.pins.SavedPin
import net.techbuz.ridehud.data.pins.SavedPlaceList
import net.techbuz.ridehud.data.ridelog.RideJournal
import net.techbuz.ridehud.data.ridelog.RideLogEntry
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.ButtonLabel
import net.techbuz.ridehud.ui.components.GroupDivider
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.SectionHeading
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.ui.components.SyncBadge
import net.techbuz.ridehud.ui.components.SyncTone
import net.techbuz.ridehud.ui.i18n.displayName
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.UnitSystem
import java.util.Locale

enum class SavedTab(@StringRes val titleRes: Int) { PLACES(R.string.saved_tab_places), RIDES(R.string.saved_tab_rides), TRIPS(R.string.saved_tab_trips) }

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
    // Called once the rider is done with a recap.
    val onRecapSeen: () -> Unit = {},
    // Null closes the journal.
    val onJournalDraft: (JournalDraft?) -> Unit = {},
    val onSaveJournal: (JournalDraft) -> Unit = {},
    val packing: PackingActions = PackingActions(),
    val templates: TemplateActions = TemplateActions(),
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
    ridesDroppedThrough: Long? = null,
    journalDraft: JournalDraft? = null,
    packingLists: PackingLists = PackingLists(),
    templates: List<TripTemplate> = emptyList(),
    entitlement: EntitlementState = EntitlementState(RideHudTier.FREE, DistributionChannel.FOSS, billingAvailable = false),
    // While moving on a ride, nothing new opens. A page that is already open stays readable.
    locked: Boolean = false,
) {
    // Kept above the pages, so the list is as the rider left it when they come back.
    val listScroll = rememberScrollState()
    var chosenTag by rememberSaveable { mutableStateOf<String?>(null) }
    var showRecap by rememberSaveable { mutableStateOf(false) }
    if (showRecap) {
        SavedPage(
            title = stringResource(R.string.recap_title),
            onBack = {
                showRecap = false
                actions.onRecapSeen()
            },
            contentPadding = contentPadding,
            modifier = modifier,
        ) { RideRecapPage(rides, ridesDroppedThrough, units) }
        return
    }
    val journalRide = journalDraft?.let { draft -> rides.firstOrNull { it.id == draft.rideId } }
    if (journalDraft != null && journalRide != null) {
        RideJournalPage(
            ride = journalRide,
            draft = journalDraft,
            knownTags = remember(rides) { RideJournal.tagsOf(rides) },
            units = units,
            locked = locked,
            contentPadding = contentPadding,
            onDraft = actions.onJournalDraft,
            onSave = { actions.onSaveJournal(journalDraft) },
            onBack = { actions.onJournalDraft(null) },
            modifier = modifier,
        )
        return
    }
    var packingKind by rememberSaveable { mutableStateOf<PackingKind?>(null) }
    packingKind?.let { kind ->
        PackingListPage(kind, packingLists.of(kind), locked, contentPadding, actions.packing, onBack = { packingKind = null }, modifier = modifier)
        return
    }
    var templateId by rememberSaveable { mutableStateOf<String?>(null) }
    templates.firstOrNull { it.id == templateId }?.let { template ->
        TripTemplatePage(template, entitlement, entitlement.mayAddTemplate(templates.size), locked, contentPadding, actions.templates, onBack = { templateId = null }, modifier = modifier)
        return
    }
    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.saved_title), fontWeight = FontWeight.SemiBold) },
            actions = { TextButton(onClick = actions.onOpenAccount) { Text(syncLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        )
        // Equal tabs that fill the width, and scroll only when large text needs more room.
        BoxWithConstraints {
            PrimaryScrollableTabRow(selectedTabIndex = tab.ordinal, edgePadding = 0.dp, minTabWidth = maxWidth / SavedTab.entries.size) {
                SavedTab.entries.forEach { t ->
                    // The tab centers its label. Centering inside the unbounded width of a scrolling row would round the line edges by many pixels.
                    Tab(selected = t == tab, onClick = { actions.onTab(t) }, text = { Text(stringResource(t.titleRes), textAlign = TextAlign.Start) })
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(listScroll)
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = contentPadding.calculateBottomPadding() + 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when (tab) {
                SavedTab.PLACES -> PlacesTab(pins, placeLists, homePin, workPin, actions)
                SavedTab.RIDES -> RidesTab(rides, units, locked, actions, chosenTag, onTag = { chosenTag = it }, onOpenRecap = { showRecap = true }, onOpenJournal = { actions.onJournalDraft(JournalDraft.of(it)) })
                SavedTab.TRIPS -> {
                    TemplatesSection(templates, entitlement, locked, actions.templates.onOpenPlans, onOpen = { templateId = it.id })
                    PackingSection(packingLists, locked, onOpenPacking = { packingKind = it })
                }
            }
        }
    }
}

// A page inside the Saved tab, with its own way back to the lists.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SavedPage(title: String, onBack: () -> Unit, contentPadding: PaddingValues, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    BackHandler(onBack = onBack)
    Column(modifier = modifier.fillMaxSize().imePadding()) {
        TopAppBar(
            title = { Text(title, fontWeight = FontWeight.SemiBold) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(RideHudIcons.Back, contentDescription = stringResource(R.string.common_back)) } },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = contentPadding.calculateBottomPadding() + 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) { content() }
    }
}

// Explains why a row does nothing, in the words the ride menu already uses.
@Composable
internal fun lockedOr(locked: Boolean, subtitle: String): String = if (locked) stringResource(R.string.ride_locked_while_riding) else subtitle

@Composable
internal fun EmptyText(text: String) {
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

    SectionHeading(stringResource(R.string.saved_section_shortcuts))
    SurfaceGroup {
        RideHudListItem(
            title = stringResource(R.string.explore_role_home),
            subtitle = homePin?.label ?: stringResource(R.string.saved_shortcut_unset),
            leadingIcon = RideHudIcons.Home,
            titleColor = if (homePin != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            onClick = { if (homePin != null) actions.onOpenPin(homePin) else actions.onDropPin() },
            trailing = {
                if (homePin != null) {
                    IconButton(onClick = { actions.onSetPinRole(homePin.id, PinRole.NONE) }) {
                        Icon(RideHudIcons.Close, contentDescription = stringResource(R.string.saved_action_unpin_home), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
        )
        GroupDivider()
        RideHudListItem(
            title = stringResource(R.string.explore_role_work),
            subtitle = workPin?.label ?: stringResource(R.string.saved_shortcut_unset),
            leadingIcon = RideHudIcons.Briefcase,
            titleColor = if (workPin != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            onClick = { if (workPin != null) actions.onOpenPin(workPin) else actions.onDropPin() },
            trailing = {
                if (workPin != null) {
                    IconButton(onClick = { actions.onSetPinRole(workPin.id, PinRole.NONE) }) {
                        Icon(RideHudIcons.Close, contentDescription = stringResource(R.string.saved_action_unpin_work), tint = MaterialTheme.colorScheme.onSurfaceVariant)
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
        SectionHeading(stringResource(R.string.saved_section_lists))
        TextButton(onClick = { showCreateList = true }) { Text(stringResource(R.string.saved_action_new_list)) }
    }

    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = activeSelectedList == null,
            onClick = { selectedListId = null },
            label = { Text(stringResource(R.string.saved_list_all_count, pins.size)) },
        )
        placeLists.forEach { list ->
            val count = pins.count { it.listId == list.id }
            FilterChip(
                selected = activeSelectedList?.id == list.id,
                onClick = { selectedListId = if (activeSelectedList?.id == list.id) null else list.id },
                leadingIcon = { Icon(RideHudIcons.Folder, contentDescription = null, modifier = Modifier.size(15.dp)) },
                label = { Text(stringResource(R.string.saved_list_chip_count, list.displayName(), count)) },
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
                Text(stringResource(R.string.saved_action_delete_list, activeSelectedList.displayName()), color = MaterialTheme.colorScheme.error)
            }
        }
    }

    SurfaceGroup {
        if (filteredPins.isEmpty()) {
            EmptyText(
                if (activeSelectedList == null) {
                    stringResource(R.string.saved_empty_places)
                } else {
                    stringResource(R.string.saved_empty_list, activeSelectedList.displayName())
                },
            )
        }
        filteredPins.forEachIndexed { index, pin ->
            if (index > 0) GroupDivider()
            val listName = listById[pin.listId]?.displayName() ?: stringResource(R.string.explore_list_favorites)
            val source = when (pin.source) {
                SavedPin.SOURCE_GPX -> stringResource(R.string.saved_source_gpx)
                SavedPin.SOURCE_SEARCH -> stringResource(R.string.saved_source_search)
                else -> stringResource(R.string.saved_source_map)
            }
            val icon = when (pin.role) {
                PinRole.HOME -> RideHudIcons.Home
                PinRole.WORK -> RideHudIcons.Briefcase
                PinRole.NONE -> RideHudIcons.Bookmark
            }
            val coords = String.format(Locale.US, "%.4f, %.4f", pin.latitude, pin.longitude)
            RideHudListItem(
                title = pin.label,
                subtitle = stringResource(R.string.saved_pin_subtitle, listName, source, coords),
                leadingIcon = icon,
                onClick = { actions.onOpenPin(pin) },
                trailing = {
                    if (pin.role == PinRole.HOME) SyncBadge(stringResource(R.string.explore_role_home), SyncTone.OK)
                    if (pin.role == PinRole.WORK) SyncBadge(stringResource(R.string.explore_role_work), SyncTone.OK)
                    TextButton(onClick = { managingPin = pin }) { Text(stringResource(R.string.saved_action_edit)) }
                },
            )
        }
    }

    FilledTonalButton(onClick = actions.onDropPin, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.saved_action_drop_pin))
    }
    TextButton(onClick = actions.onImportGpx, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.saved_action_import_gpx))
    }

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
internal fun CreateListDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.saved_create_list_title)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(40) },
                label = { Text(stringResource(R.string.saved_create_list_label)) },
                placeholder = { Text(stringResource(R.string.saved_create_list_placeholder)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(onClick = { onCreate(name.trim()) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.saved_action_create)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.explore_action_cancel)) } },
    )
}

@Composable
internal fun ManagePlaceDialog(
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
                Text(stringResource(R.string.saved_manage_pin_shortcut), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = pin.role == PinRole.HOME,
                        onClick = { onSetRole(if (pin.role == PinRole.HOME) PinRole.NONE else PinRole.HOME) },
                        leadingIcon = { Icon(RideHudIcons.Home, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text(stringResource(if (pin.role == PinRole.HOME) R.string.saved_action_unpin_home else R.string.saved_action_pin_home)) },
                    )
                    FilterChip(
                        selected = pin.role == PinRole.WORK,
                        onClick = { onSetRole(if (pin.role == PinRole.WORK) PinRole.NONE else PinRole.WORK) },
                        leadingIcon = { Icon(RideHudIcons.Briefcase, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text(stringResource(if (pin.role == PinRole.WORK) R.string.saved_action_unpin_work else R.string.saved_action_pin_work)) },
                    )
                }
                Text(stringResource(R.string.saved_manage_move_to_list), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    lists.forEach { list ->
                        FilterChip(
                            selected = pin.listId == list.id,
                            onClick = { onMoveToList(list.id) },
                            label = { Text(list.displayName(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
                OutlinedButton(onClick = onRoute, modifier = Modifier.fillMaxWidth()) { ButtonLabel(stringResource(R.string.saved_action_route_here)) }
            }
        },
        confirmButton = {
            TextButton(onClick = onDelete) { Text(stringResource(R.string.saved_action_delete_place), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.explore_action_done)) }
        },
    )
}

@Composable
private fun PackingSection(packingLists: PackingLists, locked: Boolean, onOpenPacking: (PackingKind) -> Unit) {
    SectionHeading(stringResource(R.string.packing_section))
    SurfaceGroup {
        PackingKind.entries.forEachIndexed { index, kind ->
            if (index > 0) GroupDivider()
            RideHudListItem(
                title = stringResource(kind.titleRes),
                subtitle = lockedOr(locked, packingProgress(packingLists.of(kind))),
                leadingIcon = when (kind) {
                    PackingKind.CYCLING -> RideHudIcons.Bicycle
                    PackingKind.COMMUTING -> RideHudIcons.Briefcase
                    PackingKind.TOURING -> RideHudIcons.Motorcycle
                },
                onClick = { onOpenPacking(kind) }.takeUnless { locked },
            )
        }
    }
}

internal fun rideSubtitle(context: Context, ride: RideLogEntry, units: UnitSystem): String = context.getString(
    R.string.saved_ride_subtitle,
    RideHudFormat.rideDate(context, ride.startedAtEpochMs),
    RideHudFormat.distance(context, ride.distanceMeters, units),
    RideHudFormat.duration(context, (ride.durationSeconds + 59) / 60),
    context.getString(if (ride.riderProfile == RiderProfile.BICYCLE) R.string.saved_profile_bike else R.string.saved_profile_moto),
)

@Composable
private fun RidesTab(rides: List<RideLogEntry>, units: UnitSystem, locked: Boolean, actions: SavedActions, chosenTag: String?, onTag: (String?) -> Unit, onOpenRecap: () -> Unit, onOpenJournal: (RideLogEntry) -> Unit) {
    val context = LocalContext.current
    if (rides.isNotEmpty()) SurfaceGroup {
        RideHudListItem(
            title = stringResource(R.string.recap_title),
            subtitle = lockedOr(locked, stringResource(R.string.recap_subtitle)),
            leadingIcon = RideHudIcons.Activity,
            onClick = onOpenRecap.takeUnless { locked },
        )
    }
    val tags = remember(rides) { RideJournal.tagsOf(rides) }
    // A tag taken off its last ride would leave an empty list with no chip to clear it.
    val filter = chosenTag?.let { chosen -> tags.firstOrNull { RideJournal.sameTag(it, chosen) } }
    if (tags.isNotEmpty()) Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(selected = filter == null, onClick = { onTag(null) }, label = { Text(stringResource(R.string.journal_filter_all)) })
        tags.forEach { tag ->
            FilterChip(selected = tag == filter, onClick = { onTag(tag.takeIf { it != filter }) }, label = { Text(tag) })
        }
    }
    var askDeleteId by rememberSaveable { mutableStateOf<String?>(null) }
    val shown = if (filter == null) rides else rides.filter { ride -> ride.tags.any { RideJournal.sameTag(it, filter) } }
    SurfaceGroup {
        if (rides.isEmpty()) EmptyText(stringResource(R.string.saved_empty_rides))
        shown.forEachIndexed { index, ride ->
            if (index > 0) GroupDivider()
            val details = rideSubtitle(context, ride, units)
            RideHudListItem(
                title = ride.destinationLabel.ifBlank { stringResource(R.string.saved_ride_default_title) },
                subtitle = if (ride.tags.isEmpty()) details else details + "\n" + ride.tags.joinToString(", "),
                leadingIcon = RideHudIcons.Clock,
                onClick = { onOpenJournal(ride) }.takeUnless { locked },
                trailing = {
                    IconButton(onClick = { onOpenJournal(ride) }, enabled = !locked) {
                        Icon(RideHudIcons.Edit, contentDescription = stringResource(R.string.journal_cd_open))
                    }
                    TextButton(onClick = { actions.onExportRide(ride.id) }) { Text(stringResource(R.string.saved_action_gpx)) }
                    // Takes the notes with it, and there is no undo.
                    IconButton(onClick = { if (ride.note.isEmpty() && ride.tags.isEmpty()) actions.onRemoveRide(ride.id) else askDeleteId = ride.id }, enabled = !locked) {
                        Icon(RideHudIcons.Trash, contentDescription = stringResource(R.string.saved_cd_delete_ride), tint = if (locked) LocalContentColor.current else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
            )
        }
    }
    LaunchedEffect(locked) { if (locked) askDeleteId = null }
    rides.firstOrNull { it.id == askDeleteId }?.takeUnless { locked }?.let { ride ->
        DeleteDialog(
            name = ride.destinationLabel.ifBlank { stringResource(R.string.saved_ride_default_title) },
            body = stringResource(R.string.journal_delete_body),
            onDelete = {
                askDeleteId = null
                actions.onRemoveRide(ride.id)
            },
            onDismiss = { askDeleteId = null },
        )
    }
}
