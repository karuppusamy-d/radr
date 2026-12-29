package net.techbuz.ridehud.ui.group

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.group.GroupRegroup
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRider
import net.techbuz.ridehud.data.group.GroupRouteState
import net.techbuz.ridehud.data.group.RegroupStop
import net.techbuz.ridehud.data.group.RideLink
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RideRole
import net.techbuz.ridehud.data.group.SharedRoute
import net.techbuz.ridehud.data.group.alongCm
import net.techbuz.ridehud.data.group.canRegroupAt
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.GroupDivider
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.ui.explore.SheetButton
import net.techbuz.ridehud.ui.saved.SavedPage
import kotlin.math.roundToInt

// Further away than this, a tap on "I am here" is asked about once more. A position can be old, so it is never refused.
private const val AT_STOP_RADIUS_METERS = 500

// Where the group waits next, on the group page.
@Composable
internal fun RegroupPart(ride: GroupRideState.InRide, phone: GroupPhone, actions: GroupActions) {
    val regroup = ride.regroup ?: return
    regroup.everyoneAt?.let { Text(stringResource(R.string.group_checkin_everyone, placeName(it.place)), style = MaterialTheme.typography.bodyLarge) }
    val stop = regroup.active ?: return
    val open = stringResource(R.string.group_cd_checkins)
    SurfaceGroup {
        RideHudListItem(
            title = stringResource(R.string.group_line_regroup_here, placeName(stop.place)),
            subtitle = listOfNotNull(
                phone.line?.metersTo(stop)?.let { ahead(it, phone) },
                checkedInText(ride, regroup),
                stringResource(R.string.group_regroup_later).takeIf { (regroup.isChangeWaiting || regroup.isCheckInWaiting) && ride.link != RideLink.ONLINE },
            ).joinToString("\n"),
            leadingIcon = RideHudIcons.Flag,
            modifier = Modifier.semantics {
                onClick(open) {
                    actions.onShowCheckIn(stop)
                    true
                }
            },
            onClick = { actions.onShowCheckIn(stop) },
        )
    }
    if (distanceTo(stop, phone)?.let { it <= AT_STOP_RADIUS_METERS } == true) CheckInButton(ride, regroup, stop, phone, actions)
}

private val GroupRideState.InRide.onTheWay: List<GroupRider> get() = riders.filter { it.state == RideMemberState.JOINED || it.state == RideMemberState.STARTED }

@Composable
private fun checkedInText(ride: GroupRideState.InRide, regroup: GroupRegroup): String {
    val locale = AppLocales.effectiveLocale(LocalContext.current)
    return stringResource(R.string.group_checkin_count, RideHudFormat.formatInt(regroup.checkedIn.size, locale), RideHudFormat.formatInt(ride.onTheWay.size, locale))
}

// Null for a stop that is behind the rider, because its distance helps nobody.
@Composable
private fun ahead(meters: Int, phone: GroupPhone): String? = when {
    meters < -AT_STOP_METERS -> null
    meters < AT_STOP_METERS -> stringResource(R.string.group_regroup_here)
    else -> stringResource(R.string.group_regroup_ahead, RideHudFormat.distance(LocalContext.current, meters, phone.units))
}

// Without directions the phone may not know where on the line the leader is, and then the start says more than nothing.
@Composable
private fun whereOnRoute(stop: RegroupStop, phone: GroupPhone): String? {
    val meters = phone.line?.metersTo(stop) ?: return stringResource(R.string.group_regroup_from_start, RideHudFormat.distance(LocalContext.current, stop.alongMeters.roundToInt(), phone.units))
    return ahead(meters, phone)
}

private fun distanceTo(stop: RegroupStop, phone: GroupPhone): Int? = phone.position?.let { ReplayNavigationEngine.haversineMeters(it, stop.place.point).roundToInt() }

