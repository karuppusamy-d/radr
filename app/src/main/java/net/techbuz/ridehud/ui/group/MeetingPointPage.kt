package net.techbuz.ridehud.ui.group

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.map.MapTap
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.GroupDivider
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.SectionHeading
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.ui.explore.SheetButton
import net.techbuz.ridehud.ui.saved.EmptyText
import kotlin.math.roundToInt

// A map to choose on. The [line] can start where the leader is, so it is only for this phone.
internal class MapChoice(val line: List<GeoPoint>, val pins: List<GeoPoint>, val chosen: GeoPoint?, val aim: MapAim, val onTap: (MapTap) -> Unit, val onMoved: () -> Unit) : MapUse

// The map and the list only check a place. The button takes it.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MeetingPointPage(draft: CreateDraft, meeting: MeetingDraft, phone: GroupPhone, actions: GroupActions, contentPadding: PaddingValues, routeMap: RouteMap) {
    BackHandler(onBack = actions.onBack)
    LaunchedEffect(phone.position != null) { phone.position?.let(actions.onMeetingPosition) }
    val isSearching = meeting.query != null
    val focus = LocalFocusManager.current
    LaunchedEffect(isSearching) { if (!isSearching) focus.clearFocus() }
    val bottom = contentPadding.calculateBottomPadding()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val mapHeight = meetingMapHeight(maxHeight - bottom, LocalDensity.current.fontScale)
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text(stringResource(R.string.group_meeting_point_title), fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = actions.onBack) { Icon(RideHudIcons.Back, contentDescription = stringResource(R.string.common_back)) } },
            )
            OutlinedTextField(
                value = meeting.query.orEmpty(),
                onValueChange = actions.onSearch,
                label = { Text(stringResource(R.string.group_meeting_point_search)) },
                leadingIcon = { Icon(RideHudIcons.Search, contentDescription = null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 10.dp).onFocusChanged { if (it.isFocused && !isSearching) actions.onSearch("") },
            )
            Box(Modifier.fillMaxWidth().weight(1f)) {
                // Stays under the search, so that the map comes back as the leader left it.
                Column(if (isSearching) Modifier.fillMaxSize().clearAndSetSemantics {} else Modifier.fillMaxSize()) {
                    if (mapHeight != null) {
                        val description = stringResource(R.string.group_meeting_point_cd_map)
                        val use = MapChoice(draft.preview, meeting.suggested.orEmpty().map { it.point }, meeting.chosen?.point, meeting.aim, actions.onMeetingTap, actions.onMeetingMapMoved)
                        routeMap(null, use, Modifier.fillMaxWidth().height(mapHeight).semantics { contentDescription = description })
                    }
                    PlaceLists(draft, meeting, phone, actions, hasMap = mapHeight != null, Modifier.weight(1f))
                    ConfirmPlace(draft, meeting, phone, actions, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = bottom + 12.dp))
                }
                if (isSearching) SearchResults(meeting, phone, actions, bottom)
            }
        }
    }
}

// Null when the list would become too short beside it. A warning does not count, so that no tap takes the map away.
internal fun meetingMapHeight(page: Dp, fontScale: Float): Dp? {
    val map = page * MAP_SHARE
    val field = maxOf(56.dp, 40.dp * fontScale) + 10.dp
    val button = maxOf(52.dp, 40.dp * fontScale + 16.dp) + 20.dp
    return map.takeIf { page - TOP_BAR - field - button - map >= SHORTEST_LIST }
}

