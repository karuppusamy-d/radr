package net.techbuz.ridehud.ui.explore

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ElevatedFilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.ProFeature
import net.techbuz.ridehud.data.navigation.allowedFor
import net.techbuz.ridehud.data.navigation.requiresPro
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.domain.navigation.DROPPED_PIN
import net.techbuz.ridehud.domain.navigation.MAX_STOPS
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.stopLetter
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.RoutePlanState
import net.techbuz.ridehud.ui.components.ButtonLabel
import net.techbuz.ridehud.ui.components.ChoiceGroup
import net.techbuz.ridehud.ui.components.FitRow
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.i18n.descriptionRes
import net.techbuz.ridehud.ui.i18n.joinWithAnd
import net.techbuz.ridehud.ui.i18n.labelRes
import net.techbuz.ridehud.ui.title
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlin.math.abs

// More rows than this would leave no map on a small phone, so they fold into one.
internal const val TRIP_CARD_STOPS = 3

@Composable
internal fun TripCard(plan: RoutePlanState, onOpen: (RouteStop) -> Unit, onEdit: () -> Unit, onAddStop: () -> Unit, modifier: Modifier = Modifier) {
    val canEdit = !plan.isAddingStop
    MapCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                TripRow({ StartBadge() }, plan.start?.title() ?: stringResource(R.string.explore_your_location), onClick = null)
                if (plan.stops.size > TRIP_CARD_STOPS) {
                    val stopNames = plan.stops.joinToString { it.label }
                    TripRow({ LetterBadge("${plan.stops.size}") }, pluralStringResource(R.plurals.trip_stops_summary, plan.stops.size, plan.stops.size, stopNames), onEdit.takeIf { canEdit })
                } else {
                    plan.stops.forEachIndexed { i, stop -> TripRow({ LetterBadge(stopLetter(i)) }, stop.label, { onOpen(stop) }) }
                }
                val end = plan.destination?.let { RouteStop(it, plan.label.orEmpty()) }
                val endLabel = if (plan.label == null || plan.label == DROPPED_PIN) stringResource(R.string.explore_dropped_pin) else plan.label
                TripRow({ DestinationBadge() }, endLabel, end?.let { { onOpen(it) } })
            }
            if (plan.stops.isEmpty()) {
                IconButton(onClick = onAddStop, enabled = plan.canAddStop) { Icon(RideHudIcons.Plus, contentDescription = stringResource(R.string.trip_cd_search_stop)) }
            } else {
                IconButton(onClick = onEdit, enabled = canEdit) { Icon(RideHudIcons.Edit, contentDescription = stringResource(R.string.stop_editor_title)) }
            }
        }
    }
}

@Composable
private fun TripRow(badge: @Composable () -> Unit, text: String, onClick: (() -> Unit)?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().then(if (onClick == null) Modifier.heightIn(min = 40.dp) else Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick)),
    ) {
        badge()
        Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun StartBadge() {
    Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(14.dp).border(3.dp, MaterialTheme.colorScheme.primary, CircleShape))
    }
}