// The leader's page. Setting a stop needs a rider who has stopped, also in passenger mode.
@Composable
internal fun RegroupScreen(ride: GroupRideState.InRide, ui: GroupUi, phone: GroupPhone, actions: GroupActions, contentPadding: PaddingValues, routeMap: RouteMap) {
    val shared = (ride.route as? GroupRouteState.Ready)?.shared ?: return
    val regroup = ride.regroup ?: return
    val draft = ui.regroup ?: return
    val title = stringResource(R.string.group_regroup_stop)
    if (phone.isMoving) return SavedPage(title, actions.onBack, contentPadding) { Text(stringResource(R.string.group_regroup_moving), style = MaterialTheme.typography.bodyLarge) }
    if (draft.isPicking) return PickOnMap(shared, ui, draft, phone, actions, contentPadding, routeMap)
    val active = regroup.active
    val stops = (listOfNotNull(active) + regroup.stops + shared.regroupStops + draft.places.orEmpty()).distinctBy { it.alongCm }
        .filter { stop -> stop == active || (shared.canRegroupAt(stop) && stop.alongMeters >= (phone.line?.reachedMeters ?: 0.0) - AT_STOP_METERS) }.sortedBy { it.alongMeters }
    SavedPage(title, actions.onBack, contentPadding) {
        ui.failure?.let { GroupNote(it.text(LocalContext.current), RideHudIcons.Alert, isWarning = true) }
        SurfaceGroup {
            Column(Modifier.selectableGroup()) {
                for (stop in stops) {
                    StopRow(stop, isActive = stop.alongCm == active?.alongCm, isChosen = stop.alongCm == draft.chosen?.alongCm, phone, actions)
                    GroupDivider()
                }
            }
            if (draft.places == null) {
                GroupProgress(stringResource(R.string.group_meeting_point_searching))
                GroupDivider()
            }
            RideHudListItem(stringResource(R.string.group_regroup_pick), subtitle = stringResource(R.string.group_regroup_pick_body), leadingIcon = RideHudIcons.Map, onClick = { actions.onPickRegroup(true) })
        }
        GroupNote(stringResource(R.string.group_regroup_note), isFixed = true)
        SetButton(draft.chosen?.takeIf { it.alongCm != active?.alongCm }, actions)
        if (active != null) {
            TextButton(onClick = { actions.onClearRegroup(active) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(stringResource(R.string.group_regroup_clear), fontSize = 15.sp) }
        }
    }
}

@Composable
private fun SetButton(stop: RegroupStop?, actions: GroupActions) {
    if (stop != null) SheetButton(stringResource(R.string.group_regroup_set, placeName(stop.place)), RideHudIcons.Flag, actions.onSetRegroup, Modifier.fillMaxWidth())
}

@Composable
private fun StopRow(stop: RegroupStop, isActive: Boolean, isChosen: Boolean, phone: GroupPhone, actions: GroupActions) {
    RideHudListItem(
        title = placeName(stop.place),
        subtitle = listOfNotNull(whereOnRoute(stop, phone), stringResource(R.string.group_regroup_active).takeIf { isActive }).joinToString("\n"),
        leadingIcon = RideHudIcons.Flag,
        modifier = Modifier.selectable(isChosen, role = Role.RadioButton) { actions.onChooseRegroup(stop) },
        trailing = if (isChosen) ({ Icon(RideHudIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp)) }) else null,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickOnMap(shared: SharedRoute, ui: GroupUi, draft: RegroupDraft, phone: GroupPhone, actions: GroupActions, contentPadding: PaddingValues, routeMap: RouteMap) {
    BackHandler(onBack = actions.onBack)
    BoxWithConstraints {
        val half = maxHeight / 2
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text(stringResource(R.string.group_regroup_pick), fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = actions.onBack) { Icon(RideHudIcons.Back, contentDescription = stringResource(R.string.common_back)) } },
            )
            routeMap(shared, MapPick(draft.chosen?.place?.point) { point, name -> actions.onMapTap(point, name, phone.line?.reachedMeters) }, Modifier.fillMaxWidth().weight(1f))
            Column(
                Modifier.fillMaxWidth().heightIn(max = half).verticalScroll(rememberScrollState()).padding(16.dp).padding(bottom = contentPadding.calculateBottomPadding()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ui.failure?.let { GroupNote(it.text(LocalContext.current), RideHudIcons.Alert, isWarning = true) }
                // Read out, because nothing else tells a rider what the tap on the map did.
                Text(
                    stringResource(
                        when {
                            draft.picked == null -> R.string.group_regroup_tap
                            draft.isNotAhead -> R.string.group_regroup_not_ahead
                            draft.picked.isEmpty() -> R.string.group_regroup_off_route
                            draft.picked.size == 1 -> R.string.group_regroup_tapped
                            else -> R.string.group_regroup_twice
                        },
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (!draft.picked.isNullOrEmpty()) {
                    SurfaceGroup {
                        Column(Modifier.selectableGroup()) {
                            draft.picked.forEachIndexed { i, stop ->
                                if (i > 0) GroupDivider()
                                StopRow(stop, isActive = false, isChosen = stop.alongCm == draft.chosen?.alongCm, phone, actions)
                            }
                        }
                    }
                }
                SetButton(draft.chosen, actions)
            }
        }
    }
}

// Who has checked in where the group waits. It says no more than that, because the phone does not know more.
@Composable
internal fun CheckInScreen(ride: GroupRideState.InRide, ui: GroupUi, phone: GroupPhone, actions: GroupActions, contentPadding: PaddingValues) {
    val regroup = ride.regroup ?: return
    val stop = regroup.active ?: return
    val context = LocalContext.current
    SavedPage(placeName(stop.place), actions.onBack, contentPadding) {
        ui.failure?.let { GroupNote(it.text(context), RideHudIcons.Alert, isWarning = true) }
        ConnectionNote(ride.link, actions)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(checkedInText(ride, regroup), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
            phone.line?.metersTo(stop)?.let { ahead(it, phone) }?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        }
        CheckInButton(ride, regroup, stop, phone, actions)
        SurfaceGroup {
            val (here, others) = ride.onTheWay.partition { it.number in regroup.checkedIn }
            (here.sortedBy { regroup.checkedIn[it.number] ?: Long.MAX_VALUE } + others).forEachIndexed { i, rider ->
                if (i > 0) GroupDivider()
                CheckInRow(rider, ride, regroup)
            }
        }
        Text(stringResource(R.string.group_checkin_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CheckInRow(rider: GroupRider, ride: GroupRideState.InRide, regroup: GroupRegroup) {
    val context = LocalContext.current
    val name = rider.shownName(context)
    val at = regroup.checkedIn[rider.number]
    RideHudListItem(
        title = if (rider.isSelf) stringResource(R.string.group_you, name) else name,
        subtitle = listOfNotNull(
            when {
                rider.number !in regroup.checkedIn -> stringResource(R.string.group_checkin_not_yet)
                at == null -> stringResource(R.string.group_checkin_done)
                else -> stringResource(R.string.group_checkin_at, RideHudFormat.clock(context, at))
            },
            stringResource(R.string.group_regroup_later).takeIf { rider.isSelf && regroup.isCheckInWaiting && ride.link != RideLink.ONLINE },
        ).joinToString("\n"),
        leading = { Initial(rider.name?.initial()) },
        trailing = if (rider.role == RideRole.RIDER) null else ({ RoleBadge(rider.role) }),
    )
}

// Gone once the rider has checked in, or has arrived.
@Composable
private fun CheckInButton(ride: GroupRideState.InRide, regroup: GroupRegroup, stop: RegroupStop, phone: GroupPhone, actions: GroupActions) {
    val self = ride.onTheWay.firstOrNull { it.isSelf } ?: return
    if (self.number in regroup.checkedIn) return
    var asksFar by remember(stop.alongCm) { mutableStateOf<Int?>(null) }
    SheetButton(
        stringResource(R.string.group_checkin), RideHudIcons.Check,
        {
            val meters = distanceTo(stop, phone)
            if (meters != null && meters > AT_STOP_RADIUS_METERS) asksFar = meters else actions.onCheckIn(stop)
        },
        Modifier.fillMaxWidth().heightIn(min = TALL),
    )
    asksFar?.let { meters ->
        val distance = RideHudFormat.distance(LocalContext.current, meters, phone.units)
        Confirm(
            stringResource(R.string.group_checkin_far_title), stringResource(R.string.group_checkin_far_body, placeName(stop.place), distance), stringResource(R.string.group_checkin), stringResource(R.string.map_prompt_action_not_now), { asksFar = null },
        ) { actions.onCheckIn(stop) }
    }
}
