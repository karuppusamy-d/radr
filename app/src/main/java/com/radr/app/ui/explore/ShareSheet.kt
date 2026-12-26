package com.radr.app.ui.explore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.radr.app.data.share.OutgoingShare
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.ui.components.RadrIcons

data class ShareActions(
    val onSend: (OutgoingShare) -> Unit,
    val onCopy: (OutgoingShare) -> Unit,
    val onSendGpx: (OutgoingShare.Trip) -> Unit,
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
                if (share is OutgoingShare.Trip) "Share trip" else "Share place",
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
                    SwitchRow("Include where I am now", includeMe, { includeMe = it }, subtitle = if (includeMe) "Directions start from your position" else "Directions start from the other person")
                }
                if (share.exceedsBrowserStops) {
                    Text(
                        "In a phone browser, map links support up to ${OutgoingShare.BROWSER_STOPS} stops. The GPX file keeps them all.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            SheetButton("Send", RadrIcons.Send, { send(actions.onSend) }, Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetButton("Copy", RadrIcons.Copy, { send(actions.onCopy) }, Modifier.weight(1f), primary = false)
                if (share is OutgoingShare.Trip) {
                    SheetButton("GPX file", RadrIcons.File, { send { actions.onSendGpx(it as OutgoingShare.Trip) } }, Modifier.weight(1f), primary = false)
                }
            }
        }
    }
}
