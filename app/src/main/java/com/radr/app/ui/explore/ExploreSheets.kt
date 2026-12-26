package com.radr.app.ui.explore

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedFilterChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.radr.app.data.navigation.NearbyPlace
import com.radr.app.data.pins.PinRole
import com.radr.app.data.pins.SavedPlaceList
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.SearchResult
import com.radr.app.ui.SearchState
import com.radr.app.ui.components.GroupDivider
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.components.SectionHeading
import com.radr.app.ui.components.SurfaceGroup

data class PinUi(
    val id: String,
    val label: String,
    val subtitle: String,
    val point: GeoPoint,
    val role: PinRole = PinRole.NONE,
    val listName: String? = null,
)

@Composable
fun NearbyChips(onSelect: (NearbyPlace) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        NearbyPlace.entries.forEach { place ->
            ElevatedFilterChip(
                selected = false,
                onClick = { onSelect(place) },
                leadingIcon = { NearbyDot(place) },
                label = { Text(place.label) },
            )
        }
    }
}

// Expands inline from the top search bar (Google Maps pattern) instead of opening a separate modal popover.
@Composable
fun InlineSearchOverlay(
    search: SearchState,
    isMotionLocked: Boolean,
    pins: List<PinUi>,
    homePin: PinUi?,
    workPin: PinUi?,
    onDismiss: () -> Unit,
    onQuery: (String) -> Unit,
    onSearchOnline: (String) -> Unit,
    onNearby: (NearbyPlace) -> Unit,
    onResult: (SearchResult) -> Unit,
    onPin: (PinUi) -> Unit,
    onSetHomeOrWorkHint: () -> Unit,
    choosingStop: Boolean = false,
    showNearby: Boolean = true,
) {
    var query by rememberSaveable { mutableStateOf(search.query) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .height(52.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(RadrIcons.Back, contentDescription = "Close search")
                    }
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                text = when {
                                    isMotionLocked -> "Search locked while riding"
                                    choosingStop -> "Search for a stop..."
                                    else -> "Search places, addresses, POIs..."
                                },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { next ->
                                if (!isMotionLocked) {
                                    // Long enough for a pasted map link.
                                    query = next.take(500)
                                    onQuery(query)
                                }
                            },
                            enabled = !isMotionLocked,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                if (!isMotionLocked && query.isNotBlank()) onSearchOnline(query)
                            }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                    }
                    if (search.isSearching) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.padding(end = 12.dp).size(18.dp))
                    } else if (query.isNotEmpty()) {
                        IconButton(onClick = {
                            query = ""
                            onQuery("")
                        }) {
                            Icon(RadrIcons.Close, contentDescription = "Clear search")
                        }
                    }
                }
            }

            if (!isMotionLocked) {
                // Back from a place shows its results again, which the keyboard would cover.
                LaunchedEffect(Unit) { if (search.results.isEmpty()) runCatching { focus.requestFocus() } }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AssistChip(
                    onClick = { if (homePin != null) onPin(homePin) else onSetHomeOrWorkHint() },
                    label = { Text(if (homePin != null) "Home: ${homePin.label}" else "Set Home", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(RadrIcons.Home, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
                AssistChip(
                    onClick = { if (workPin != null) onPin(workPin) else onSetHomeOrWorkHint() },
                    label = { Text(if (workPin != null) "Work: ${workPin.label}" else "Set Work", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(RadrIcons.Briefcase, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
            }

            if (showNearby) {
                NearbyChips(
                    onSelect = { place ->
                        keyboard?.hide()
                        onNearby(place)
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isMotionLocked) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Text(
                            "Motion lockout active (>= 8 km/h). Stop riding before typing an address, or tap Home, Work, or a saved place below.",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                search.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

                if (!isMotionLocked && search.results.isNotEmpty()) {
                    SectionHeading("Search Results")
                    SurfaceGroup {
                        search.results.forEachIndexed { index, result ->
                            if (index > 0) GroupDivider()
                            RadrListItem(
                                title = result.title,
                                subtitle = result.subtitle,
                                leadingIcon = RadrIcons.Pin,
                                onClick = { onResult(result) },
                            )
                        }
                    }
                } else if (!isMotionLocked && query.trim().length >= 2 && !search.isSearching && search.error == null && search.query == query.trim()) {
                    val empty = if (search.canSearchOnline) "No places found in your installed maps." else "No places found."
                    Text(empty, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                if (!isMotionLocked && search.canSearchOnline && !search.isSearching && search.query == query.trim()) {
                    SurfaceGroup {
                        RadrListItem(
                            title = "Search online for \"${search.query}\"",
                            subtitle = "Shops, landmarks and addresses beyond your installed maps",
                            leadingIcon = RadrIcons.Search,
                            onClick = { onSearchOnline(query) },
                        )
                    }
                }

                // Saved places stay tappable during motion lockout so one tap routes without typing.
                if (pins.isNotEmpty() && (query.isBlank() || isMotionLocked)) {
                    SectionHeading("Saved Places")
                    SurfaceGroup {
                        pins.take(10).forEachIndexed { index, pin ->
                            if (index > 0) GroupDivider()
                            val icon = when (pin.role) {
                                PinRole.HOME -> RadrIcons.Home
                                PinRole.WORK -> RadrIcons.Briefcase
                                PinRole.NONE -> RadrIcons.Bookmark
                            }
                            val subtitle = listOfNotNull(pin.listName, pin.subtitle).joinToString(" | ")
                            RadrListItem(
                                title = pin.label,
                                subtitle = subtitle,
                                leadingIcon = icon,
                                onClick = { onPin(pin) },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
fun SavePlaceDialog(
    initialLabel: String,
    lists: List<SavedPlaceList>,
    onDismiss: () -> Unit,
    onSave: (label: String, listId: String, role: PinRole) -> Unit,
) {
    var label by rememberSaveable(initialLabel) { mutableStateOf(initialLabel) }
    var selectedListId by rememberSaveable { mutableStateOf(lists.firstOrNull()?.id ?: SavedPlaceList.FAVORITES_ID) }
    var selectedRole by rememberSaveable { mutableStateOf(PinRole.NONE) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save Place") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(80) },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text("Pin shortcut (optional)", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedRole == PinRole.NONE,
                        onClick = { selectedRole = PinRole.NONE },
                        label = { Text("Place") },
                    )
                    FilterChip(
                        selected = selectedRole == PinRole.HOME,
                        onClick = { selectedRole = PinRole.HOME },
                        label = { Text("Home") },
                        leadingIcon = { Icon(RadrIcons.Home, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    )
                    FilterChip(
                        selected = selectedRole == PinRole.WORK,
                        onClick = { selectedRole = PinRole.WORK },
                        label = { Text("Work") },
                        leadingIcon = { Icon(RadrIcons.Briefcase, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    )
                }
                if (selectedRole == PinRole.NONE) {
                    Text("Save to list", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        lists.forEach { list ->
                            FilterChip(
                                selected = selectedListId == list.id,
                                onClick = { selectedListId = list.id },
                                label = { Text(list.name) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(label.trim().ifEmpty { initialLabel }, selectedListId, selectedRole) },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
