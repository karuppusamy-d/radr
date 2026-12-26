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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.radr.app.R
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
import com.radr.app.ui.i18n.displayName
import com.radr.app.ui.i18n.labelRes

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
                label = { Text(stringResource(place.labelRes()), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

// Expands inline from the top search bar (Google Maps pattern) instead of opening a separate modal popover.
@Composable
fun InlineSearchOverlay(
    search: SearchState,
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
                        Icon(RadrIcons.Back, contentDescription = stringResource(R.string.explore_cd_close_search))
                    }
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                text = stringResource(if (choosingStop) R.string.explore_search_stop_placeholder else R.string.explore_search_places_placeholder),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { next ->
                                // Long enough for a pasted map link.
                                query = next.take(500)
                                onQuery(query)
                            },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                if (query.isNotBlank()) onSearchOnline(query)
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
                            Icon(RadrIcons.Close, contentDescription = stringResource(R.string.explore_cd_clear_search))
                        }
                    }
                }
            }

            // Back from a place shows its results again, which the keyboard would cover.
            LaunchedEffect(Unit) { if (search.results.isEmpty()) runCatching { focus.requestFocus() } }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AssistChip(
                    onClick = { if (homePin != null) onPin(homePin) else onSetHomeOrWorkHint() },
                    label = {
                        Text(
                            if (homePin != null) stringResource(R.string.explore_chip_home_named, homePin.label) else stringResource(R.string.explore_chip_set_home),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingIcon = { Icon(RadrIcons.Home, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
                AssistChip(
                    onClick = { if (workPin != null) onPin(workPin) else onSetHomeOrWorkHint() },
                    label = {
                        Text(
                            if (workPin != null) stringResource(R.string.explore_chip_work_named, workPin.label) else stringResource(R.string.explore_chip_set_work),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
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
                search.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

                if (search.results.isNotEmpty()) {
                    SectionHeading(stringResource(R.string.explore_section_search_results))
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
                } else if (query.trim().length >= 2 && !search.isSearching && search.error == null && search.query == query.trim()) {
                    val empty = stringResource(if (search.canSearchOnline) R.string.explore_search_empty_offline else R.string.explore_search_empty)
                    Text(empty, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                if (search.canSearchOnline && !search.isSearching && search.query == query.trim()) {
                    SurfaceGroup {
                        RadrListItem(
                            title = stringResource(R.string.explore_search_online_title, search.query),
                            subtitle = stringResource(R.string.explore_search_online_subtitle),
                            leadingIcon = RadrIcons.Search,
                            onClick = { onSearchOnline(query) },
                        )
                    }
                }

                if (pins.isNotEmpty() && query.isBlank()) {
                    SectionHeading(stringResource(R.string.explore_section_saved_places))
                    SurfaceGroup {
                        pins.take(10).forEachIndexed { index, pin ->
                            if (index > 0) GroupDivider()
                            val icon = when (pin.role) {
                                PinRole.HOME -> RadrIcons.Home
                                PinRole.WORK -> RadrIcons.Briefcase
                                PinRole.NONE -> RadrIcons.Bookmark
                            }
                            val subtitle = if (pin.listName != null) stringResource(R.string.explore_pin_subtitle_join, pin.listName, pin.subtitle) else pin.subtitle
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
        title = { Text(stringResource(R.string.explore_save_place_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it.take(80) },
                    label = { Text(stringResource(R.string.explore_field_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.explore_save_pin_shortcut), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedRole == PinRole.NONE,
                        onClick = { selectedRole = PinRole.NONE },
                        label = { Text(stringResource(R.string.explore_role_place), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                    FilterChip(
                        selected = selectedRole == PinRole.HOME,
                        onClick = { selectedRole = PinRole.HOME },
                        label = { Text(stringResource(R.string.explore_role_home), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(RadrIcons.Home, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    )
                    FilterChip(
                        selected = selectedRole == PinRole.WORK,
                        onClick = { selectedRole = PinRole.WORK },
                        label = { Text(stringResource(R.string.explore_role_work), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(RadrIcons.Briefcase, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    )
                }
                if (selectedRole == PinRole.NONE) {
                    Text(stringResource(R.string.explore_save_to_list), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        lists.forEach { list ->
                            FilterChip(
                                selected = selectedListId == list.id,
                                onClick = { selectedListId = list.id },
                                label = { Text(list.displayName(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(label.trim().ifEmpty { initialLabel }, selectedListId, selectedRole) },
            ) { Text(stringResource(R.string.explore_action_save), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.explore_action_cancel), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
    )
}
