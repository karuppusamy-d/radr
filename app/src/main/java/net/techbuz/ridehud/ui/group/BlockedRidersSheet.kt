package net.techbuz.ridehud.ui.group

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.group.BlockedRider
import net.techbuz.ridehud.data.group.RideFailure
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.GroupDivider
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.ui.explore.SheetButton

internal data class BlockedRiders(
    // Null until the server has answered once.
    val riders: List<BlockedRider>? = null,
    val isBusy: Boolean = true,
    val failure: RideFailure? = null,
) {
    override fun toString(): String = "BlockedRiders(${riders?.size})"
}

// On the page of the account, because the blocks belong to it and not to a ride.
@Composable
internal fun BlockedRidersRow(onOpen: () -> Unit) = SurfaceGroup {
    RideHudListItem(stringResource(R.string.group_blocked_title), subtitle = stringResource(R.string.group_blocked_body), onClick = onOpen)
}

@Composable
internal fun BlockedRidersSheet(blocked: BlockedRiders, onUnblock: (String) -> Unit, onTryAgain: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var asked by remember { mutableStateOf<BlockedRider?>(null) }
    GroupSheet(stringResource(R.string.group_blocked_title), onDismiss) {
        blocked.failure?.let { GroupNote(it.text(context), RideHudIcons.Alert, isWarning = true, action = stringResource(R.string.group_try_again), onAction = onTryAgain) }
        if (blocked.isBusy) GroupProgress(stringResource(R.string.group_blocked_loading))
        val riders = blocked.riders ?: return@GroupSheet
        if (riders.isEmpty()) {
            Text(stringResource(R.string.group_blocked_none), style = MaterialTheme.typography.bodyLarge)
        } else {
            SurfaceGroup {
                riders.forEachIndexed { i, rider ->
                    if (i > 0) GroupDivider()
                    RideHudListItem(
                        title = rider.name ?: stringResource(R.string.group_blocked_unnamed),
                        subtitle = stringResource(R.string.group_blocked_on, RideHudFormat.rideDate(context, rider.atMs)) + "\n" + stringResource(R.string.group_unblock),
                        onClick = { asked = rider }.takeUnless { blocked.isBusy },
                    )
                }
            }
        }
        SheetButton(stringResource(R.string.common_close), null, onDismiss, Modifier.fillMaxWidth(), primary = false)
    }
    asked?.let { rider ->
        Confirm(
            stringResource(R.string.group_unblock_title, rider.name ?: stringResource(R.string.group_blocked_unnamed)), stringResource(R.string.group_unblock_body), stringResource(R.string.group_unblock),
            stringResource(R.string.common_cancel), { asked = null },
        ) { onUnblock(rider.id) }
    }
}