@Composable
internal fun LetterBadge(letter: String) {
    Box(Modifier.size(26.dp).border(2.dp, MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
        Text(letter, fontSize = 13.sp, lineHeight = 13.sp, fontWeight = FontWeight.Bold)
    }
}

// A filled dot, as on the map.
@Composable
internal fun DestinationBadge() {
    Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(18.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
    }
}

internal data class TripActions(
    val onClose: () -> Unit,
    val onProfile: (RiderProfile) -> Unit,
    val onRideStyle: (RideStyle) -> Unit,
    val onOpenPlans: (() -> Unit)?,
    val onOptions: () -> Unit,
    val onPlanFromHere: () -> Unit,
    val onAddStop: () -> Unit,
    val onShare: () -> Unit,
    val onStart: (useLiveGps: Boolean) -> Unit,
    val onReverse: () -> Unit = {},
    val onSaveTemplate: () -> Unit = {},
    // The free templates are used up and this build sells Pro.
    val templateNeedsPro: Boolean = false,
    // Null while there are no group rides.
    val onRideTogether: (() -> Unit)? = null,
)

@Composable
internal fun TripSummary(
    plan: RoutePlanState,
    entitlement: EntitlementState,
    settings: RideHudSettings,
    actions: TripActions,
    modifier: Modifier = Modifier,
    startFirst: Boolean = false,
    // Leaves only the time and distance, so the map has room to pick stops on.
    minimized: Boolean = false,
    onMinimize: (Boolean) -> Unit = {},
    // Says what the route's offline maps need, and opens the card about it.
    mapNote: String? = null,
    onMapNote: () -> Unit = {},
) {
    val context = LocalContext.current
    val swipe = rememberCardSwipe { down -> onMinimize(down) }
    val avoidText = avoidSummary(context, plan.avoid, plan.profile)
    BottomCard(modifier = modifier.nestedScroll(swipe).verticalScroll(rememberScrollState())) {
        val resizeLabel = stringResource(if (minimized) R.string.trip_cd_show_details else R.string.trip_cd_hide_details)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(MaterialTheme.shapes.small)
                    .clickable(onClickLabel = resizeLabel) { onMinimize(!minimized) }
                    .semantics(mergeDescendants = true) { heading() },
            ) {
                val route = plan.route
                val meters = route?.totalDistanceMeters
                Text(
                    text = when {
                        plan.isLocating -> stringResource(R.string.trip_finding_place)
                        plan.isRouting -> stringResource(R.string.trip_finding_route)
                        meters != null -> stringResource(
                            R.string.trip_duration_distance,
                            RideHudFormat.duration(context, RideHudFormat.previewMinutes(meters, plan.profile)),
                            RideHudFormat.distance(context, meters, settings.unitSystem),
                        )
                        else -> stringResource(R.string.trip_no_route)
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                val arrival = meters?.let {
                    stringResource(
                        R.string.trip_arrive_about,
                        RideHudFormat.clock(context, System.currentTimeMillis() + RideHudFormat.previewMinutes(it, plan.profile) * 60_000L),
                    )
                }
                val line = plan.error ?: when {
                    arrival != null && avoidText != null -> stringResource(R.string.trip_arrival_and_avoid, arrival, avoidText)
                    arrival != null -> arrival
                    avoidText != null -> avoidText
                    else -> ""
                }
                if (line.isNotEmpty()) {
                    Text(line, style = MaterialTheme.typography.bodyMedium, color = if (plan.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (minimized) {
                IconButton(onClick = { onMinimize(false) }) { Icon(RideHudIcons.ChevronUp, contentDescription = resizeLabel) }
            } else IconButton(onClick = actions.onOptions) {
                BadgedBox(badge = { if (avoidText != null) Badge() }) { Icon(RideHudIcons.Options, contentDescription = stringResource(R.string.trip_options_title)) }
            }
            IconButton(onClick = actions.onClose) { Icon(RideHudIcons.Close, contentDescription = stringResource(R.string.trip_cd_close)) }
        }
        if (startFirst && !minimized) TripButtons(plan, entitlement, actions)
        if (plan.isRouting) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (minimized) {
            AddStopHint(plan)
            return@BottomCard
        }
        if (mapNote != null) MapNote(mapNote, onMapNote)
        if (plan.route?.tollsUnchecked == true) {
            Text(stringResource(R.string.trip_tolls_unchecked), style = MaterialTheme.typography.bodySmall)
        }
        if (plan.start != null) {
            TextButton(onClick = actions.onPlanFromHere, enabled = !plan.isAddingStop) {
                Text(stringResource(R.string.trip_start_from_here))
            }
        }
        ProfilePicker(plan.profile, actions.onProfile)
        if (plan.profile == RiderProfile.MOTORCYCLE) RideStylePicker(plan, entitlement, actions.onRideStyle, actions.onOpenPlans)
        if (!startFirst) TripButtons(plan, entitlement, actions)
        if (settings.developerReplayEnabled) {
            FilledTonalButton(onClick = { actions.onStart(false) }, enabled = plan.canStart(entitlement), modifier = Modifier.fillMaxWidth()) {
                ButtonLabel(stringResource(R.string.trip_action_replay))
            }
        }
        if (plan.stops.isEmpty() || plan.isFull) AddStopHint(plan)
    }
}

@Composable
private fun MapNote(text: String, onOpen: () -> Unit) {
    Surface(onClick = onOpen, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Icon(RideHudIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun AddStopHint(plan: RoutePlanState) {
    val text = when {
        plan.canAddStop -> stringResource(R.string.trip_hint_add_stop)
        plan.destination != null && plan.isFull -> pluralStringResource(R.plurals.trip_max_stops_reached, MAX_STOPS, MAX_STOPS)
        else -> return
    }
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private val CARD_SWIPE = 32.dp

// Reports a swipe on a scrolling card, once per touch. A touch that first scrolls the card only scrolls it.
@Composable
private fun rememberCardSwipe(onSwipe: (down: Boolean) -> Unit): NestedScrollConnection {
    val report by rememberUpdatedState(onSwipe)
    val threshold = with(LocalDensity.current) { CARD_SWIPE.toPx() }
    return remember(threshold) {
        object : NestedScrollConnection {
            private var pulled = 0f
            private var settled = false

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || settled) return Offset.Zero
                if (consumed.y != 0f) settled = true else pulled += available.y
                if (!settled && abs(pulled) >= threshold) {
                    settled = true
                    report(pulled > 0f)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                pulled = 0f
                settled = false
                return Velocity.Zero
            }
        }
    }
}

@Composable
private fun TripButtons(plan: RoutePlanState, entitlement: EntitlementState, actions: TripActions) {
    FitRow(
        trailing = {
            FilledTonalIconButton(onClick = actions.onShare, enabled = plan.destination != null, modifier = Modifier.size(52.dp)) {
                Icon(RideHudIcons.Share, contentDescription = stringResource(R.string.share_trip_title))
            }
        },
    ) {
        SheetButton(stringResource(R.string.place_action_start), RideHudIcons.Navigation, { actions.onStart(true) }, enabled = plan.canStart(entitlement))
        SheetButton(stringResource(R.string.place_action_add_stop), RideHudIcons.Plus, actions.onAddStop, primary = false, enabled = plan.canAddStop)
    }
    if (actions.onRideTogether != null) {
        SheetButton(stringResource(R.string.group_ride_together), RideHudIcons.User, actions.onRideTogether, Modifier.fillMaxWidth(), primary = false, enabled = plan.destination != null && !plan.isAddingStop)
    }
    FitRow {
        TextButton(onClick = actions.onReverse, enabled = plan.canReverse) { ButtonLabel(stringResource(R.string.trip_reverse), RideHudIcons.Swap) }
        val save = stringResource(R.string.template_save)
        TextButton(onClick = actions.onSaveTemplate, enabled = plan.destination != null && !plan.isAddingStop) {
            ButtonLabel(if (actions.templateNeedsPro) stringResource(R.string.trip_style_pro, save) else save, RideHudIcons.Bookmark)
        }
    }
}

internal fun avoidSummary(context: Context, avoid: RouteAvoid, profile: RiderProfile): String? {
    val bicycle = profile == RiderProfile.BICYCLE
    val names = listOfNotNull(
        context.getString(R.string.trip_avoid_highways).takeIf { avoid.highways && !bicycle },
        context.getString(R.string.trip_avoid_tolls).takeIf { avoid.tolls && !bicycle },
        context.getString(R.string.trip_avoid_ferries).takeIf { avoid.ferries },
    )
    if (names.isEmpty()) return null
    return context.getString(R.string.trip_avoiding_summary, joinWithAnd(context, names))
}

@Composable
private fun ProfilePicker(profile: RiderProfile, onProfile: (RiderProfile) -> Unit) {
    val context = LocalContext.current
    ChoiceGroup(
        options = listOf(RiderProfile.MOTORCYCLE, RiderProfile.BICYCLE),
        selected = profile,
        onSelect = onProfile,
        label = { RideHudFormat.profile(context, it) },
        icon = { if (it == RiderProfile.MOTORCYCLE) RideHudIcons.Motorcycle else RideHudIcons.Bicycle },
    )
}

@Composable
private fun RideStylePicker(plan: RoutePlanState, entitlement: EntitlementState, onRideStyle: (RideStyle) -> Unit, onOpenPlans: (() -> Unit)?) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (style in listOf(RideStyle.BALANCED, RideStyle.FASTEST, RideStyle.CURVY, RideStyle.SCENIC)) {
            val locked = style.allowedFor(plan.profile, entitlement) != style
            if (locked && onOpenPlans == null) continue
            val styleLabel = stringResource(style.labelRes())
            ElevatedFilterChip(
                selected = !locked && style == (plan.route?.rideStyle ?: plan.requestedStyle),
                onClick = { if (locked) onOpenPlans?.invoke() else onRideStyle(style) },
                label = {
                    Text(
                        if (locked) stringResource(R.string.trip_style_pro, styleLabel) else styleLabel,
                    )
                },
            )
        }
    }
    val hint = when {
        plan.usedFallback -> stringResource(R.string.trip_style_fallback, stringResource(plan.requestedStyle.labelRes()))
        plan.error != null -> null
        plan.isRouting && plan.requestedStyle.requiresPro && !entitlement.hasAccess(ProFeature.ONLINE_STADIA_ROUTING) -> stringResource(R.string.trip_style_checking_pack)
        // The rider's own choice wins over the style, so the hint must not promise highways or tolls they turned off.
        plan.requestedStyle == RideStyle.FASTEST && (plan.avoid.highways || plan.avoid.tolls) -> null
        else -> plan.requestedStyle.descriptionRes()?.let { stringResource(it) }
    }
    if (hint != null) Text(hint, style = MaterialTheme.typography.bodySmall)
}

private val RouteAvoidSaver = listSaver<RouteAvoid, Boolean>(save = { listOf(it.highways, it.tolls, it.ferries) }, restore = { RouteAvoid(it[0], it[1], it[2]) })

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RouteOptionsSheet(avoid: RouteAvoid, profile: RiderProfile, onChange: (RouteAvoid) -> Unit, onDismiss: () -> Unit) {
    // Planned once, on closing: a request for every switch would use up a free rider's online requests.
    var chosen by rememberSaveable(stateSaver = RouteAvoidSaver) { mutableStateOf(avoid) }
    fun close() {
        if (chosen != avoid) onChange(chosen)
        onDismiss()
    }
    ModalBottomSheet(onDismissRequest = ::close) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).navigationBarsPadding()) {
            Text(stringResource(R.string.trip_options_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
            if (profile != RiderProfile.BICYCLE) {
                SwitchRow(stringResource(R.string.trip_option_avoid_highways), chosen.highways, { chosen = chosen.copy(highways = it) })
                SwitchRow(stringResource(R.string.trip_option_avoid_tolls), chosen.tolls, { chosen = chosen.copy(tolls = it) })
            }
            SwitchRow(stringResource(R.string.trip_option_avoid_ferries), chosen.ferries, { chosen = chosen.copy(ferries = it) })
            Text(stringResource(R.string.trip_options_footer), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
