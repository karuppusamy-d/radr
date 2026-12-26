package com.radr.app.ui.explore

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.radr.app.R
import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.ProFeature
import com.radr.app.data.navigation.allowedFor
import com.radr.app.data.navigation.requiresPro
import com.radr.app.data.settings.RadrSettings
import com.radr.app.domain.navigation.DROPPED_PIN
import com.radr.app.domain.navigation.MAX_STOPS
import com.radr.app.domain.navigation.RouteAvoid
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.domain.navigation.stopLetter
import com.radr.app.ui.RadrFormat
import com.radr.app.ui.RoutePlanState
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.i18n.descriptionRes
import com.radr.app.ui.i18n.joinWithAnd
import com.radr.app.ui.i18n.labelRes
import com.radr.app.ui.title
import com.radr.core.protocol.RiderProfile
import com.radr.offline.valhalla.RideStyle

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
                IconButton(onClick = onAddStop, enabled = plan.canAddStop) { Icon(RadrIcons.Plus, contentDescription = stringResource(R.string.trip_cd_search_stop)) }
            } else {
                IconButton(onClick = onEdit, enabled = canEdit) { Icon(RadrIcons.Edit, contentDescription = stringResource(R.string.stop_editor_title)) }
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
)

@Composable
internal fun TripSummary(plan: RoutePlanState, entitlement: EntitlementState, settings: RadrSettings, actions: TripActions, modifier: Modifier = Modifier, startFirst: Boolean = false) {
    val context = LocalContext.current
    val avoidText = avoidSummary(context, plan.avoid, plan.profile)
    BottomCard(modifier = modifier.verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                val route = plan.route
                val meters = route?.totalDistanceMeters
                Text(
                    text = when {
                        plan.isLocating -> stringResource(R.string.trip_finding_place)
                        plan.isRouting -> stringResource(R.string.trip_finding_route)
                        meters != null -> stringResource(
                            R.string.trip_duration_distance,
                            RadrFormat.duration(context, RadrFormat.previewMinutes(meters, plan.profile)),
                            RadrFormat.distance(context, meters, settings.unitSystem),
                        )
                        else -> stringResource(R.string.trip_no_route)
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                val arrival = meters?.let {
                    stringResource(
                        R.string.trip_arrive_about,
                        RadrFormat.clock(context, System.currentTimeMillis() + RadrFormat.previewMinutes(it, plan.profile) * 60_000L),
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
            IconButton(onClick = actions.onOptions) {
                BadgedBox(badge = { if (avoidText != null) Badge() }) { Icon(RadrIcons.Options, contentDescription = stringResource(R.string.trip_options_title)) }
            }
            IconButton(onClick = actions.onClose) { Icon(RadrIcons.Close, contentDescription = stringResource(R.string.trip_cd_close)) }
        }
        if (startFirst) TripButtons(plan, entitlement, actions)
        if (plan.isRouting) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (plan.route?.tollsUnchecked == true) {
            Text(stringResource(R.string.trip_tolls_unchecked), style = MaterialTheme.typography.bodySmall)
        }
        if (plan.start != null) {
            TextButton(onClick = actions.onPlanFromHere, enabled = !plan.isAddingStop) {
                Text(stringResource(R.string.trip_start_from_here), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        ProfilePicker(plan.profile, actions.onProfile)
        if (plan.profile == RiderProfile.MOTORCYCLE) RideStylePicker(plan, entitlement, actions.onRideStyle, actions.onOpenPlans)
        if (!startFirst) TripButtons(plan, entitlement, actions)
        if (settings.developerReplayEnabled) {
            FilledTonalButton(onClick = { actions.onStart(false) }, enabled = plan.canStart(entitlement), modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.trip_action_replay), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (plan.stops.isEmpty() && plan.canAddStop) {
            Text(stringResource(R.string.trip_hint_add_stop), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (plan.destination != null && plan.isFull) {
            Text(pluralStringResource(R.plurals.trip_max_stops_reached, MAX_STOPS, MAX_STOPS), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TripButtons(plan: RoutePlanState, entitlement: EntitlementState, actions: TripActions) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        SheetButton(stringResource(R.string.place_action_start), RadrIcons.Navigation, { actions.onStart(true) }, Modifier.weight(1f), enabled = plan.canStart(entitlement))
        SheetButton(stringResource(R.string.place_action_add_stop), RadrIcons.Plus, actions.onAddStop, Modifier.weight(1f), primary = false, enabled = plan.canAddStop)
        FilledTonalIconButton(onClick = actions.onShare, enabled = plan.destination != null, modifier = Modifier.size(52.dp)) {
            Icon(RadrIcons.Share, contentDescription = stringResource(R.string.share_trip_title))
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfilePicker(profile: RiderProfile, onProfile: (RiderProfile) -> Unit) {
    val context = LocalContext.current
    val choices = listOf(RiderProfile.MOTORCYCLE to RadrIcons.Motorcycle, RiderProfile.BICYCLE to RadrIcons.Bicycle)
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        choices.forEachIndexed { i, (choice, icon) ->
            SegmentedButton(
                selected = profile == choice,
                onClick = { onProfile(choice) },
                shape = SegmentedButtonDefaults.itemShape(i, choices.size),
                icon = { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(RadrFormat.profile(context, choice), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun RideStylePicker(plan: RoutePlanState, entitlement: EntitlementState, onRideStyle: (RideStyle) -> Unit, onOpenPlans: (() -> Unit)?) {
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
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
