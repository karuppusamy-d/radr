package net.techbuz.ridehud.ui.group

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.group.GroupGuest
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRider
import net.techbuz.ridehud.data.group.GroupRouteState
import net.techbuz.ridehud.data.group.RideLink
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RidePhase
import net.techbuz.ridehud.data.group.RideRole
import net.techbuz.ridehud.data.group.SharedRoute
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.AvatarBadge
import net.techbuz.ridehud.ui.components.FitRow
import net.techbuz.ridehud.ui.components.GroupDivider
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.SectionHeading
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.ui.components.SyncBadge
import net.techbuz.ridehud.ui.components.SyncTone
import net.techbuz.ridehud.ui.explore.DestinationBadge
import net.techbuz.ridehud.ui.explore.SheetButton
import net.techbuz.ridehud.ui.explore.StartBadge
import net.techbuz.ridehud.ui.saved.SavedPage
import kotlin.math.roundToInt

// What the leader is asked to confirm. Only numbers, so no name outlives the page.
private sealed interface Question {
    data object StartForAll : Question

    data class Remove(val number: Int) : Question

    data class HandOver(val number: Int) : Question
}

// The lobby, and the same page while the group rides.
@Composable
internal fun RidePage(ride: GroupRideState.InRide, ui: GroupUi, phone: GroupPhone, actions: GroupActions, contentPadding: PaddingValues) {
    val context = LocalContext.current
    var chosen by remember { mutableStateOf<Int?>(null) }
    var question by remember { mutableStateOf<Question?>(null) }
    val inRide = ride.riders.filter { it.state != RideMemberState.LEFT && it.state != RideMemberState.REMOVED }

    SavedPage(ride.rideName.ifEmpty { stringResource(R.string.group_ride_together) }, actions.onBack, contentPadding) {
        (ui.failure ?: ride.refusal)?.let { GroupNote(it.text(context), RideHudIcons.Alert, isWarning = true, action = stringResource(R.string.common_ok), onAction = actions.onDismissFailure) }
        ConnectionNote(ride.link, actions)
        if (!ride.isCreated) {
            GroupNote(stringResource(R.string.group_not_created), action = stringResource(R.string.group_try_again).takeUnless { ui.isBusy }, onAction = actions.onRetry)
        } else if (ride.isSending) {
            GroupNote(stringResource(R.string.group_still_sending), action = stringResource(R.string.group_send_now).takeUnless { ui.isBusy }, onAction = actions.onRetry)
        }
        if (ride.isKeyMissing) GroupNote(stringResource(R.string.group_key_missing), RideHudIcons.Key, isWarning = true)
        Text(phaseText(ride), style = MaterialTheme.typography.bodyLarge)
        if (ride.isLeader && ride.guests.isNotEmpty()) Requests(ride.guests, ui.isBusy, actions)
        TakeOver(ride, ui, phone, actions)
        MainButtons(ride, ui, phone, actions) { question = Question.StartForAll }
        SharedRoutePart(ride, ui, phone, actions)
        SectionHeading(stringResource(R.string.group_riders, RideHudFormat.formatInt(inRide.size, AppLocales.effectiveLocale(context))))
        SurfaceGroup {
            inRide.forEachIndexed { i, rider ->
                if (i > 0) GroupDivider()
                RiderRow(rider, onOpen = { chosen = rider.number }.takeIf { ride.isLeader && !rider.isSelf })
            }
        }
        // Somebody who left could still read what comes later, until the leader removes them.
        val gone = ride.riders.filter { it.state == RideMemberState.LEFT }
        if (gone.isNotEmpty()) {
            SectionHeading(stringResource(R.string.group_riders_left))
            SurfaceGroup {
                gone.forEachIndexed { i, rider ->
                    if (i > 0) GroupDivider()
                    RiderRow(rider, onOpen = { chosen = rider.number }.takeIf { ride.isLeader })
                }
            }
        }
        SheetButton(stringResource(R.string.group_leave), RideHudIcons.LogOut, { actions.onAskToLeave(true) }, Modifier.fillMaxWidth(), primary = false)
        Text(stringResource(R.string.group_not_a_safety_service), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    val rider = ride.riders.firstOrNull { it.number == chosen }
    if (rider != null && ride.isLeader) {
        RiderSheet(rider, sweep = inRide.firstOrNull { it.role == RideRole.SWEEP }, onAsk = { question = it }, actions = actions, onDismiss = { chosen = null })
    }
    Questions(question, ride, actions) { question = null }
}

@Composable
private fun phaseText(ride: GroupRideState.InRide): String {
    val context = LocalContext.current
    val end = ride.endsAtMs?.let { RideHudFormat.rideDate(context, it) }
    return when {
        ride.phase == RidePhase.LOBBY -> stringResource(if (ride.isLeader) R.string.group_lobby_leader else R.string.group_lobby_rider)
        end == null -> stringResource(R.string.group_riding)
        else -> stringResource(R.string.group_riding_until, end)
    }
}

@Composable
internal fun ConnectionNote(link: RideLink, actions: GroupActions) {
    val note = link.note ?: return
    when (link) {
        RideLink.SIGN_IN_AGAIN -> GroupNote(stringResource(note), RideHudIcons.User, isWarning = true, action = stringResource(R.string.group_sign_in), onAction = actions.onSignIn)
        RideLink.OTHER_PHONE -> GroupNote(stringResource(note), isWarning = true, action = stringResource(R.string.group_use_this_phone), onAction = actions.onConnectAgain)
        else -> GroupNote(stringResource(note), RideHudIcons.Cloud, isWarning = true)
    }
}

@Composable
private fun Requests(guests: List<GroupGuest>, isBusy: Boolean, actions: GroupActions) {
    SectionHeading(stringResource(R.string.group_requests))
    SurfaceGroup {
        guests.forEachIndexed { i, guest ->
            if (i > 0) GroupDivider()
            val name = guest.name ?: stringResource(R.string.group_request_unreadable)
            Column {
                RideHudListItem(title = name, leading = { Initial(guest.name) })
                FitRow(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp), mainActionLast = true) {
                    Named(R.string.group_decline, R.string.group_cd_decline, name, primary = false, enabled = !isBusy) { actions.onDecline(guest.number) }
                    if (guest.name != null) Named(R.string.group_let_in, R.string.group_cd_let_in, name, primary = true, enabled = !isBusy) { actions.onLetIn(guest.number) }
                }
            }
        }
    }
    Text(stringResource(R.string.group_requests_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

// Read out with the name, because the button alone does not say whom it lets in.
@Composable
private fun Named(text: Int, description: Int, name: String, primary: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val spoken = stringResource(description, name)
    SheetButton(stringResource(text), null, onClick, Modifier.semantics { contentDescription = spoken }, primary, enabled)
}

@Composable
private fun TakeOver(ride: GroupRideState.InRide, ui: GroupUi, phone: GroupPhone, actions: GroupActions) {
    val at = ride.takeOverAtMs ?: return
    // Without the newest key this phone cannot lead, and the page says so already.
    if (ride.isLeader || ride.isKeyMissing || ride.self?.state?.isInRide != true) return
    var now by remember(at) { mutableStateOf(phone.now()) }
    LaunchedEffect(at) {
        if (now < at) {
            delay(at - now)
            now = maxOf(at, phone.now())
        }
    }
    val time = RideHudFormat.clock(LocalContext.current, at)
    when {
        now < at -> GroupNote(stringResource(R.string.group_take_over_later, time), RideHudIcons.Clock)
        phone.isMoving -> GroupNote(stringResource(R.string.group_take_over_stop), RideHudIcons.Clock)
        else -> GroupNote(
            stringResource(R.string.group_take_over_now),
            RideHudIcons.Clock,
            isWarning = true,
            action = stringResource(R.string.group_take_over).takeUnless { ui.isBusy },
            onAction = actions.onTakeOver,
        )
    }
}

private val RideMemberState.isInRide: Boolean get() = this == RideMemberState.JOINED || this == RideMemberState.STARTED || this == RideMemberState.ARRIVED

@Composable
private fun MainButtons(ride: GroupRideState.InRide, ui: GroupUi, phone: GroupPhone, actions: GroupActions, onAskToStart: () -> Unit) {
    val route = (ride.route as? GroupRouteState.Ready)?.shared?.route
    val own = ride.self?.state
    if (ride.phase == RidePhase.RIDING && route != null && phone.directionsRouteId != route.routeId && (own == RideMemberState.JOINED || own == RideMemberState.STARTED)) {
        SheetButton(stringResource(if (own == RideMemberState.STARTED) R.string.group_continue_riding else R.string.group_start_riding), RideHudIcons.Navigation, actions.onStartRiding, Modifier.fillMaxWidth())
    }
    if (!ride.isLeader || !ride.isCreated) return
    if (ui.isBusy) {
        GroupProgress(stringResource(R.string.group_sending))
        return
    }
    FitRow(mainActionLast = true) {
        SheetButton(stringResource(R.string.group_invite), RideHudIcons.Plus, actions.onInvite, primary = false, enabled = ride.inviteLink != null)
        if (ride.phase == RidePhase.LOBBY) SheetButton(stringResource(R.string.group_start_ride), null, onAskToStart, enabled = !ride.isSending)
    }
}

@Composable
private fun SharedRoutePart(ride: GroupRideState.InRide, ui: GroupUi, phone: GroupPhone, actions: GroupActions) {
    val context = LocalContext.current
    SectionHeading(stringResource(R.string.group_shared_route))
    when (val route = ride.route) {
        GroupRouteState.None -> GroupNote(stringResource(R.string.group_route_none))
        GroupRouteState.Loading -> SurfaceGroup { GroupProgress(stringResource(R.string.group_route_loading)) }
        GroupRouteState.NeedsUpdate -> GroupNote(stringResource(R.string.group_route_update), RideHudIcons.Alert, isWarning = true)
        GroupRouteState.Damaged -> GroupNote(stringResource(R.string.group_route_damaged), RideHudIcons.Alert, isWarning = true)
        is GroupRouteState.Ready -> {
            RouteRows(route.shared, inLobby = ride.phase == RidePhase.LOBBY, phone, actions)
            ui.routeGaps?.let { gaps ->
                val missing = gaps.gaps.sumOf { it.toMeters - it.fromMeters }.roundToInt()
                GroupNote(stringResource(R.string.group_route_missing_maps, RideHudFormat.distance(context, missing, phone.units)), RideHudIcons.Download, isWarning = true)
                MissingMaps(gaps, phone, actions)
            }
        }
    }
}

@Composable
private fun RouteRows(shared: SharedRoute, inLobby: Boolean, phone: GroupPhone, actions: GroupActions) {
    val context = LocalContext.current
    val route = shared.route
    SurfaceGroup {
        val distance = phone.position?.let { ReplayNavigationEngine.haversineMeters(it, shared.meetingPoint.point).roundToInt() }
        RideHudListItem(
            title = stringResource(R.string.group_meet_at, placeName(shared.meetingPoint)),
            subtitle = distance?.takeIf { inLobby }?.let { stringResource(R.string.group_distance_from_you, RideHudFormat.distance(context, it, phone.units)) },
            leading = { StartBadge() },
        )
        if (inLobby) {
            SheetButton(
                stringResource(R.string.group_directions_to_meeting_point),
                RideHudIcons.Directions,
                { actions.onDirectionsTo(shared.meetingPoint) },
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                primary = false,
            )
        }
        GroupDivider()
        RideHudListItem(
            title = placeName(RouteStop(route.geometry.last(), route.destinationLabel)),
            subtitle = lengthAndStops(route.totalDistanceMeters, route.stops.map { placeName(it) }, phone.units),
            leading = { DestinationBadge() },
        )
    }
}

@Composable
private fun Initial(name: String?) = AvatarBadge(name?.trim()?.let { it.substring(0, it.offsetByCodePoints(0, 1)).uppercase() }, Modifier.clearAndSetSemantics {})

@Composable
private fun RiderRow(rider: GroupRider, onOpen: (() -> Unit)?) {
    val context = LocalContext.current
    val name = rider.shownName(context)
    val manage = stringResource(R.string.group_cd_manage, name)
    RideHudListItem(
        title = if (rider.isSelf) stringResource(R.string.group_you, name) else name,
        modifier = if (onOpen == null) Modifier else Modifier.semantics {
            onClick(manage) {
                onOpen()
                true
            }
        },
        subtitle = stringResource(rider.state.label),
        leading = { Initial(rider.name) },
        onClick = onOpen,
        trailing = when (rider.role) {
            RideRole.LEADER -> ({ SyncBadge(stringResource(R.string.group_leader), SyncTone.OK) })
            RideRole.SWEEP -> ({ SyncBadge(stringResource(R.string.group_sweep), SyncTone.GUEST) })
            RideRole.RIDER -> null
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GroupSheet(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp).navigationBarsPadding(),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}

@Composable
private fun RiderSheet(rider: GroupRider, sweep: GroupRider?, onAsk: (Question) -> Unit, actions: GroupActions, onDismiss: () -> Unit) {
    GroupSheet(rider.shownName(LocalContext.current), onDismiss) { RiderActions(rider, sweep, onAsk, actions, onDismiss) }
}

@Composable
private fun RiderActions(rider: GroupRider, sweep: GroupRider?, onAsk: (Question) -> Unit, actions: GroupActions, onDismiss: () -> Unit) {
    val context = LocalContext.current
    fun then(action: () -> Unit): () -> Unit = {
        onDismiss()
        action()
    }
    SurfaceGroup {
        if (rider.state.isInRide) {
            if (rider.role == RideRole.SWEEP) {
                RideHudListItem(stringResource(R.string.group_unmake_sweep), subtitle = stringResource(R.string.group_unmake_sweep_body), onClick = then { actions.onSweep(rider.number, false) })
            } else {
                RideHudListItem(
                    stringResource(R.string.group_make_sweep),
                    subtitle = if (sweep == null) stringResource(R.string.group_make_sweep_body) else stringResource(R.string.group_make_sweep_instead, sweep.shownName(context)),
                    onClick = then { actions.onSweep(rider.number, true) },
                )
            }
            GroupDivider()
            RideHudListItem(stringResource(R.string.group_make_leader), subtitle = stringResource(R.string.group_make_leader_body), onClick = then { onAsk(Question.HandOver(rider.number)) })
            GroupDivider()
        }
        RideHudListItem(stringResource(R.string.group_remove), titleColor = MaterialTheme.colorScheme.error, onClick = then { onAsk(Question.Remove(rider.number)) })
    }
}

@Composable
private fun Questions(question: Question?, ride: GroupRideState.InRide, actions: GroupActions, onDone: () -> Unit) {
    val context = LocalContext.current
    fun nameOf(number: Int) = ride.riders.firstOrNull { it.number == number }?.shownName(context).orEmpty()
    when (question) {
        null -> Unit
        Question.StartForAll -> Confirm(
            stringResource(R.string.group_start_title), stringResource(R.string.group_start_body), stringResource(R.string.group_start_ride), stringResource(R.string.map_prompt_action_not_now), onDone, actions.onStartForAll,
        )
        is Question.Remove -> Confirm(
            stringResource(R.string.group_remove_title, nameOf(question.number)), stringResource(R.string.group_remove_body), stringResource(R.string.group_remove), stringResource(R.string.group_keep_in_ride), onDone,
        ) { actions.onRemove(question.number) }
        is Question.HandOver -> Confirm(
            stringResource(R.string.group_hand_over_title, nameOf(question.number)), stringResource(R.string.group_hand_over_body), stringResource(R.string.group_make_leader), stringResource(R.string.common_cancel), onDone,
        ) { actions.onHandOver(question.number) }
    }
}

// Also shown over the map while riding, so it names nobody and asks for nothing but one tap.
@Composable
internal fun LeaveGroupSheet(ride: GroupRideState, phone: GroupPhone, actions: GroupActions) {
    GroupSheet(stringResource(if (ride is GroupRideState.Asked) R.string.group_cancel_title else R.string.group_leave_title), { actions.onAskToLeave(false) }) {
        LeaveChoices(ride, phone, actions)
    }
}

@Composable
internal fun LeaveChoices(ride: GroupRideState, phone: GroupPhone, actions: GroupActions) {
    val inRide = ride as? GroupRideState.InRide
    val isLeader = inRide?.isLeader == true
    val isAlone = inRide != null && inRide.riders.none { !it.isSelf && it.state.isInRide }
    var endsForAll by remember { mutableStateOf(false) }
    Text(
        stringResource(
            when {
                inRide == null -> R.string.group_cancel_body
                isAlone -> R.string.group_leave_body_alone
                isLeader && inRide.riders.any { it.role == RideRole.SWEEP && it.state.isInRide } -> R.string.group_leave_body_leader_sweep
                isLeader -> R.string.group_leave_body_leader
                else -> R.string.group_leave_body
            },
        ),
        style = MaterialTheme.typography.bodyLarge,
    )
    val wide = Modifier.fillMaxWidth()
    val followsGroup = phone.directionsRouteId != null
    when {
        inRide == null -> SheetButton(stringResource(R.string.group_cancel_request), null, actions.onLeave, wide)
        followsGroup -> {
            SheetButton(stringResource(R.string.group_leave_keep_directions), null, actions.onLeave, wide)
            SheetButton(stringResource(R.string.group_leave_end_ride), null, actions.onLeaveAndEndRide, wide)
        }
        else -> SheetButton(stringResource(R.string.group_leave), null, actions.onLeave, wide)
    }
    if (isLeader && inRide.isCreated && !isAlone) {
        SheetButton(stringResource(if (phone.isMoving) R.string.group_end_all_stop else R.string.group_end_all), null, { endsForAll = true }, wide, primary = false, enabled = !phone.isMoving)
    }
    SheetButton(stringResource(if (inRide == null) R.string.group_cancel_keep else R.string.group_stay), null, { actions.onAskToLeave(false) }, wide, primary = false)
    if (endsForAll) {
        Confirm(stringResource(R.string.group_end_all_title), stringResource(R.string.group_end_all_body), stringResource(R.string.group_end_all), stringResource(R.string.common_cancel), { endsForAll = false }, actions.onEndForEveryone)
    }
}
