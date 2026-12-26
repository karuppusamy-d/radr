package com.radr.app.ui.explore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.radr.app.R
import com.radr.app.data.share.OutgoingShare
import com.radr.app.domain.navigation.DROPPED_PIN
import com.radr.app.domain.navigation.MAX_STOPS
import com.radr.app.domain.navigation.stopLetter
import com.radr.app.ui.SelectedPlace
import com.radr.app.ui.TripRole
import com.radr.app.ui.components.RadrIcons

internal data class PlaceActions(
    val onDirections: () -> Unit,
    val onStart: () -> Unit,
    val onAddStop: () -> Unit,
    val onGoInstead: () -> Unit,
    val onRemoveStop: (Int) -> Unit,
    val onSave: () -> Unit,
    val onShare: () -> Unit,
    val onCopyCoordinates: () -> Unit,
    val onClose: () -> Unit,
)

@Composable
internal fun PlaceSheet(
    place: SelectedPlace,
    distance: String?,
    role: TripRole,
    hasTrip: Boolean,
    stopCount: Int,
    isSaved: Boolean,
    actions: PlaceActions,
    modifier: Modifier = Modifier,
    // A ride can skip its next stop but not drop a later one, so the sheet does not offer it.
    riding: Boolean = false,
    // Another stop is still being looked up, and changing the trip now would drop it.
    tripBusy: Boolean = false,
) {
    BottomCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    if (place.name == DROPPED_PIN) stringResource(R.string.explore_dropped_pin) else place.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                place.localName?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                val standing = when (role) {
                    TripRole.Destination -> stringResource(R.string.place_standing_destination)
                    is TripRole.Stop -> stringResource(R.string.place_standing_stop, stopLetter(role.index))
                    TripRole.None -> place.detail
                }
                if (standing.isNotBlank()) Text(standing, style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (distance != null) Text(distance, style = MaterialTheme.typography.bodyMedium, color = muted)
            }
            IconButton(onClick = actions.onSave, enabled = !place.isLocating) {
                Icon(if (isSaved) RadrIcons.Check else RadrIcons.Bookmark, contentDescription = stringResource(if (isSaved) R.string.place_cd_edit_saved else R.string.place_cd_save))
            }
            IconButton(onClick = actions.onShare, enabled = !place.isLocating) { Icon(RadrIcons.Share, contentDescription = stringResource(R.string.place_cd_share)) }
            IconButton(onClick = actions.onClose) { Icon(RadrIcons.Close, contentDescription = stringResource(R.string.place_cd_close)) }
        }
        if (place.isLocating) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        val full = hasTrip && role == TripRole.None && stopCount >= MAX_STOPS
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                role is TripRole.Stop && !riding -> {
                    SheetButton(stringResource(R.string.place_action_remove_stop), RadrIcons.Close, { actions.onRemoveStop(role.index) }, Modifier.weight(1f), primary = false, enabled = !tripBusy)
                    SheetButton(stringResource(R.string.place_action_back_to_route), RadrIcons.Directions, actions.onClose, Modifier.weight(1f))
                }
                role != TripRole.None -> SheetButton(stringResource(R.string.place_action_back_to_route), RadrIcons.Directions, actions.onClose, Modifier.weight(1f))
                hasTrip -> {
                    SheetButton(stringResource(R.string.place_action_add_stop), RadrIcons.Plus, actions.onAddStop, Modifier.weight(1f), enabled = !full && !tripBusy && !place.isLocating)
                    SheetButton(stringResource(R.string.place_action_go_instead), null, actions.onGoInstead, Modifier.weight(1f), primary = false, enabled = !tripBusy && !place.isLocating)
                }
                else -> {
                    SheetButton(stringResource(R.string.place_action_directions), RadrIcons.Directions, actions.onDirections, Modifier.weight(1f), enabled = !place.isLocating)
                    SheetButton(stringResource(R.string.place_action_start), RadrIcons.Navigation, actions.onStart, Modifier.weight(1f), primary = false, enabled = !place.isLocating)
                }
            }
        }
        if (full) Text(pluralStringResource(R.plurals.place_max_stops_reached, MAX_STOPS, MAX_STOPS), style = MaterialTheme.typography.bodySmall)
        place.point?.let { point ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(RadrIcons.Pin, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(OutgoingShare.coordinates(point).replace(",", ", "), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = actions.onCopyCoordinates) { Text(stringResource(R.string.explore_action_copy), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

@Composable
internal fun SheetButton(
    text: String,
    icon: ImageVector?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
) {
    val content: @Composable () -> Unit = {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
        }
        // Two lines, so a large font never cuts the word that says what the button does.
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    val padding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    if (primary) {
        Button(onClick = onClick, enabled = enabled, contentPadding = padding, modifier = modifier.heightIn(min = 52.dp)) { content() }
    } else {
        FilledTonalButton(onClick = onClick, enabled = enabled, contentPadding = padding, modifier = modifier.heightIn(min = 52.dp)) { content() }
    }
}
