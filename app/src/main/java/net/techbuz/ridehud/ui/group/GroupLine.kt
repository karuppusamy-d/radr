package net.techbuz.ridehud.ui.group

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.data.group.GroupLive
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.RideLink
import net.techbuz.ridehud.data.group.RideSharing
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.navigation.LinePlace
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.RideHudIcons

// The one line about the group under the turn card. It names no rider, and says nothing about who is ahead or behind.
sealed interface GroupLine {
    // [meters] is null when the phone does not know it, and below 0 just behind the stop.
    data class Regroup(val place: RouteStop, val meters: Int?) : GroupLine

    data class Riding(val riders: Int) : GroupLine

    // This phone has no connection, and what it knows of the others is [minutes] old. [isTrying] when it goes on by itself as soon as it can.
    data class Old(val minutes: Int, val isTrying: Boolean) : GroupLine

    data class Together(val riders: Int) : GroupLine
}

// From here on the line speaks to this rider: the stop is close.
private const val NEAR_METERS = 2_000

// At the stop itself a distance only flickers. Whoever is further past it hears of the next one.
internal const val AT_STOP_METERS = 50

// More than this is not read while riding, and could take a third row.
private const val MAX_LINE_NAME_CHARS = 24

// [live] is null in a ride without live positions, and then nothing is said about where the others are.
internal fun GroupRideState.InRide.line(place: LinePlace?, live: GroupLive? = null): GroupLine {
    live?.staleMinutes?.let { return oldLine(it) }
    val stop = regroup?.stopsFor(self?.number)?.firstOrNull { (place?.metersTo(it) ?: 0) >= -AT_STOP_METERS }
    val meters = stop?.let { place?.metersTo(it) }
    return when {
        stop != null && (meters == null || meters <= NEAR_METERS) -> GroupLine.Regroup(stop.place, meters)
        live?.isAllTogether == true -> GroupLine.Together(live.riding)
        stop != null -> GroupLine.Regroup(stop.place, meters)
        else -> GroupLine.Riding(riders.count { it.state.isInRide })
    }
}

// The dim view speaks only when something is off, and at a stop that is close.
internal fun GroupLine.inDimView(): GroupLine? = takeIf { it is GroupLine.Old || (it is GroupLine.Regroup && it.meters != null && it.meters <= NEAR_METERS) }

internal fun GroupRideState.InRide.oldLine(minutes: Int) = GroupLine.Old(minutes, isTrying = link in TRYING)

private val TRYING = setOf(RideLink.IDLE, RideLink.CONNECTING, RideLink.WAITING, RideLink.ONLINE)

@Composable
internal fun GroupLine.text(units: UnitSystem): String = when (this) {
    is GroupLine.Riding -> pluralStringResource(R.plurals.group_line_riding, riders, riders)
    is GroupLine.Old -> {
        val age = RideHudFormat.duration(LocalContext.current, minutes).replace(' ', '\u00A0')
        stringResource(if (isTrying) R.string.group_line_no_signal else R.string.group_line_not_connected, age)
    }
    is GroupLine.Together -> if (riders == 2) stringResource(R.string.group_line_both_together) else pluralStringResource(R.plurals.group_line_all_together, riders, riders)
    is GroupLine.Regroup -> {
        val full = placeName(place)
        val name = if (full.codePointCount(0, full.length) <= MAX_LINE_NAME_CHARS) full else full.takeChars(MAX_LINE_NAME_CHARS - 1).trimEnd() + "\u2026"
        // A number and its unit stay in one row.
        val distance = meters?.let { RideHudFormat.distance(LocalContext.current, it, units).replace(' ', '\u00A0') }
        when {
            distance == null || meters < AT_STOP_METERS -> stringResource(R.string.group_line_regroup_here, name)
            meters <= NEAR_METERS -> stringResource(R.string.group_line_regroup, name, distance)
            else -> stringResource(R.string.group_line_regroup_ahead, name, distance)
        }
    }
}

// Nothing to tap and nothing that announces itself, because it is there for the whole ride.
@Composable
internal fun GroupLineCard(line: GroupLine, units: UnitSystem, sharing: RideSharing? = null) {
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.heightIn(min = 40.dp).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (sharing != null) 8.dp else 10.dp),
        ) {
            // In the place of the icon and as wide with its gap, or the longest texts need a third row.
            if (sharing != null) SharingSign(sharing) else Icon(if (line is GroupLine.Regroup) RideHudIcons.Flag else RideHudIcons.User, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(line.text(units), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

// Says without words that the others see this rider: full while the phone is connected, and a ring without a connection. It names nobody, so a locked phone may show it.
@Composable
internal fun SharingSign(sharing: RideSharing, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, ink: Color = MaterialTheme.colorScheme.onPrimary) {
    val spoken = sharing.text()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .semantics { contentDescription = spoken }
            .size(20.dp)
            .then(if (sharing.isConnected) Modifier.background(color, CircleShape) else Modifier.border(1.5.dp, color, CircleShape)),
    ) {
        Icon(RideHudIcons.Pin, contentDescription = null, tint = if (sharing.isConnected) ink else color, modifier = Modifier.size(13.dp))
    }
}
