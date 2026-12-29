package net.techbuz.ridehud.ui.group

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.group.PlannedRide
import net.techbuz.ridehud.data.group.RidePlan
import net.techbuz.ridehud.data.group.SharedRoute
import net.techbuz.ridehud.data.group.SharedRoutePlan
import net.techbuz.ridehud.domain.navigation.GeoPoint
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
internal fun CreateRideScreen(draft: CreateDraft, phone: GroupPhone, actions: GroupActions, contentPadding: PaddingValues, routeMap: RouteMap) {
    if (draft.isPicking) {
        MeetingPointPage(draft, actions, contentPadding)
        return
    }
    val planned = (draft.plan as? RidePlan.Ready)?.ride?.shared
    if (draft.showsRoute && planned != null) {
        RoutePage(planned, phone, actions, contentPadding, routeMap)
        return
    }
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
        Consent(isLeader = true, draft.showsPositions, draft.isAdult, actions.onAdult, !draft.isCreating)
        draft.failure?.let { RefusedNote(it, phone, actions) }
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
        MeetingPointRow(ride.shared.meetingPoint, phone, actions, enabled)
        route.stops.forEachIndexed { i, stop ->
            GroupDivider()
            RideHudListItem(title = placeName(stop), leading = { LetterBadge(stopLetter(i)) })
        }
        GroupDivider()
        RideHudListItem(
            title = placeName(RouteStop(route.geometry.last(), route.destinationLabel)),
            subtitle = RideHudFormat.distance(context, route.totalDistanceMeters, phone.units),
            leading = { DestinationBadge() },
            trailing = { TextButton(onClick = { actions.onShowRoute(true) }) { Text(stringResource(R.string.group_see_route)) } },
        )
    }
    if (ride.usesBasicRouter) GroupNote(stringResource(R.string.group_plan_basic_router), RideHudIcons.Alert, isWarning = true)
}

@Composable
private fun MeetingPointRow(place: RouteStop, phone: GroupPhone, actions: GroupActions, enabled: Boolean = true) {
    RideHudListItem(
        title = stringResource(R.string.group_meet_at, placeName(place)),
        subtitle = listOfNotNull(distanceFromRider(place, phone), stringResource(R.string.group_meet_at_body)).joinToString("\n"),
        leading = { StartBadge() },
        trailing = { TextButton(onClick = { actions.onPickMeetingPoint(true) }, enabled = enabled) { Text(stringResource(R.string.group_change)) } },
    )
}

// What a tap on the map of the shared route does, and the place it has chosen.
internal class MapPick(val chosen: GeoPoint?, val onTap: (GeoPoint, name: String?) -> Unit) : MapUse

// The places that the map shows when it opens. It also has the pins of the riders and of this one.
internal class MapLook(val at: List<GeoPoint>) : MapUse

internal sealed interface MapUse

// Draws a shared route on the map of the app. The pages only know where it goes, so tests and previews need no map. Without a [MapUse] it shows the planned route.
internal typealias RouteMap = @Composable (SharedRoute, MapUse?, Modifier) -> Unit

// Only to look at, so that the leader knows what the group will get.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoutePage(shared: SharedRoute, phone: GroupPhone, actions: GroupActions, contentPadding: PaddingValues, routeMap: RouteMap) {
    BackHandler(onBack = actions.onBack)
    val route = shared.route
    BoxWithConstraints {
        val half = maxHeight / 2
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text(stringResource(R.string.group_shared_route), fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = actions.onBack) { Icon(RideHudIcons.Back, contentDescription = stringResource(R.string.common_back)) } },
            )
            routeMap(shared, null, Modifier.fillMaxWidth().weight(1f))
            // Measured first, so the map gets all that a short list leaves.
            Column(Modifier.fillMaxWidth().heightIn(max = half).verticalScroll(rememberScrollState()).padding(bottom = contentPadding.calculateBottomPadding())) {
                RideHudListItem(
                    title = stringResource(R.string.group_meet_at, placeName(shared.meetingPoint)),
                    subtitle = listOfNotNull(distanceFromRider(shared.meetingPoint, phone), stringResource(R.string.group_meet_at_body)).joinToString("\n"),
                    leadingIcon = RideHudIcons.Pin,
                )
                route.stops.forEachIndexed { i, stop -> RideHudListItem(title = placeName(stop), leading = { LetterBadge(stopLetter(i)) }) }
                RideHudListItem(
                    title = placeName(RouteStop(route.geometry.last(), route.destinationLabel)),
                    subtitle = RideHudFormat.distance(LocalContext.current, route.totalDistanceMeters, phone.units),
                    leading = { DestinationBadge() },
                )
            }
        }
    }
}

@Composable
private fun WhatIsMissing(plan: SharedRoutePlan, meetingPoint: RouteStop?, phone: GroupPhone, actions: GroupActions) {
    val context = LocalContext.current
    if (meetingPoint != null && plan !is SharedRoutePlan.UsesOwnPosition) SurfaceGroup { MeetingPointRow(meetingPoint, phone, actions) }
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
