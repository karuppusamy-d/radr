package com.radr.app.ui.explore

import android.content.Context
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.radr.app.R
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
        CompassButton(bearing, stringResource(if (northUp) R.string.ride_cd_heading_up else R.string.explore_cd_north_up), onNorthUp, alwaysShown = true, size = RIDE_BUTTON)
        MapButton(if (voiceOn) RadrIcons.Volume else RadrIcons.VolumeOff, stringResource(if (voiceOn) R.string.ride_cd_mute_voice else R.string.ride_cd_unmute_voice), onVoice, size = RIDE_BUTTON)
        MapButton(RadrIcons.Overview, stringResource(R.string.ride_cd_overview), onOverview, size = RIDE_BUTTON)
    }
}

@Composable
internal fun SpeedBubble(speedKmh: Int, settings: RadrSettings) {
    val speed = RadrFormat.speedParts(LocalContext.current, speedKmh, settings.unitSystem)
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 3.dp, modifier = Modifier.size(68.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center, modifier = Modifier.padding(horizontal = 4.dp).semantics(mergeDescendants = true) {}) {
            Text(speed.value, fontSize = 24.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(speed.unit, fontSize = 11.sp, lineHeight = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

internal data class RideMenuActions(
    val onSkipStop: () -> Unit,
    val onAddStop: () -> Unit,
    val onShare: () -> Unit,
    val onLayers: () -> Unit,
    val onDim: () -> Unit,
    val onLocked: () -> Unit = {},
    val onLockAgain: () -> Unit = {},
)

@Composable
internal fun PassengerUnlockCard(onUnlock: () -> Unit, modifier: Modifier = Modifier) {
    val largeFont = LocalDensity.current.fontScale > 1.3f
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 4.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        if (largeFont) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(RadrIcons.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Text(
                        text = stringResource(R.string.ride_locked_while_riding),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                FilledTonalButton(onClick = onUnlock, modifier = Modifier.fillMaxWidth().heightIn(min = RIDE_BUTTON)) {
                    Text(stringResource(R.string.ride_action_passenger), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(RadrIcons.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Text(
                    text = stringResource(R.string.ride_locked_while_riding),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                )
                FilledTonalButton(onClick = onUnlock, modifier = Modifier.heightIn(min = RIDE_BUTTON)) {
                    Text(stringResource(R.string.ride_action_passenger), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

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
    passengerUnlocked: Boolean = false,
    nowEpochMs: Long = System.currentTimeMillis(),
) {
    val context = LocalContext.current
    MapCard(modifier) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RoundButton(RadrIcons.Close, stringResource(R.string.ride_cd_leave), onLeave, danger = true)
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics(mergeDescendants = true) {}) {
                    val summary = rideSummary(context, tick, settings, nowEpochMs)
                    Text(summary?.first ?: status.ifBlank { stringResource(R.string.ride_state_starting) }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    summary?.second?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
                }
                RoundButton(if (expanded) RadrIcons.ChevronDown else RadrIcons.ChevronUp, stringResource(if (expanded) R.string.ride_cd_hide_options else R.string.ride_cd_show_options), { onExpand(!expanded) })
            }
            if (expanded) {
                fun after(action: () -> Unit): () -> Unit = {
                    onExpand(false)
                    action()
                }
                val lockedSubtitle = stringResource(R.string.ride_locked_while_riding)
                val lockedCd = stringResource(R.string.ride_cd_locked)
                @Composable
                fun lockableRow(title: String, unlockedSubtitle: String, icon: ImageVector, action: () -> Unit) {
                    RadrListItem(
                        title = title,
                        subtitle = if (motionLocked) lockedSubtitle else unlockedSubtitle,
                        leadingIcon = icon,
                        titleColor = if (motionLocked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        trailing = if (motionLocked) {
                            { Icon(RadrIcons.Lock, contentDescription = lockedCd, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp)) }
                        } else {
                            null
                        },
                        onClick = after(if (motionLocked) actions.onLocked else action),
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                Column(modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (nextStop != null) RadrListItem(stringResource(R.string.ride_menu_skip_stop), subtitle = nextStop, leadingIcon = RadrIcons.Skip, onClick = after(actions.onSkipStop))
                    lockableRow(stringResource(R.string.place_action_add_stop), stringResource(R.string.ride_menu_add_stop_subtitle), RadrIcons.Plus, actions.onAddStop)
                    lockableRow(stringResource(R.string.share_trip_title), stringResource(R.string.ride_menu_share_subtitle), RadrIcons.Share, actions.onShare)
                    lockableRow(stringResource(R.string.map_layers_title), stringResource(R.string.ride_menu_layers_subtitle), RadrIcons.Layers, actions.onLayers)
                    RadrListItem(stringResource(R.string.ride_menu_dim_view), subtitle = stringResource(R.string.ride_menu_dim_subtitle), leadingIcon = RadrIcons.Moon, onClick = after(actions.onDim))
                    if (passengerUnlocked) {
                        RadrListItem(stringResource(R.string.ride_menu_lock_again), subtitle = stringResource(R.string.ride_menu_lock_again_subtitle), leadingIcon = RadrIcons.Lock, onClick = after(actions.onLockAgain))
                    }
                }
            }
        }
    }
}

// Time left on top because it answers the question asked most; null until the first position arrives.
internal fun rideSummary(context: Context, tick: NavTickPayload?, settings: RadrSettings, nowEpochMs: Long): Pair<String, String?>? {
    if (tick == null) return null
    if (tick.state == SessionState.ARRIVED) return context.getString(R.string.ride_state_arrived) to null
    val distance = RadrFormat.distance(context, tick.remainingDistanceMeters, settings.unitSystem)
    val eta = tick.etaEpochSeconds?.let { it * 1000 } ?: return distance to null
    val minutes = ((eta - nowEpochMs) / 60_000L).toInt().coerceAtLeast(1)
    return RadrFormat.duration(context, minutes) to context.getString(R.string.ride_summary_distance_eta, distance, RadrFormat.clock(context, eta))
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
                stringResource(if (nextStop != null) R.string.ride_leave_title_with_stop else R.string.ride_leave_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            val tall = Modifier.fillMaxWidth().heightIn(min = 60.dp)
            if (nextStop != null) {
                FilledTonalButton(onClick = leave(onSkip), modifier = tall) { Text(stringResource(R.string.ride_leave_skip_stop, nextStop), fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
            Button(
                onClick = leave(onEnd),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                modifier = tall,
            ) { Text(stringResource(R.string.ride_leave_end_ride), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            TextButton(onClick = onDismiss, modifier = tall) { Text(stringResource(R.string.ride_leave_keep_riding), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}
