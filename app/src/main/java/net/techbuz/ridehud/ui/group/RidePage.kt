package net.techbuz.ridehud.ui.group

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import net.techbuz.ridehud.R
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.data.group.GroupGuest
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRider
import net.techbuz.ridehud.data.group.GroupRouteState
import net.techbuz.ridehud.data.group.LiveRider
import net.techbuz.ridehud.data.group.RideLink
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RidePhase
import net.techbuz.ridehud.data.group.RideRole
import net.techbuz.ridehud.data.group.SharedRoute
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

// What the rider is asked to confirm. Only numbers, so no name outlives the page.
private sealed interface Question {
    data object StartForAll : Question

    data class Remove(val number: Int) : Question

    data class HandOver(val number: Int) : Question

    data class Block(val number: Int) : Question
}

// The lobby, and the same page while the group rides.
@Composable
internal fun RidePage(ride: GroupRideState.InRide, ui: GroupUi, phone: GroupPhone, actions: GroupActions, contentPadding: PaddingValues, routeMap: RouteMap = { _, _, _ -> }, seen: GroupSeen = GroupSeen()) {
    val context = LocalContext.current
    var chosen by remember { mutableStateOf<Int?>(null) }
    var question by remember { mutableStateOf<Question?>(null) }
    var onMap by remember { mutableStateOf(false) }
    var choosesLook by remember { mutableStateOf(false) }
    val hold = rememberHold()
    val now = hold.keep(seen)
    val inRide = ride.riders.filter { it.state != RideMemberState.LEFT && it.state != RideMemberState.REMOVED }.inOrderOf(now.live)
    // Numbered only where pins on the map have to be told apart.
    val marks = if (ride.hasPositions) ride.riders.marks() else ride.riders.associate { it.number to it.name?.initial() }
    val places = now.live?.riders.orEmpty().associateBy { it.number }
    val rider = ride.riders.firstOrNull { it.number == chosen && !it.isSelf && it.state != RideMemberState.REMOVED }
    val guest = ride.guests.firstOrNull { it.number == chosen && ride.isLeader }
    val shared = (ride.route as? GroupRouteState.Ready)?.shared
    val shown = places[rider?.number]?.takeIf { onMap && it.shownPlace != null }
    val asked = question?.takeIf { it.fits(ride, ui.blocked) }
    // What no longer fits closes for good, and does not come back when it would fit again.
    LaunchedEffect(chosen, rider == null && guest == null) { if (rider == null && guest == null) chosen = null }
    LaunchedEffect(question, asked == null) { if (asked == null) question = null }
    LaunchedEffect(onMap, shown == null) { if (shown == null) onMap = false }

    if (rider != null && shown != null && shared != null) {
        RiderMapPage(rider.shownName(context), shown, shared, phone, contentPadding, routeMap) { onMap = false }
        return
    }
    SavedPage(ride.rideName.ifEmpty { stringResource(R.string.group_ride_together) }, actions.onBack, contentPadding, hold.modifier) {
        (ui.failure ?: ride.refusal)?.let { GroupNote(it.text(context), RideHudIcons.Alert, isWarning = true, action = stringResource(R.string.common_ok), onAction = actions.onDismissFailure) }
        ConnectionNote(ride.link, actions)
        if (!ride.isCreated) {
            GroupNote(stringResource(R.string.group_not_created), action = stringResource(R.string.group_try_again).takeUnless { ui.isBusy }, onAction = actions.onRetry)
        } else if (ride.isSending) {
            GroupNote(stringResource(R.string.group_still_sending), action = stringResource(R.string.group_send_now).takeUnless { ui.isBusy }, onAction = actions.onRetry)
        }
        if (ride.isKeyMissing) GroupNote(stringResource(R.string.group_key_missing), RideHudIcons.Key, isWarning = true)
        if (ride.hasPositions && !phone.hasPreciseLocation && ride.self?.state != RideMemberState.ARRIVED) {
            GroupNote(stringResource(R.string.group_live_no_precise), RideHudIcons.Pin, isWarning = true, action = stringResource(R.string.group_live_allow_precise), onAction = actions.onAllowLocation)
        }
        if (!ride.isLeader) {
            inRide.filter { it.number in ui.blocked }.forEach {
                GroupNote(
                    stringResource(R.string.group_blocked_note, it.shownName(context)) + " " + stringResource(R.string.group_block_body_rider),
                    action = stringResource(R.string.group_leave), onAction = { actions.onAskToLeave(true) },
                )
            }
        }
        Text(phaseText(ride), style = MaterialTheme.typography.bodyLarge)
        if (ride.isLeader && ride.guests.isNotEmpty()) Requests(ride.guests, ui.isBusy, actions) { chosen = it }
        TakeOver(ride, ui, phone, actions)
        RegroupPart(ride, phone, actions)
        MainButtons(ride, ui, phone, actions) { question = Question.StartForAll }
        SharedRoutePart(ride, ui, phone, actions)
        SectionHeading(stringResource(R.string.group_riders, RideHudFormat.formatInt(inRide.size, AppLocales.effectiveLocale(context))))
        // Without a connection everything below is as old as this.
        now.live?.staleMinutes?.let { Text(ride.oldLine(it).text(phone.units), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold) }
        SurfaceGroup {
            inRide.forEachIndexed { i, rider ->
                if (i > 0) GroupDivider()
                key(rider.number) { RiderRow(rider, marks[rider.number], stateOf(rider, ride, now, phone), ride.isLeader, onOpen = { chosen = rider.number }.takeIf { !rider.isSelf }) }
            }
        }
        if (ride.hasPositions) SurfaceGroup { RideHudListItem(title = stringResource(R.string.settings_rider_look_title), leadingIcon = RideHudIcons.Map, onClick = { choosesLook = true }) }
        // Somebody who left could still read what comes later, until the leader removes them.
        val gone = ride.riders.filter { it.state == RideMemberState.LEFT }
        if (gone.isNotEmpty()) {
            SectionHeading(stringResource(R.string.group_riders_left))
            SurfaceGroup {
                gone.forEachIndexed { i, rider ->
                    if (i > 0) GroupDivider()
                    RiderRow(rider, marks[rider.number], stringResource(rider.state.label), ride.isLeader, onOpen = { chosen = rider.number })
                }
            }
        }
        SheetButton(stringResource(if (ride.canEndForAll) R.string.group_leave_or_end else R.string.group_leave), RideHudIcons.LogOut, { actions.onAskToLeave(true) }, Modifier.fillMaxWidth(), primary = false)
        Text(stringResource(R.string.group_not_a_safety_service), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    if (rider != null) {
        val place = places[rider.number]
        RiderSheet(
            rider, place, phone.units, ride.isLeader, sweep = inRide.firstOrNull { it.role == RideRole.SWEEP }, rider.number in ui.blocked, ui.isBusy, onAsk = { question = it }, onReport = { actions.onReport("${ride.rideId}/${rider.number}", it) }, actions = actions,
            onShowOnMap = { onMap = true }.takeIf { place?.shownPlace != null && shared != null }, onDismiss = { chosen = null },
        )
    } else if (guest != null) {
        val name = guest.name ?: stringResource(R.string.group_request_unreadable)
        GroupSheet(name, { chosen = null }) { SafetyActions(guest.number in ui.blocked, ui.isBusy, { actions.onReport("${ride.rideId}/${guest.number}", name) }, { question = Question.Block(guest.number) }) { chosen = null } }
    }
    if (choosesLook) GroupSheet(stringResource(R.string.settings_rider_look_title), { choosesLook = false }) { RiderLookChoice(phone.riderLook, actions.onRiderLook); PositionRateChoice(phone.positionRate, actions.onPositionRate) }
    Questions(asked, ride, actions) { question = null }
}

// Where a rider is when this phone knows it, and otherwise what they have done. For this rider, what the others get to know.
@Composable
private fun stateOf(rider: GroupRider, ride: GroupRideState.InRide, seen: GroupSeen, phone: GroupPhone): String {
    val state = stringResource(rider.state.label)
    return when {
        !rider.isSelf -> seen.live?.riders?.firstOrNull { it.number == rider.number }?.status(LocalContext.current, phone.units) ?: state
        seen.sharing != null -> seen.sharing.text()
        ride.hasPositions && ride.phase == RidePhase.RIDING -> state + "\n" + stringResource(R.string.group_live_not_sharing)
        else -> state
    }
}

private fun Question.fits(ride: GroupRideState.InRide, blocked: Set<Int>): Boolean {
    fun stateOf(number: Int) = ride.riders.firstOrNull { it.number == number }?.state
    fun isThere(number: Int) = stateOf(number).let { it != null && it != RideMemberState.REMOVED }
    return when (this) {
        Question.StartForAll -> ride.isLeader && ride.phase == RidePhase.LOBBY
        is Question.HandOver -> ride.isLeader && stateOf(number)?.isInRide == true
        is Question.Remove -> ride.isLeader && isThere(number)
        is Question.Block -> number !in blocked && (isThere(number) || ride.guests.any { it.number == number })
    }
}

private val GroupRideState.InRide.isAlone: Boolean get() = riders.none { !it.isSelf && it.state.isInRide }

private val GroupRideState.InRide.canEndForAll: Boolean get() = isLeader && isCreated && !isAlone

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
private fun Requests(guests: List<GroupGuest>, isBusy: Boolean, actions: GroupActions, onOpen: (Int) -> Unit) {
    SectionHeading(stringResource(R.string.group_requests))
    SurfaceGroup {
        guests.forEachIndexed { i, guest ->
            if (i > 0) GroupDivider()
            val name = guest.name ?: stringResource(R.string.group_request_unreadable)
            Column {
                val details = stringResource(R.string.group_live_cd_details, name)
                RideHudListItem(
                    title = name,
                    modifier = Modifier.semantics {
                        onClick(details) {
                            onOpen(guest.number)
                            true
                        }
                    },
                    leading = { Initial(guest.name?.initial()) },
                    onClick = { onOpen(guest.number) },
                )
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

internal val RideMemberState.isInRide: Boolean get() = this == RideMemberState.JOINED || this == RideMemberState.STARTED || this == RideMemberState.ARRIVED

@Composable
private fun MainButtons(ride: GroupRideState.InRide, ui: GroupUi, phone: GroupPhone, actions: GroupActions, onAskToStart: () -> Unit) {
    val route = (ride.route as? GroupRouteState.Ready)?.shared?.route
    val own = ride.self?.state
    if (ride.phase == RidePhase.RIDING && route != null && phone.directionsRouteId != route.routeId && (own == RideMemberState.JOINED || own == RideMemberState.STARTED)) {
        SheetButton(stringResource(if (own == RideMemberState.STARTED) R.string.group_continue_riding else R.string.group_start_riding), RideHudIcons.Navigation, actions.onStartRiding, Modifier.fillMaxWidth())
        if (ride.hasPositions && phone.hasPreciseLocation) Text(stringResource(R.string.group_live_start_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (!ride.isLeader || !ride.isCreated) return
    if (ui.isBusy) {
        GroupProgress(stringResource(R.string.group_sending))
        return
    }
    FitRow(mainActionLast = true) {
        SheetButton(stringResource(R.string.group_invite), RideHudIcons.Plus, actions.onInvite, primary = false, enabled = ride.inviteLink != null)
        if (ride.phase == RidePhase.LOBBY) SheetButton(stringResource(R.string.group_start_ride), null, onAskToStart, enabled = !ride.isSending)
        if (ride.regroup != null) SheetButton(stringResource(R.string.group_regroup_stop), RideHudIcons.Flag, { actions.onOpenRegroup(phone.line?.reachedMeters) }, primary = false)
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
    val route = shared.route
    SurfaceGroup {
        RideHudListItem(
            title = stringResource(R.string.group_meet_at, placeName(shared.meetingPoint)),
            subtitle = if (inLobby) distanceFromRider(shared.meetingPoint, phone) else null,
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
internal fun Initial(mark: String?) = AvatarBadge(mark, Modifier.clearAndSetSemantics {})

@Composable
private fun RiderRow(rider: GroupRider, mark: String?, state: String, isManaged: Boolean, onOpen: (() -> Unit)?) {
    val context = LocalContext.current
    val name = rider.shownName(context)
    val manage = stringResource(if (isManaged) R.string.group_cd_manage else R.string.group_live_cd_details, name)
    RideHudListItem(
        title = if (rider.isSelf) stringResource(R.string.group_you, name) else name,
        modifier = if (onOpen == null) Modifier else Modifier.semantics {
            onClick(manage) {
                onOpen()
                true
            }
        },
        subtitle = state,
        leading = { Initial(mark) },
        onClick = onOpen,
        trailing = when (rider.role) {
            RideRole.RIDER -> null
            else -> ({
                RoleBadge(rider.role)
                // A row draws its own only without anything else at its end.
                if (onOpen != null) Icon(RideHudIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            })
        },
    )
}

@Composable
internal fun RoleBadge(role: RideRole) = when (role) {
    RideRole.LEADER -> SyncBadge(stringResource(R.string.group_leader), SyncTone.OK)
    RideRole.SWEEP -> SyncBadge(stringResource(R.string.group_sweep), SyncTone.GUEST)
    RideRole.RIDER -> Unit
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GroupSheet(title: String, onDismiss: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp).navigationBarsPadding(),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}

@Composable
private fun RiderSheet(
    rider: GroupRider,
    place: LiveRider?,
    units: UnitSystem,
    isManaged: Boolean,
    sweep: GroupRider?,
    isBlocked: Boolean,
    isBusy: Boolean,
    onAsk: (Question) -> Unit,
    onReport: (name: String) -> Unit,
    actions: GroupActions,
    onShowOnMap: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val hold = rememberHold()
    val now = hold.keep(place)
    val name = rider.shownName(LocalContext.current)
    GroupSheet(name, onDismiss, hold.modifier) {
        if (now != null) RiderFacts(now, units, onShowOnMap)
        if (isManaged) RiderActions(rider, sweep, isBusy, onAsk, actions, onDismiss)
        SafetyActions(isBlocked, isBusy, { onReport(name) }, { onAsk(Question.Block(rider.number)) }, onDismiss)
    }
}

// Two things that have nothing to do with each other: one tells support, the other keeps the two apart.
@Composable
internal fun SafetyActions(isBlocked: Boolean, isBusy: Boolean, onReport: () -> Unit, onBlock: () -> Unit, onDismiss: () -> Unit) {
    SurfaceGroup {
        RideHudListItem(stringResource(R.string.group_report), subtitle = stringResource(R.string.group_report_body), onClick = {
            onDismiss()
            onReport()
        })
        if (!isBlocked) {
            GroupDivider()
            RideHudListItem(
                stringResource(R.string.group_block),
                subtitle = stringResource(R.string.group_block_short),
                titleColor = MaterialTheme.colorScheme.run { if (isBusy) onSurfaceVariant else error },
                onClick = {
                    onDismiss()
                    onBlock()
                }.takeUnless { isBusy },
            )
        }
    }
}

@Composable
private fun RiderActions(rider: GroupRider, sweep: GroupRider?, isBusy: Boolean, onAsk: (Question) -> Unit, actions: GroupActions, onDismiss: () -> Unit) {
    val context = LocalContext.current
    // Off while another command runs, because it would not be done.
    fun then(action: () -> Unit): (() -> Unit)? = {
        onDismiss()
        action()
    }.takeUnless { isBusy }
    val color = MaterialTheme.colorScheme.run { if (isBusy) onSurfaceVariant else onSurface }
    if (isBusy) GroupProgress(stringResource(R.string.group_sending))
    SurfaceGroup {
        if (rider.state.isInRide) {
            if (rider.role == RideRole.SWEEP) {
                RideHudListItem(stringResource(R.string.group_unmake_sweep), subtitle = stringResource(R.string.group_unmake_sweep_body), titleColor = color, onClick = then { actions.onSweep(rider.number, false) })
            } else {
                RideHudListItem(
                    stringResource(R.string.group_make_sweep),
                    subtitle = if (sweep == null) stringResource(R.string.group_make_sweep_body) else stringResource(R.string.group_make_sweep_instead, sweep.shownName(context)),
                    titleColor = color,
                    onClick = then { actions.onSweep(rider.number, true) },
                )
            }
            GroupDivider()
            RideHudListItem(stringResource(R.string.group_make_leader), subtitle = stringResource(R.string.group_make_leader_body), titleColor = color, onClick = then { onAsk(Question.HandOver(rider.number)) })
            GroupDivider()
        }
        RideHudListItem(stringResource(R.string.group_remove), titleColor = if (isBusy) color else MaterialTheme.colorScheme.error, onClick = then { onAsk(Question.Remove(rider.number)) })
    }
}

@Composable
private fun Questions(question: Question?, ride: GroupRideState.InRide, actions: GroupActions, onDone: () -> Unit) {
    val context = LocalContext.current
    val guest = ride.guests.firstOrNull { it.number == (question as? Question.Block)?.number }
    val unnamed = stringResource(R.string.group_blocked_unnamed)
    fun nameOf(number: Int) = ride.riders.firstOrNull { it.number == number }?.shownName(context) ?: guest?.name ?: unnamed
    when (question) {
        null -> Unit
        Question.StartForAll -> Confirm(
            stringResource(R.string.group_start_title), stringResource(R.string.group_start_body), stringResource(R.string.group_start_ride), stringResource(R.string.map_prompt_action_not_now), onDone, actions.onStartForAll,
        )
        is Question.Remove -> Confirm(
            stringResource(R.string.group_remove_title, nameOf(question.number)), stringResource(R.string.group_remove_body) + "\n\n" + stringResource(R.string.group_report_first), stringResource(R.string.group_remove), stringResource(R.string.group_keep_in_ride), onDone,
        ) { actions.onRemove(question.number) }
        is Question.HandOver -> Confirm(
            stringResource(R.string.group_hand_over_title, nameOf(question.number)), stringResource(R.string.group_hand_over_body), stringResource(R.string.group_make_leader), stringResource(R.string.common_cancel), onDone,
        ) { actions.onHandOver(question.number) }
        is Question.Block -> {
            val now = when {
                guest != null -> R.string.group_block_body_guest
                ride.isLeader -> R.string.group_block_body_leader
                else -> R.string.group_block_body_rider
            }
            val body = listOfNotNull(R.string.group_block_body, now, R.string.group_report_first.takeIf { ride.isLeader })
            Confirm(
                stringResource(R.string.group_block_title, nameOf(question.number)), body.map { stringResource(it) }.joinToString("\n\n"), stringResource(R.string.group_block),
                stringResource(R.string.common_cancel), onDone,
            ) { actions.onBlock(question.number) }
        }
    }
}

// Also shown over the map while riding, so it names nobody and asks for nothing but one tap.
@Composable
internal fun LeaveGroupSheet(ride: GroupRideState, isBusy: Boolean, phone: GroupPhone, actions: GroupActions, isSharing: Boolean = false) {
    GroupSheet(stringResource(if (ride is GroupRideState.Asked) R.string.group_cancel_title else R.string.group_leave_title), { actions.onAskToLeave(false) }) {
        if (isSharing) Text(stringResource(R.string.group_live_leave), style = MaterialTheme.typography.bodyLarge)
        LeaveChoices(ride, isBusy, phone, actions)
    }
}

// One way is the first choice, and the ways that end something look like it.
@Composable
private fun LeaveChoices(ride: GroupRideState, isBusy: Boolean, phone: GroupPhone, actions: GroupActions) {
    val inRide = ride as? GroupRideState.InRide
    val isLeader = inRide?.isLeader == true
    val canEndForAll = inRide?.canEndForAll == true
    var endsForAll by remember { mutableStateOf(false) }
    val mayAsk = canEndForAll && !phone.isMoving
    LaunchedEffect(mayAsk) { if (!mayAsk) endsForAll = false }
    Text(
        stringResource(
            when {
                inRide == null -> R.string.group_cancel_body
                inRide.isAlone -> R.string.group_leave_body_alone
                isLeader && inRide.riders.any { it.role == RideRole.SWEEP && it.state.isInRide } -> R.string.group_leave_body_leader_sweep
                isLeader -> R.string.group_leave_body_leader
                else -> R.string.group_leave_body
            },
        ),
        style = MaterialTheme.typography.bodyLarge,
    )
    val scheme = MaterialTheme.colorScheme
    when {
        inRide == null -> TallButton(stringResource(R.string.group_cancel_request), actions.onLeave)
        phone.directionsRouteId != null -> {
            TallButton(stringResource(R.string.group_leave_keep_directions), actions.onLeave)
            TallButton(stringResource(R.string.group_leave_end_ride), actions.onLeaveAndEndRide, ButtonDefaults.buttonColors(scheme.errorContainer, scheme.onErrorContainer))
        }
        else -> TallButton(stringResource(R.string.group_leave), actions.onLeave)
    }
    if (canEndForAll) {
        if (isBusy) GroupProgress(stringResource(R.string.group_sending))
        TallButton(
            stringResource(if (phone.isMoving) R.string.group_end_all_stop else R.string.group_end_all), { endsForAll = true },
            ButtonDefaults.buttonColors(scheme.error, scheme.onError), enabled = mayAsk && !isBusy,
        )
    }
    TextButton(onClick = { actions.onAskToLeave(false) }, modifier = Modifier.fillMaxWidth().heightIn(min = TALL)) {
        Text(stringResource(if (inRide == null) R.string.group_cancel_keep else R.string.group_stay), fontSize = 16.sp, textAlign = TextAlign.Center)
    }
    if (endsForAll && mayAsk) {
        Confirm(stringResource(R.string.group_end_all_title), stringResource(R.string.group_end_all_body), stringResource(R.string.group_end_all), stringResource(R.string.common_cancel), { endsForAll = false }, actions.onEndForEveryone)
    }
}

// As in the question about ending the ride, for gloves.
internal val TALL = 60.dp

@Composable
private fun TallButton(text: String, onClick: () -> Unit, colors: ButtonColors = ButtonDefaults.buttonColors(), enabled: Boolean = true) =
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = TALL), enabled, colors = colors) { Text(text, fontSize = 16.sp, textAlign = TextAlign.Center) }