@Composable
private fun PlaceLists(draft: CreateDraft, meeting: MeetingDraft, phone: GroupPhone, actions: GroupActions, hasMap: Boolean, modifier: Modifier) {
    val scroll = rememberScrollState()
    // The first row, which a tap on the map has just changed.
    LaunchedEffect(meeting.added?.point) { if (meeting.added != null) scroll.animateScrollTo(0) }
    Column(modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            stringResource(if (hasMap) R.string.group_meeting_point_body_map else R.string.group_meeting_point_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Read out, because nothing else says what a tap on the map did.
            meeting.added?.let { Places(R.string.group_meeting_point_chosen, listOf(it), meeting, phone, actions, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            Places(R.string.group_meeting_point_trip, meeting.onTrip, meeting, phone, actions)
            val nearby = if (draft.preview.size >= 2) R.string.group_meeting_point_along else R.string.group_meeting_point_around
            when {
                meeting.suggested == null -> {
                    SectionHeading(stringResource(nearby))
                    SurfaceGroup { GroupProgress(stringResource(R.string.group_meeting_point_searching)) }
                }
                meeting.gap != null -> {
                    Text(stringResource(R.string.group_meeting_point_need_map), style = MaterialTheme.typography.bodyLarge)
                    MissingMaps(meeting.gap, phone, actions)
                }
                else -> Places(nearby, meeting.suggested, meeting, phone, actions)
            }
            Places(R.string.group_meeting_point_saved, meeting.saved, meeting, phone, actions)
        }
    }
}

@Composable
private fun Places(heading: Int, places: List<MeetingPlace>, meeting: MeetingDraft, phone: GroupPhone, actions: GroupActions, modifier: Modifier = Modifier) {
    if (places.isEmpty()) return
    SectionHeading(stringResource(heading))
    SurfaceGroup {
        places.forEachIndexed { i, place ->
            if (i > 0) GroupDivider()
            val isChosen = place == meeting.chosen
            RideHudListItem(
                title = placeName(place.place),
                subtitle = facts(place, phone, isUnmapped = place.point in meeting.unmapped),
                leadingIcon = place.icon,
                modifier = modifier.selectable(isChosen, role = Role.RadioButton) { actions.onMeetingPlace(place) },
                trailing = if (isChosen) ({ Icon(RideHudIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp)) }) else null,
            )
        }
    }
}

@Composable
private fun facts(place: MeetingPlace, phone: GroupPhone, isUnmapped: Boolean): String? {
    val away = phone.position?.let { RideHudFormat.distance(LocalContext.current, ReplayNavigationEngine.haversineMeters(it, place.point).roundToInt(), phone.units) }
    val where = when {
        place.detail == null -> distanceFromRider(place.place, phone)
        away == null -> place.detail
        else -> stringResource(R.string.place_subtitle_distance_pair, place.detail, away)
    }
    return listOfNotNull(where, stringResource(R.string.group_meeting_point_no_map).takeIf { isUnmapped }).joinToString("\n").ifEmpty { null }
}

private val MeetingPlace.icon: ImageVector
    get() = when (type) {
        MeetingType.FUEL -> RideHudIcons.Fuel
        MeetingType.TEA -> RideHudIcons.Cup
        MeetingType.MEAL -> RideHudIcons.Meal
        null -> RideHudIcons.Pin
    }

@Composable
private fun ConfirmPlace(draft: CreateDraft, meeting: MeetingDraft, phone: GroupPhone, actions: GroupActions, modifier: Modifier) {
    val chosen = meeting.chosen
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (chosen != null && chosen.point.isCloseTo(draft.privatePlaces(phone.position))) GroupNote(stringResource(R.string.group_meeting_point_close), RideHudIcons.Alert, isWarning = true)
        SheetButton(
            if (chosen == null) stringResource(R.string.group_meeting_point_choose) else stringResource(R.string.group_meet_at, placeName(chosen.place)),
            null, actions.onMeetHere, Modifier.fillMaxWidth(), enabled = chosen != null, maxLines = 2,
        )
    }
}

@Composable
private fun SearchResults(meeting: MeetingDraft, phone: GroupPhone, actions: GroupActions, bottom: Dp) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = bottom + 16.dp)) {
            val found = meeting.found
            when {
                meeting.query.isNullOrBlank() -> Unit
                found == null -> GroupProgress(stringResource(R.string.group_meeting_point_searching))
                else -> SurfaceGroup {
                    if (found.isEmpty()) EmptyText(stringResource(R.string.group_meeting_point_not_found))
                    found.forEachIndexed { i, place ->
                        if (i > 0) GroupDivider()
                        RideHudListItem(title = placeName(place.place), subtitle = facts(place, phone, isUnmapped = false), leadingIcon = RideHudIcons.Pin, onClick = { actions.onMeetingPlace(place) })
                    }
                }
            }
        }
    }
}

private const val MAP_SHARE = 0.3f
private val TOP_BAR = 88.dp
private val SHORTEST_LIST = 160.dp
