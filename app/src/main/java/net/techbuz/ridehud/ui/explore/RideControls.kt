package net.techbuz.ridehud.ui.explore

import android.content.Context
import androidx.annotation.StringRes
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.map.MapBearing
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.ButtonLabel
import net.techbuz.ridehud.ui.components.GlanceText
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.TextWithTrailing
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.SessionState

@Composable
internal fun RideButtons(bearing: MapBearing, northUp: Boolean, voiceOn: Boolean, onNorthUp: () -> Unit, onVoice: () -> Unit, onOverview: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        CompassButton(bearing, stringResource(if (northUp) R.string.ride_cd_heading_up else R.string.explore_cd_north_up), onNorthUp, alwaysShown = true, size = RIDE_BUTTON)
        MapButton(if (voiceOn) RideHudIcons.Volume else RideHudIcons.VolumeOff, stringResource(if (voiceOn) R.string.ride_cd_mute_voice else R.string.ride_cd_unmute_voice), onVoice, size = RIDE_BUTTON)
        MapButton(RideHudIcons.Overview, stringResource(R.string.ride_cd_overview), onOverview, size = RIDE_BUTTON)
    }
}

@Composable
internal fun SpeedBubble(speedKmh: Int, settings: RideHudSettings) {
    val speed = RideHudFormat.speedParts(LocalContext.current, speedKmh, settings.unitSystem)
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 3.dp, modifier = Modifier.size(68.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center, modifier = Modifier.padding(horizontal = 4.dp).semantics(mergeDescendants = true) {}) {
            GlanceText(speed.value, fontSize = 24.sp)
            GlanceText(speed.unit, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Normal)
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
    val onWhereAmI: () -> Unit = {},
    // Null when there is nothing of a group ride to open.
    @StringRes val groupText: Int? = null,
    val onOpenGroup: () -> Unit = {},
    // Null outside a group ride.
    val onLeaveGroup: (() -> Unit)? = null,
)

@Composable
internal fun PassengerUnlockCard(onUnlock: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shadowElevation = 4.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(RideHudIcons.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            TextWithTrailing(
                modifier = Modifier.weight(1f),
                trailing = { FilledTonalButton(onClick = onUnlock, modifier = Modifier.heightIn(min = RIDE_BUTTON)) { ButtonLabel(stringResource(R.string.ride_action_passenger)) } },
            ) {
                Text(
                    text = stringResource(R.string.ride_locked_while_riding),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

// The menu needs reading, so the bar alone carries what a rider looks at while moving.
@Composable
internal fun RideBar(
    tick: NavTickPayload?,
    settings: RideHudSettings,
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
                RoundButton(RideHudIcons.Close, stringResource(R.string.ride_cd_leave), onLeave, danger = true)
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics(mergeDescendants = true) {}) {
                    val summary = rideSummary(context, tick, settings, nowEpochMs)
                    Text(summary?.first ?: status.ifBlank { stringResource(R.string.ride_state_starting) }, style = if (summary != null) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    summary?.second?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
                }
                RoundButton(if (expanded) RideHudIcons.ChevronDown else RideHudIcons.ChevronUp, stringResource(if (expanded) R.string.ride_cd_hide_options else R.string.ride_cd_show_options), { onExpand(!expanded) })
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
                    RideHudListItem(
                        title = title,
                        subtitle = if (motionLocked) lockedSubtitle else unlockedSubtitle,
                        leadingIcon = icon,
                        titleColor = if (motionLocked) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        trailing = if (motionLocked) {
                            { Icon(RideHudIcons.Lock, contentDescription = lockedCd, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp)) }
                        } else {
                            null
                        },
                        onClick = after(if (motionLocked) actions.onLocked else action),
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                Column(modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    // Never locked: a rider can always get out of the group, and without scrolling.
                    if (actions.onLeaveGroup != null) {
                        RideHudListItem(stringResource(R.string.group_leave), subtitle = stringResource(R.string.group_menu_leave_body), leadingIcon = RideHudIcons.LogOut, onClick = after(actions.onLeaveGroup))
                    }
                    if (actions.groupText != null) lockableRow(stringResource(actions.groupText), stringResource(R.string.group_card_title), RideHudIcons.User, actions.onOpenGroup)
                    if (nextStop != null) RideHudListItem(stringResource(R.string.ride_menu_skip_stop), subtitle = nextStop, leadingIcon = RideHudIcons.Skip, onClick = after(actions.onSkipStop))
                    lockableRow(stringResource(R.string.place_action_add_stop), stringResource(R.string.ride_menu_add_stop_subtitle), RideHudIcons.Plus, actions.onAddStop)
                    lockableRow(stringResource(R.string.share_trip_title), stringResource(R.string.ride_menu_share_subtitle), RideHudIcons.Share, actions.onShare)
                    lockableRow(stringResource(R.string.map_layers_title), stringResource(R.string.ride_menu_layers_subtitle), RideHudIcons.Layers, actions.onLayers)
                    lockableRow(stringResource(R.string.where_am_i_title), stringResource(R.string.where_am_i_menu_subtitle), RideHudIcons.Crosshair, actions.onWhereAmI)
                    RideHudListItem(stringResource(R.string.ride_menu_dim_view), subtitle = stringResource(R.string.ride_menu_dim_subtitle), leadingIcon = RideHudIcons.Moon, onClick = after(actions.onDim))
                    if (passengerUnlocked) {
                        RideHudListItem(stringResource(R.string.ride_menu_lock_again), subtitle = stringResource(R.string.ride_menu_lock_again_subtitle), leadingIcon = RideHudIcons.Lock, onClick = after(actions.onLockAgain))
                    }
                }
            }
        }
    }
}

// Time left on top because it answers the question asked most; null until the first position arrives.
internal fun rideSummary(context: Context, tick: NavTickPayload?, settings: RideHudSettings, nowEpochMs: Long): Pair<String, String?>? {
    if (tick == null) return null
    if (tick.state == SessionState.ARRIVED) return context.getString(R.string.ride_state_arrived) to null
    val distance = RideHudFormat.distance(context, tick.remainingDistanceMeters, settings.unitSystem)
    val eta = tick.etaEpochSeconds?.let { it * 1000 } ?: return distance to null
    val minutes = ((eta - nowEpochMs) / 60_000L).toInt().coerceAtLeast(1)
    return RideHudFormat.duration(context, minutes) to context.getString(R.string.ride_summary_distance_eta, distance, RideHudFormat.clock(context, eta))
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
internal fun LeaveRideSheet(nextStop: String?, onSkip: () -> Unit, onEnd: () -> Unit, onDismiss: () -> Unit, leavesGroup: Boolean = false) {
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
            if (leavesGroup) Text(stringResource(R.string.group_end_ride_leaves), style = MaterialTheme.typography.bodyLarge)
            val tall = Modifier.fillMaxWidth().heightIn(min = 60.dp)
            if (nextStop != null) {
                FilledTonalButton(onClick = leave(onSkip), modifier = tall) { Text(stringResource(R.string.ride_leave_skip_stop, nextStop), fontSize = 16.sp, textAlign = TextAlign.Center) }
            }
            Button(
                onClick = leave(onEnd),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                modifier = tall,
            ) { Text(stringResource(R.string.ride_leave_end_ride), fontSize = 16.sp) }
            TextButton(onClick = onDismiss, modifier = tall) { Text(stringResource(R.string.ride_leave_keep_riding), fontSize = 16.sp) }
        }
    }
}
