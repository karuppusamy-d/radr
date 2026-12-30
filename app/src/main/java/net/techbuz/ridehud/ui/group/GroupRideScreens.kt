package net.techbuz.ridehud.ui.group

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.RideEnding
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.explore.SheetButton
import net.techbuz.ridehud.ui.saved.SavedPage

// Every page of the group ride, over whatever the app shows. Nothing is drawn while no page is open. Only the page of the ride reads [seen], so that a new position draws nothing else again.
@Composable
internal fun GroupRideScreens(ui: GroupUi, phone: GroupPhone, actions: GroupActions, modifier: Modifier = Modifier, routeMap: RouteMap = { _, _, _ -> }, seen: () -> GroupSeen = { GroupSeen() }, snackbar: @Composable () -> Unit = {}) {
    val screen = ui.screen
    if (screen != GroupScreen.NONE) {
        Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Box {
                if (phone.isLocked) LockedPage(ui, actions) else OpenPage(screen, ui, phone, actions, routeMap, seen)
                Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding()) { snackbar() }
            }
        }
    }
    if (ui.asksToLeave && (ui.ride is GroupRideState.InRide || ui.ride is GroupRideState.Asked)) LeaveGroupSheet(ui.ride, ui.isBusy, phone, actions, isSharing = seen().sharing != null)
}

@Composable
private fun OpenPage(screen: GroupScreen, ui: GroupUi, phone: GroupPhone, actions: GroupActions, routeMap: RouteMap, seen: () -> GroupSeen) {
    val padding = WindowInsets.navigationBars.asPaddingValues()
    val ride = ui.ride
    when (screen) {
        GroupScreen.NONE -> Unit
        GroupScreen.JOIN -> ui.join?.let { JoinRideScreen(it, phone, actions, padding) }
        GroupScreen.CREATE -> ui.create?.let { CreateRideScreen(it, phone, actions, padding, routeMap) }
        GroupScreen.NEEDS_PLAN -> NeedsPlanScreen(ui.create?.trip?.toOutgoingShare() != null, phone, actions, padding)
        GroupScreen.SIGN_IN -> MessagePage(
            stringResource(R.string.group_ride_together), stringResource(R.string.group_sign_in_title), stringResource(R.string.group_sign_in_body), actions, padding,
            button = stringResource(R.string.group_sign_in), onButton = actions.onSignIn,
        )
        GroupScreen.WAITING -> if (ride is GroupRideState.Asked) WaitingScreen(ride, ui, actions, padding)
        GroupScreen.RIDE -> if (ride is GroupRideState.InRide) RidePage(ride, ui, phone, actions, padding, routeMap, seen())
        GroupScreen.INVITE -> (ride as? GroupRideState.InRide)?.inviteLink?.let { InviteScreen(it, ui, actions, padding) }
        GroupScreen.REGROUP -> if (ride is GroupRideState.InRide) RegroupScreen(ride, ui, phone, actions, padding, routeMap)
        GroupScreen.CHECK_IN -> if (ride is GroupRideState.InRide) CheckInScreen(ride, ui, phone, actions, padding)
        GroupScreen.ENDED -> (ride as? GroupRideState.None)?.ending?.let { EndedScreen(it, ride, actions, padding) }
        GroupScreen.STORAGE_BUSY -> MessagePage(
            stringResource(R.string.group_ride_together), stringResource(R.string.group_storage_title), stringResource(R.string.group_storage_body), actions, padding,
            button = stringResource(R.string.group_storage_give_up), onButton = actions.onGiveUp, suggestsClosing = true,
        )
    }
}

@Composable
private fun MessagePage(
    title: String,
    heading: String,
    body: String,
    actions: GroupActions,
    contentPadding: PaddingValues,
    button: String,
    onButton: () -> Unit,
    close: String? = stringResource(R.string.common_close),
    suggestsClosing: Boolean = false,
) {
    SavedPage(title, actions.onBack, contentPadding) {
        Text(heading, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
        Text(body, style = MaterialTheme.typography.bodyLarge)
        SheetButton(button, null, onButton, Modifier.fillMaxWidth(), primary = !suggestsClosing)
        if (close != null) SheetButton(close, null, actions.onBack, Modifier.fillMaxWidth(), primary = suggestsClosing)
    }
}

@Composable
private fun NeedsPlanScreen(canShareTrip: Boolean, phone: GroupPhone, actions: GroupActions, contentPadding: PaddingValues) {
    SavedPage(stringResource(R.string.group_ride_together), actions.onBack, contentPadding) {
        Text(stringResource(R.string.group_plan_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
        Text(stringResource(R.string.group_plan_body), style = MaterialTheme.typography.bodyLarge)
        if (phone.sellsPlans) SheetButton(stringResource(R.string.group_plan_see), RideHudIcons.Star, actions.onOpenPlans, Modifier.fillMaxWidth())
        if (canShareTrip) SheetButton(stringResource(R.string.group_plan_share_link), RideHudIcons.Share, actions.onShareTrip, Modifier.fillMaxWidth(), primary = false)
        SheetButton(stringResource(R.string.map_prompt_action_not_now), null, actions.onBack, Modifier.fillMaxWidth(), primary = false)
    }
}

@Composable
private fun EndedScreen(ending: RideEnding, ride: GroupRideState.None, actions: GroupActions, contentPadding: PaddingValues) {
    val why = ride.refusal?.text(LocalContext.current)
    MessagePage(
        stringResource(R.string.group_ride_together), stringResource(ending.title), listOfNotNull(stringResource(ending.sentence), why).joinToString(" "), actions, contentPadding,
        button = stringResource(R.string.group_done), onButton = actions.onBack, close = null,
    )
}

// For a rider who opens a group page while moving. Large targets and no name, list or field. Leaving stays possible.
@Composable
private fun LockedPage(ui: GroupUi, actions: GroupActions) {
    BackHandler(onBack = actions.onClose)
    Column(
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Text(
            stringResource(R.string.ride_locked_while_riding),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().semantics { heading() },
        )
        Text(stringResource(R.string.group_locked_body), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        val tall = Modifier.fillMaxWidth().heightIn(min = 60.dp)
        SheetButton(stringResource(R.string.common_close), null, actions.onClose, tall)
        SheetButton(stringResource(R.string.ride_action_passenger), null, actions.onPassenger, tall, primary = false)
        val leave = when (ui.ride) {
            is GroupRideState.InRide -> R.string.group_leave
            is GroupRideState.Asked -> R.string.group_cancel_request
            else -> null
        }
        if (leave != null) SheetButton(stringResource(leave), null, { actions.onAskToLeave(true) }, tall, primary = false)
    }
}
