package net.techbuz.ridehud.ui.explore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.share.OutgoingShare
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.ui.components.FitRow
import net.techbuz.ridehud.ui.components.RideHudIcons

data class ShareActions(
    val onSend: (OutgoingShare) -> Unit,
    val onCopy: (OutgoingShare) -> Unit,
    val onSendGpx: (OutgoingShare.Trip) -> Unit,
    val onSendText: (title: String, text: String) -> Unit = { _, _ -> },
    val onCopyText: (String) -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShareSheet(share: OutgoingShare, here: GeoPoint?, actions: ShareActions, onDismiss: () -> Unit) {
    // Off every time it opens, so nobody sends their position because of what they chose last week.
    var includeMe by remember { mutableStateOf(false) }
    val current = if (share is OutgoingShare.Trip && includeMe && here != null) share.copy(from = here) else share
    fun send(how: (OutgoingShare) -> Unit) {
        onDismiss()
        how(current)
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(if (share is OutgoingShare.Trip) R.string.share_trip_title else R.string.share_place_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
                SelectionContainer { Text(current.message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(14.dp)) }
            }
            if (share is OutgoingShare.Trip) {
                // A trip someone else shared already starts at a fixed place, which is not where the rider is.
                if (here != null && share.from == null) {
                    SwitchRow(
                        stringResource(R.string.share_include_location),
                        includeMe,
                        { includeMe = it },
                        subtitle = stringResource(if (includeMe) R.string.share_include_location_on else R.string.share_include_location_off),
                    )
                }
                if (share.exceedsBrowserStops) {
                    Text(
                        pluralStringResource(R.plurals.share_browser_stops_limit, OutgoingShare.BROWSER_STOPS, OutgoingShare.BROWSER_STOPS),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            SheetButton(stringResource(R.string.share_action_send), RideHudIcons.Send, { send(actions.onSend) }, Modifier.fillMaxWidth())
            FitRow {
                SheetButton(stringResource(R.string.explore_action_copy), RideHudIcons.Copy, { send(actions.onCopy) }, primary = false)
                if (share is OutgoingShare.Trip) {
                    SheetButton(stringResource(R.string.share_action_gpx_file), RideHudIcons.File, { send { actions.onSendGpx(it as OutgoingShare.Trip) } }, primary = false)
                }
            }
        }
    }
}
