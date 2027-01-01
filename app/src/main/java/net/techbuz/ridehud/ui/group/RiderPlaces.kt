package net.techbuz.ridehud.ui.group

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import net.techbuz.ridehud.R
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.data.group.GroupLive
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.GroupRider
import net.techbuz.ridehud.data.group.LiveRider
import net.techbuz.ridehud.data.group.RideSharing
import net.techbuz.ridehud.data.group.SharedRoute
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine.Companion.haversineMeters
import net.techbuz.ridehud.domain.group.Freshness
import net.techbuz.ridehud.domain.group.NoGap
import net.techbuz.ridehud.domain.group.RiderGap
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.map.RiderPin
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.GroupDivider
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.SurfaceGroup

// Where the others are, and what this phone tells them. Apart from [GroupUi], because it changes with every position.
// Without a value in it the ride has no live positions, this rider has not agreed to them, or the phone may not use the precise location.
internal data class GroupSeen(val live: GroupLive? = null, val sharing: RideSharing? = null)

// The line first, then those beside it, those who have not started, and those who have arrived.
internal fun List<GroupRider>.inOrderOf(live: GroupLive?): List<GroupRider> {
    if (live == null) return this
    val gaps = live.riders.associate { it.number to it.gap }
    fun rank(rider: GroupRider): Int = live.order.indexOf(rider.number).takeIf { it >= 0 } ?: (live.order.size + when (gaps[rider.number]) {
        RiderGap.None(NoGap.NOT_STARTED) -> 1
        RiderGap.None(NoGap.ARRIVED) -> 2
        else -> 0
    })
    return sortedBy(::rank)
}

// Says how long ago, never why. The gap of somebody who was not heard for a while is about their last known place, so it stands only in the details.
internal fun LiveRider.status(context: Context, units: UnitSystem): String {
    val heardAt = heardAtMs
    return when {
        freshness == Freshness.NO_UPDATE -> context.getString(R.string.group_live_no_update, RideHudFormat.duration(context, atLeastOne(heardMinutesAgo)))
        freshness == Freshness.LOST_CONTACT && heardAt != null -> context.getString(R.string.group_live_last_heard, RideHudFormat.clock(context, heardAt))
        else -> gapText(context, units)
    }
}

// 45 seconds are not 0 minutes.
private fun atLeastOne(minutes: Int?) = (minutes ?: 0).coerceAtLeast(1)

private fun LiveRider.gapText(context: Context, units: UnitSystem): String {
    fun distance(meters: Int) = RideHudFormat.distance(context, kotlin.math.abs(meters), units)
    return when (val gap = gap) {
        is RiderGap.Along -> when {
            gap.meters > 0 -> context.getString(R.string.group_live_ahead, distance(gap.meters))
            gap.meters < 0 -> context.getString(R.string.group_live_behind, distance(gap.meters))
            else -> context.getString(R.string.group_live_beside)
        }
        // When the other one is on the route, it is this rider who has left it.
        is RiderGap.Straight -> context.getString(if (isOnRoute) R.string.group_live_straight else R.string.group_live_off_route, distance(gap.meters))
        is RiderGap.None -> when (gap.why) {
            NoGap.NOT_STARTED -> context.getString(R.string.group_state_joined)
            NoGap.ARRIVED -> context.getString(R.string.group_state_arrived)
            NoGap.NO_POSITION -> context.getString(R.string.group_live_no_position)
            NoGap.NO_GPS -> placeMinutesAgo?.takeIf { it > 0 }?.let { context.getString(R.string.group_live_no_gps_for, RideHudFormat.duration(context, it)) } ?: context.getString(R.string.group_live_no_gps)
            NoGap.NO_OWN_POSITION -> context.getString(R.string.group_live_no_own_position)
        }
    }
}

// A rider who has not started or has arrived is nowhere on the map, also when their last position is still there.
internal val LiveRider.shownPlace: GeoPoint? get() = place?.takeIf { freshness != null }

// The initial of each rider, by number, for the list and the map. Riders who share one get a number after it, which stays the same when somebody leaves.
internal fun List<GroupRider>.marks(): Map<Int, String> {
    val initials = sortedBy { it.number }.associate { it.number to it.name?.initial() }
    return initials.mapValues { (number, initial) ->
        val same = initials.filterValues { it == initial }.keys
        when {
            // As in the name that the list gives them.
            initial == null -> "${number + 1}"
            same.size == 1 -> initial
            else -> "$initial${same.indexOf(number) + 1}"
        }
    }
}

internal fun String.initial(): String? = trim().takeIf { it.isNotEmpty() }?.let { it.substring(0, it.offsetByCodePoints(0, 1)).uppercase() }

// How old a place is stands on the pin as soon as it is a minute, also for a phone that is heard but has no GPS.
internal fun GroupRideState.InRide.pins(live: GroupLive?, context: Context): List<RiderPin> = pins(live) { rider ->
    val placeAt = rider.placeAtMs
    when {
        rider.freshness == Freshness.LOST_CONTACT && placeAt != null -> RideHudFormat.clock(context, placeAt)
        rider.freshness != Freshness.LIVE -> RideHudFormat.duration(context, atLeastOne(rider.placeMinutesAgo))
        else -> rider.placeMinutesAgo?.takeIf { it > 0 }?.let { RideHudFormat.duration(context, it) }
    }
}

