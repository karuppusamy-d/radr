package com.radr.app.ui.explore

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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.radr.app.ui.title
import com.radr.core.protocol.RiderProfile
import com.radr.offline.valhalla.RideStyle

// More rows than this would leave no map on a small phone, so they fold into one.
internal const val TRIP_CARD_STOPS = 3

@Composable
internal fun TripCard(plan: RoutePlanState, motionLocked: Boolean, onOpen: (RouteStop) -> Unit, onEdit: () -> Unit, onAddStop: () -> Unit, modifier: Modifier = Modifier) {
    val canEdit = !motionLocked && !plan.isAddingStop
    MapCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
            Column(modifier = Modifier.weight(1f)) {
                TripRow({ StartBadge() }, plan.start?.title() ?: "Your location", onClick = null)
                if (plan.stops.size > TRIP_CARD_STOPS) {
                    TripRow({ LetterBadge("${plan.stops.size}") }, "${plan.stops.size} stops: ${plan.stops.joinToString { it.label }}", onEdit.takeIf { canEdit })
                } else {
                    plan.stops.forEachIndexed { i, stop -> TripRow({ LetterBadge(stopLetter(i)) }, stop.label, { onOpen(stop) }) }
                }
                val end = plan.destination?.let { RouteStop(it, plan.label.orEmpty()) }
                TripRow({ DestinationBadge() }, plan.label ?: DROPPED_PIN, end?.let { { onOpen(it) } })
            }
            if (plan.stops.isEmpty()) {
                IconButton(onClick = onAddStop, enabled = plan.canAddStop && !motionLocked) { Icon(RadrIcons.Plus, contentDescription = "Search for a stop") }
            } else {
                IconButton(onClick = onEdit, enabled = canEdit) { Icon(RadrIcons.Edit, contentDescription = "Edit stops") }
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
internal fun TripSummary(plan: RoutePlanState, entitlement: EntitlementState, motionLocked: Boolean, settings: RadrSettings, actions: TripActions, modifier: Modifier = Modifier, startFirst: Boolean = false) {
    BottomCard(modifier = modifier.verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f).semantics(mergeDescendants = true) { heading() }) {
                val route = plan.route
                val meters = route?.totalDistanceMeters
                Text(
                    text = when {
                        plan.isLocating -> "Finding this place..."
                        plan.isRouting -> "Finding a route..."
                        meters != null -> "${RadrFormat.duration(RadrFormat.previewMinutes(meters, plan.profile))} (${RadrFormat.distance(meters, settings.unitSystem)})"
                        else -> "No route"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                val arrival = meters?.let { "Arrive about ${RadrFormat.clock(System.currentTimeMillis() + RadrFormat.previewMinutes(it, plan.profile) * 60_000L)}" }
                val line = plan.error ?: listOfNotNull(arrival, avoidSummary(plan.avoid, plan.profile)).joinToString(", ")
                if (line.isNotEmpty()) {
                    Text(line, style = MaterialTheme.typography.bodyMedium, color = if (plan.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            IconButton(onClick = actions.onOptions, enabled = !motionLocked) {
                BadgedBox(badge = { if (avoidSummary(plan.avoid, plan.profile) != null) Badge() }) { Icon(RadrIcons.Options, contentDescription = "Route options") }
            }
            IconButton(onClick = actions.onClose) { Icon(RadrIcons.Close, contentDescription = "Close directions") }
        }
        if (startFirst) TripButtons(plan, entitlement, motionLocked, actions)
        if (plan.isRouting) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (plan.route?.tollsUnchecked == true) {
            Text("This offline route could not check for tolls.", style = MaterialTheme.typography.bodySmall)
        }
        if (plan.start != null) {
            TextButton(onClick = actions.onPlanFromHere, enabled = !plan.isAddingStop) { Text("Start from my location instead") }
        }
        ProfilePicker(plan.profile, motionLocked, actions.onProfile)
        if (plan.profile == RiderProfile.MOTORCYCLE) RideStylePicker(plan, entitlement, motionLocked, actions.onRideStyle, actions.onOpenPlans)
        if (!startFirst) TripButtons(plan, entitlement, motionLocked, actions)
        if (settings.developerReplayEnabled) {
            FilledTonalButton(onClick = { actions.onStart(false) }, enabled = plan.canStart(entitlement), modifier = Modifier.fillMaxWidth()) { Text("Replay") }
        }
        if (plan.stops.isEmpty() && plan.canAddStop) {
            Text("Tap any place on the map to add it as a stop.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (plan.destination != null && plan.isFull) {
            Text("This trip has all $MAX_STOPS stops it can hold.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun TripButtons(plan: RoutePlanState, entitlement: EntitlementState, motionLocked: Boolean, actions: TripActions) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        SheetButton("Start", RadrIcons.Navigation, { actions.onStart(true) }, Modifier.weight(1f), enabled = plan.canStart(entitlement))
        SheetButton("Add stop", RadrIcons.Plus, actions.onAddStop, Modifier.weight(1f), primary = false, enabled = plan.canAddStop && !motionLocked)
        FilledTonalIconButton(onClick = actions.onShare, enabled = plan.destination != null, modifier = Modifier.size(52.dp)) {
            Icon(RadrIcons.Share, contentDescription = "Share trip")
        }
    }
}

internal fun avoidSummary(avoid: RouteAvoid, profile: RiderProfile): String? {
    val bicycle = profile == RiderProfile.BICYCLE
    val names = listOfNotNull("highways".takeIf { avoid.highways && !bicycle }, "tolls".takeIf { avoid.tolls && !bicycle }, "ferries".takeIf { avoid.ferries })
    return when (names.size) {
        0 -> null
        1 -> "avoiding ${names[0]}"
        else -> "avoiding ${names.dropLast(1).joinToString(", ")} and ${names.last()}"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfilePicker(profile: RiderProfile, motionLocked: Boolean, onProfile: (RiderProfile) -> Unit) {
    val choices = listOf(RiderProfile.MOTORCYCLE to RadrIcons.Motorcycle, RiderProfile.BICYCLE to RadrIcons.Bicycle)
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        choices.forEachIndexed { i, (choice, icon) ->
            SegmentedButton(
                selected = profile == choice,
                enabled = !motionLocked,
                onClick = { onProfile(choice) },
                shape = SegmentedButtonDefaults.itemShape(i, choices.size),
                icon = { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(RadrFormat.profile(choice), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

private val RideStyle.label: String
    get() = when (this) {
        RideStyle.BALANCED -> "Balanced"
        RideStyle.FASTEST -> "Fastest"
        RideStyle.CURVY -> "Curvy"
        RideStyle.SCENIC -> "Scenic"
    }

@Composable
private fun RideStylePicker(plan: RoutePlanState, entitlement: EntitlementState, motionLocked: Boolean, onRideStyle: (RideStyle) -> Unit, onOpenPlans: (() -> Unit)?) {
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (style in listOf(RideStyle.BALANCED, RideStyle.FASTEST, RideStyle.CURVY, RideStyle.SCENIC)) {
            val locked = style.allowedFor(plan.profile, entitlement) != style
            if (locked && onOpenPlans == null) continue
            ElevatedFilterChip(
                selected = !locked && style == (plan.route?.rideStyle ?: plan.requestedStyle),
                enabled = !motionLocked,
                onClick = { if (locked) onOpenPlans?.invoke() else onRideStyle(style) },
                label = { Text(if (locked) "${style.label} (Pro)" else style.label) },
            )
        }
    }
    val hint = when {
        plan.usedFallback -> "${plan.requestedStyle.label} unavailable. Showing a standard offline route."
        plan.error != null -> null
        plan.isRouting && plan.requestedStyle.requiresPro && !entitlement.hasAccess(ProFeature.ONLINE_STADIA_ROUTING) -> "Checking your downloaded regional pack..."
        plan.requestedStyle == RideStyle.CURVY -> "Favors paved back roads over highways. Bends vary by area."
        plan.requestedStyle == RideStyle.SCENIC -> "Prefers paved roads with fewer highways and tolls."
        // The rider's own choice wins over the style, so the hint must not promise highways or tolls they turned off.
        plan.requestedStyle == RideStyle.FASTEST && !plan.avoid.highways && !plan.avoid.tolls -> "Favors highways and allows tolls."
        else -> null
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
            Text("Route options", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
            if (profile != RiderProfile.BICYCLE) {
                SwitchRow("Avoid highways", chosen.highways, { chosen = chosen.copy(highways = it) })
                SwitchRow("Avoid tolls", chosen.tolls, { chosen = chosen.copy(tolls = it) })
            }
            SwitchRow("Avoid ferries", chosen.ferries, { chosen = chosen.copy(ferries = it) })
            Text("Radr still uses one when there is no other way. The route changes when you close this.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
