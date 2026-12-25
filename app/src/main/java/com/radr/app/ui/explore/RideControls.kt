package com.radr.app.ui.explore

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.radr.app.data.settings.RadrSettings
import com.radr.app.map.MapBearing
import com.radr.app.ui.RadrFormat
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.SessionState

@Composable
internal fun RideButtons(bearing: MapBearing, northUp: Boolean, voiceOn: Boolean, onNorthUp: () -> Unit, onVoice: () -> Unit, onOverview: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        CompassButton(bearing, if (northUp) "Turn the map to face your direction" else "Turn the map to north", onNorthUp, alwaysShown = true, size = RIDE_BUTTON)
        MapButton(if (voiceOn) RadrIcons.Volume else RadrIcons.VolumeOff, if (voiceOn) "Mute voice" else "Turn voice on", onVoice, size = RIDE_BUTTON)
        MapButton(RadrIcons.Overview, "Show the whole route", onOverview, size = RIDE_BUTTON)
    }
}

@Composable
internal fun SpeedBubble(speedKmh: Int, settings: RadrSettings) {
    val (value, unit) = RadrFormat.speed(speedKmh, settings.unitSystem).split(' ', limit = 2)
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 3.dp, modifier = Modifier.size(68.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center, modifier = Modifier.semantics(mergeDescendants = true) {}) {
            Text(value, fontSize = 24.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
            Text(unit, fontSize = 11.sp, lineHeight = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal data class RideMenuActions(
    val onSkipStop: () -> Unit,
    val onAddStop: () -> Unit,
    val onShare: () -> Unit,
    val onLayers: () -> Unit,
    val onDim: () -> Unit,
)

// The menu needs reading, so the bar alone carries what a rider looks at while moving.
@Composable
internal fun RideBar(
    tick: NavTickPayload?,
    settings: RadrSettings,
    status: String,
    expanded: Boolean,
    onExpand: (Boolean) -> Unit,
    onLeave: () -> Unit,
    nextStop: String?,
    motionLocked: Boolean,
    actions: RideMenuActions,
    modifier: Modifier = Modifier,
    nowEpochMs: Long = System.currentTimeMillis(),
) {
    MapCard(modifier) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RoundButton(RadrIcons.Close, "End ride or skip a stop", onLeave, danger = true)
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics(mergeDescendants = true) {}) {
                    val summary = rideSummary(tick, settings, nowEpochMs)
                    Text(summary?.first ?: status.ifBlank { "Starting..." }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    summary?.second?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
                }
                RoundButton(if (expanded) RadrIcons.ChevronDown else RadrIcons.ChevronUp, if (expanded) "Hide ride options" else "Ride options", { onExpand(!expanded) })
            }
            if (expanded) {
                fun after(action: () -> Unit): () -> Unit = {
                    onExpand(false)
                    action()
                }
                HorizontalDivider(modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                Column(modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (nextStop != null) RadrListItem("Skip next stop", subtitle = nextStop, leadingIcon = RadrIcons.Skip, onClick = after(actions.onSkipStop))
                    RadrListItem(
                        "Add stop",
                        subtitle = if (motionLocked) "Available when you have stopped" else "Search, or tap a place on the map",
                        leadingIcon = RadrIcons.Plus,
                        onClick = after(actions.onAddStop).takeIf { !motionLocked },
                    )
                    RadrListItem("Share trip", subtitle = "Send the places on this ride", leadingIcon = RadrIcons.Share, onClick = after(actions.onShare))
                    RadrListItem("Map layers", subtitle = "Style, names and rider stops", leadingIcon = RadrIcons.Layers, onClick = after(actions.onLayers))
                    RadrListItem("Dim view", subtitle = "Saves battery between turns", leadingIcon = RadrIcons.Moon, onClick = after(actions.onDim))
                }
            }
        }
    }
}

// Time left on top because it answers the question asked most; null until the first position arrives.
internal fun rideSummary(tick: NavTickPayload?, settings: RadrSettings, nowEpochMs: Long): Pair<String, String?>? {
    if (tick == null) return null
    if (tick.state == SessionState.ARRIVED) return "Arrived" to null
    val distance = RadrFormat.distance(tick.remainingDistanceMeters, settings.unitSystem)
    val eta = tick.etaEpochSeconds?.let { it * 1000 } ?: return distance to null
    val minutes = ((eta - nowEpochMs) / 60_000L).toInt().coerceAtLeast(1)
    return RadrFormat.duration(minutes) to "$distance, arrive ${RadrFormat.clock(eta)}"
}

@Composable
private fun RoundButton(icon: ImageVector, label: String, onClick: () -> Unit, danger: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val colors = if (danger) {
        IconButtonDefaults.filledIconButtonColors(containerColor = scheme.errorContainer, contentColor = scheme.onErrorContainer)
    } else {
        IconButtonDefaults.filledIconButtonColors(containerColor = scheme.surfaceContainerHighest, contentColor = scheme.onSurface)
    }
    FilledIconButton(onClick = onClick, colors = colors, modifier = Modifier.size(RIDE_BUTTON)) { Icon(icon, contentDescription = label, modifier = Modifier.size(28.dp)) }
}

// Asked every time, so one stray touch in a pocket cannot end the ride.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LeaveRideSheet(nextStop: String?, onSkip: () -> Unit, onEnd: () -> Unit, onDismiss: () -> Unit) {
    fun leave(action: () -> Unit): () -> Unit = {
        onDismiss()
        action()
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp).navigationBarsPadding(),
        ) {
            Text(
                if (nextStop != null) "Skip a stop or end the ride?" else "End this ride?",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            val tall = Modifier.fillMaxWidth().heightIn(min = 60.dp)
            if (nextStop != null) {
                FilledTonalButton(onClick = leave(onSkip), modifier = tall) { Text("Skip $nextStop", fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
            Button(
                onClick = leave(onEnd),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                modifier = tall,
            ) { Text("End ride", fontSize = 16.sp) }
            TextButton(onClick = onDismiss, modifier = tall) { Text("Keep riding", fontSize = 16.sp) }
        }
    }
}