internal fun GroupRideState.InRide.pins(live: GroupLive?, age: (LiveRider) -> String? = { null }): List<RiderPin> {
    val marks = riders.marks()
    return live?.riders.orEmpty().mapNotNull { rider ->
        val place = rider.shownPlace?.let { rider.ahead ?: it } ?: return@mapNotNull null
        RiderPin(rider.number, place, marks[rider.number] ?: return@mapNotNull null, isOld = rider.freshness != Freshness.LIVE, age(rider), rider.heading)
    }
}

@Composable
internal fun RideSharing.text(): String = LocalContext.current.let { context ->
    when {
        !isConnected -> context.getString(R.string.group_sharing_no_connection)
        isSending -> context.resources.getQuantityString(R.plurals.group_sharing_with, riders, riders)
        else -> context.getString(R.string.group_sharing_on)
    }
}

@Composable
internal fun RiderFacts(rider: LiveRider, units: UnitSystem, onShowOnMap: (() -> Unit)?) {
    val context = LocalContext.current
    val status = rider.status(context, units)
    val heardAt = rider.heardAtMs?.takeIf { rider.freshness != null }?.let { stringResource(R.string.group_live_last_heard, RideHudFormat.clock(context, it)) }
    SurfaceGroup {
        RideHudListItem(title = status, subtitle = heardAt.takeIf { it != status }, leadingIcon = RideHudIcons.Clock)
        val placeAt = rider.placeAtMs?.takeIf { rider.shownPlace != null && (rider.freshness != Freshness.LIVE || rider.gap == RiderGap.None(NoGap.NO_GPS)) }
        if (placeAt != null) {
            GroupDivider()
            val gap = if (rider.gap is RiderGap.None) null else rider.gapText(context, units)
            RideHudListItem(
                title = stringResource(R.string.group_live_place),
                subtitle = listOfNotNull(stringResource(R.string.group_live_place_at, RideHudFormat.clock(context, placeAt)), gap).joinToString("\n"),
                leadingIcon = RideHudIcons.Pin,
            )
        }
        if (onShowOnMap != null) {
            GroupDivider()
            RideHudListItem(title = stringResource(R.string.group_live_show_on_map), leadingIcon = RideHudIcons.Map, onClick = onShowOnMap)
        }
    }
}

private const val CLOSE_METERS = 60

// The map goes to where the rider was when it opened and does not follow, or it would move away under a finger.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RiderMapPage(name: String, rider: LiveRider, shared: SharedRoute, phone: GroupPhone, contentPadding: PaddingValues, routeMap: RouteMap, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val look = remember {
        val place = rider.shownPlace
        // A box around two riders who are close shows only a few metres, and near a rider this one is in view anyway.
        MapLook(listOfNotNull(place, phone.position?.takeIf { place == null || haversineMeters(it, place) > CLOSE_METERS }))
    }
    BoxWithConstraints {
        val half = maxHeight / 2
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text(name, fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(RideHudIcons.Back, contentDescription = stringResource(R.string.common_back)) } },
            )
            routeMap(shared, look, Modifier.fillMaxWidth().weight(1f))
            Column(Modifier.fillMaxWidth().heightIn(max = half).verticalScroll(rememberScrollState()).padding(16.dp).padding(bottom = contentPadding.calculateBottomPadding())) {
                RiderFacts(rider, phone.units, onShowOnMap = null)
            }
        }
    }
}

// Rows that change places or height under a finger would be tapped by mistake. So what is shown waits while it is touched, and for a moment after.
internal class Hold {
    // Counted, because a quick tap can begin and end before anything is composed again.
    var touches by mutableIntStateOf(0)
    var isDown by mutableStateOf(false)
    var isOn by mutableStateOf(false)

    val modifier = Modifier.pointerInput(this) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            touches++
            isOn = true
            isDown = true
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                } while (event.changes.any { it.pressed })
            } finally {
                isDown = false
            }
        }
    }

    @Composable
    fun <T> keep(newest: T): T {
        var shown by remember { mutableStateOf(newest) }
        LaunchedEffect(isOn, newest) { if (!isOn) shown = newest }
        return shown
    }

    companion object {
        const val AFTER_TOUCH_MS = 1_500L

        // A finger that never leaves the page must not hide that everything is old.
        const val LONGEST_MS = 10_000L
    }
}

@Composable
internal fun rememberHold(): Hold {
    val hold = remember { Hold() }
    LaunchedEffect(hold.touches, hold.isDown) {
        if (hold.touches == 0) return@LaunchedEffect
        delay(if (hold.isDown) Hold.LONGEST_MS else Hold.AFTER_TOUCH_MS)
        hold.isOn = false
    }
    return hold
}
