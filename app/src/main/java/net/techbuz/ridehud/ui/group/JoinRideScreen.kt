package net.techbuz.ridehud.ui.group

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.RideFailure
import net.techbuz.ridehud.data.group.RidePhase
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.GroupDivider
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.ui.explore.SheetButton
import net.techbuz.ridehud.ui.saved.SavedPage

@Composable
internal fun JoinRideScreen(draft: JoinDraft, phone: GroupPhone, actions: GroupActions, contentPadding: PaddingValues) {
    SavedPage(stringResource(R.string.group_join_title), actions.onBack, contentPadding) {
        when (val step = draft.step) {
            JoinStep.Loading -> SurfaceGroup { GroupProgress(stringResource(R.string.group_join_opening)) }
            is JoinStep.Failed -> CannotJoin(step.why, actions)
            is JoinStep.Ready -> Invited(draft, step, phone, actions)
        }
    }
}

@Composable
private fun Invited(draft: JoinDraft, step: JoinStep.Ready, phone: GroupPhone, actions: GroupActions) {
    val context = LocalContext.current
    val invitation = step.invitation
    val preview = invitation.preview
    SurfaceGroup {
        RideHudListItem(
            title = preview.rideName,
            subtitle = stringResource(R.string.group_led_by, preview.leaderName) + "\n" + RideHudFormat.distance(context, preview.lengthMeters, phone.units),
            leadingIcon = RideHudIcons.Motorcycle,
        )
        GroupDivider()
        RideHudListItem(
            title = stringResource(if (invitation.phase == RidePhase.RIDING) R.string.group_join_riding else R.string.group_join_lobby),
            subtitle = pluralStringResource(R.plurals.group_free_places, invitation.freePlaces, invitation.freePlaces),
            leadingIcon = RideHudIcons.Clock,
        )
    }
    NameField(stringResource(R.string.group_your_name), draft.riderName, actions.onRiderName, !draft.isAsking, last = true)
    Consent(isLeader = false, step.showsPositions, draft.isAdult, draft.terms, !draft.isAsking, actions)
    val isElsewhere = draft.failure is RideFailure.OnOtherPhone
    // The way in from the other phone has its button in the note.
    if (isElsewhere) AgreesByButton(isLeader = false, step.showsPositions)
    when (val why = draft.failure) {
        null -> Unit
        is RideFailure.OnOtherPhone -> GroupNote(
            why.text(context),
            RideHudIcons.Alert,
            isWarning = true,
            action = stringResource(R.string.group_join_here_instead).takeIf { draft.canAsk },
            onAction = { actions.onAskToJoin(true) },
        )
        else -> RefusedNote(why, phone, actions)
    }
    if (draft.isAsking) {
        GroupProgress(stringResource(R.string.group_join_asking))
    } else if (!isElsewhere || !draft.canAsk) {
        if (!isElsewhere) AgreesByButton(isLeader = false, step.showsPositions)
        SheetButton(stringResource(R.string.group_join_ask), null, { actions.onAskToJoin(false) }, Modifier.fillMaxWidth(), enabled = draft.canAsk)
    }
}

@Composable
private fun CannotJoin(why: RideFailure, actions: GroupActions) {
    val title = when (why) {
        RideFailure.SignInAgain -> R.string.group_sign_in_title
        RideFailure.RideFull -> R.string.group_join_full_title
        RideFailure.InAnotherRide -> R.string.group_join_other_ride_title
        RideFailure.Gone, RideFailure.NotAnInvite -> R.string.group_end_invite_title
        else -> R.string.group_join_failed_title
    }
    Text(stringResource(title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
    // The join screen has just opened, so "sign in again" would be the wrong word for a guest.
    Text(if (why == RideFailure.SignInAgain) stringResource(R.string.group_sign_in_body) else why.text(LocalContext.current), style = MaterialTheme.typography.bodyLarge)
    when {
        why == RideFailure.SignInAgain -> SheetButton(stringResource(R.string.group_sign_in), RideHudIcons.User, actions.onSignIn, Modifier.fillMaxWidth())
        why == RideFailure.InAnotherRide -> SheetButton(stringResource(R.string.group_open_ride), null, actions.onOpenRide, Modifier.fillMaxWidth())
        why == RideFailure.HasBlocked -> {
            SheetButton(stringResource(R.string.group_blocked_title), RideHudIcons.User, actions.onSignIn, Modifier.fillMaxWidth())
            SheetButton(stringResource(R.string.group_try_again), RideHudIcons.Refresh, actions.onLookAgain, Modifier.fillMaxWidth(), primary = false)
        }
        why.isOpen || why == RideFailure.RideFull || why == RideFailure.RequestsFull || why == RideFailure.StorageBusy || why == RideFailure.StorageFailed ->
            SheetButton(stringResource(R.string.group_try_again), RideHudIcons.Refresh, actions.onLookAgain, Modifier.fillMaxWidth())
    }
    SheetButton(stringResource(R.string.common_close), null, actions.onBack, Modifier.fillMaxWidth(), primary = false)
}

@Composable
internal fun WaitingScreen(ride: GroupRideState.Asked, ui: GroupUi, actions: GroupActions, contentPadding: PaddingValues) {
    SavedPage(ride.preview?.rideName ?: stringResource(R.string.group_ride_together), actions.onBack, contentPadding) {
        ui.failure?.let { GroupNote(it.text(LocalContext.current), RideHudIcons.Alert, isWarning = true, action = stringResource(R.string.common_ok), onAction = actions.onDismissFailure) }
        ConnectionNote(ride.link, actions)
        val leader = ride.preview?.leaderName
        Text(
            when {
                !ride.isSent -> stringResource(R.string.group_waiting_not_sent)
                leader == null -> stringResource(R.string.group_waiting)
                else -> stringResource(R.string.group_waiting_for, leader)
            },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        Text(stringResource(if (ride.isSent) R.string.group_waiting_body else R.string.group_waiting_not_sent_body), style = MaterialTheme.typography.bodyLarge)
        SheetButton(stringResource(R.string.group_cancel_request), null, { actions.onAskToLeave(true) }, Modifier.fillMaxWidth(), primary = false)
    }
}
