package net.techbuz.ridehud.ui.group

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.group.PlannedRide
import net.techbuz.ridehud.data.group.RidePlan
import net.techbuz.ridehud.data.group.SharedRoutePlan
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.stopLetter
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.GroupDivider
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.SectionHeading
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.ui.explore.DestinationBadge
import net.techbuz.ridehud.ui.explore.LetterBadge
import net.techbuz.ridehud.ui.explore.SheetButton
import net.techbuz.ridehud.ui.explore.StartBadge
import net.techbuz.ridehud.ui.saved.EmptyText
import net.techbuz.ridehud.ui.saved.SavedPage
import kotlin.math.roundToInt

@Composable
internal fun CreateRideScreen(draft: CreateDraft, phone: GroupPhone, actions: GroupActions, contentPadding: PaddingValues) {
    if (draft.isPicking) {
        MeetingPointPage(draft, actions, contentPadding)
        return
    }
    val context = LocalContext.current
    SavedPage(stringResource(R.string.group_ride_together), actions.onBack, contentPadding) {
        NameField(stringResource(R.string.group_ride_name), draft.rideName, actions.onRideName, !draft.isCreating)
        NameField(stringResource(R.string.group_your_name), draft.riderName, actions.onRiderName, !draft.isCreating, last = true)
        SectionHeading(stringResource(R.string.group_shared_route))
        when (val plan = draft.plan) {
            null -> SurfaceGroup { GroupProgress(stringResource(R.string.group_planning)) }
            is RidePlan.Ready -> PlannedRoute(plan.ride, phone, actions, !draft.isCreating)
            RidePlan.TooLong -> ChangeTrip(R.string.group_plan_too_long, actions)
            is RidePlan.NotPlanned -> WhatIsMissing(plan.plan, draft.meetingPoint, phone, actions)
        }
        Consent(isLeader = true, draft.isAdult, actions.onAdult, !draft.isCreating)
        draft.failure?.let { GroupNote(it.text(context), RideHudIcons.Alert, isWarning = true) }
        if (draft.isCreating) {
            GroupProgress(stringResource(R.string.group_creating))
        } else {
            SheetButton(stringResource(R.string.group_create), null, actions.onCreate, Modifier.fillMaxWidth(), enabled = draft.canCreate)
        }
    }
}

// Exactly what the group will get, read back from the package.
@Composable
private fun PlannedRoute(ride: PlannedRide, phone: GroupPhone, actions: GroupActions, enabled: Boolean) {
    val context = LocalContext.current
    val route = ride.shared.route
    SurfaceGroup {
        MeetingPointRow(ride.shared.meetingPoint, actions, enabled)
        route.stops.forEachIndexed { i, stop ->
            GroupDivider()
            RideHudListItem(title = placeName(stop), leading = { LetterBadge(stopLetter(i)) })
        }
        GroupDivider()
        RideHudListItem(
            title = placeName(RouteStop(route.geometry.last(), route.destinationLabel)),
            subtitle = RideHudFormat.distance(context, route.totalDistanceMeters, phone.units),
            leading = { DestinationBadge() },
        )
    }
    if (ride.usesBasicRouter) GroupNote(stringResource(R.string.group_plan_basic_router), RideHudIcons.Alert, isWarning = true)
}

@Composable
private fun MeetingPointRow(place: RouteStop, actions: GroupActions, enabled: Boolean = true) {
    RideHudListItem(
        title = stringResource(R.string.group_meet_at, placeName(place)),
        subtitle = stringResource(R.string.group_meet_at_body),
        leading = { StartBadge() },
        trailing = { TextButton(onClick = { actions.onPickMeetingPoint(true) }, enabled = enabled) { Text(stringResource(R.string.group_change)) } },
    )
}

@Composable
private fun WhatIsMissing(plan: SharedRoutePlan, meetingPoint: RouteStop?, phone: GroupPhone, actions: GroupActions) {
    val context = LocalContext.current
    if (meetingPoint != null && plan !is SharedRoutePlan.UsesOwnPosition) SurfaceGroup { MeetingPointRow(meetingPoint, actions) }
    when (plan) {
        SharedRoutePlan.NeedsMeetingPoint -> GroupNote(
            stringResource(R.string.group_plan_needs_meeting_point),
            action = stringResource(R.string.group_meeting_point_choose),
            onAction = { actions.onPickMeetingPoint(true) },
        )
        SharedRoutePlan.UsesOwnPosition -> ChangeTrip(R.string.group_plan_own_position, actions)
        is SharedRoutePlan.MissingMaps -> {
            val missing = plan.gaps.gaps.sumOf { it.toMeters - it.fromMeters }.roundToInt()
            GroupNote(
                if (plan.isEstimate || missing == 0) stringResource(R.string.group_plan_missing_maps) else stringResource(R.string.group_plan_missing_maps_length, RideHudFormat.distance(context, missing, phone.units)),
                RideHudIcons.Download,
                isWarning = true,
            )
            MissingMaps(plan.gaps, phone, actions)
            SheetButton(stringResource(R.string.group_change_trip), null, actions.onBack, Modifier.fillMaxWidth(), primary = false)
        }
        is SharedRoutePlan.NoRoute -> {
            GroupNote(stringResource(R.string.group_plan_no_route), RideHudIcons.Alert, isWarning = true, action = stringResource(R.string.group_try_again), onAction = actions.onPlanAgain)
            SheetButton(stringResource(R.string.group_change_trip), null, actions.onBack, Modifier.fillMaxWidth(), primary = false)
        }
        is SharedRoutePlan.Planned -> Unit
    }
}

@Composable
private fun ChangeTrip(text: Int, actions: GroupActions) =
    GroupNote(stringResource(text), RideHudIcons.Alert, isWarning = true, action = stringResource(R.string.group_change_trip), onAction = actions.onBack)

@Composable
private fun MeetingPointPage(draft: CreateDraft, actions: GroupActions, contentPadding: PaddingValues) {
    SavedPage(stringResource(R.string.group_meeting_point_title), actions.onBack, contentPadding) {
        Text(stringResource(R.string.group_meeting_point_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = draft.query,
            onValueChange = actions.onSearch,
            label = { Text(stringResource(R.string.group_meeting_point_search)) },
            leadingIcon = { Icon(RideHudIcons.Search, contentDescription = null) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            modifier = Modifier.fillMaxWidth(),
        )
        if (draft.query.isNotBlank()) {
            when (val found = draft.found) {
                null -> GroupProgress(stringResource(R.string.group_meeting_point_searching))
                else -> SurfaceGroup {
                    if (found.isEmpty()) EmptyText(stringResource(R.string.group_meeting_point_not_found)) else Places(found, actions)
                }
            }
            return@SavedPage
        }
        val onTrip = draft.trip.meetingPoints
        if (onTrip.isNotEmpty()) {
            SectionHeading(stringResource(R.string.group_meeting_point_trip))
            SurfaceGroup { Places(onTrip, actions) }
        }
        if (draft.saved.isNotEmpty()) {
            SectionHeading(stringResource(R.string.group_meeting_point_saved))
            SurfaceGroup { Places(draft.saved, actions) }
        }
    }
}

@Composable
private fun Places(places: List<RouteStop>, actions: GroupActions) = places.forEachIndexed { i, place ->
    if (i > 0) GroupDivider()
    RideHudListItem(title = placeName(place), leadingIcon = RideHudIcons.Pin, onClick = { actions.onMeetingPoint(place) })
}
