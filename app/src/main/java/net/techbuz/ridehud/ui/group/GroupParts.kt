package net.techbuz.ridehud.ui.group

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.data.group.RegroupStop
import net.techbuz.ridehud.data.group.RideFailure
import net.techbuz.ridehud.data.map.LineMapGaps
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.settings.PositionRate
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.isDroppedPinLabel
import net.techbuz.ridehud.map.MapTap
import net.techbuz.ridehud.navigation.LinePlace
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.DialogText
import net.techbuz.ridehud.ui.components.GroupDivider
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.SectionHeading
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.ui.explore.SheetButton
import net.techbuz.ridehud.ui.settings.TermsOfUseLink
import net.techbuz.ridehud.ui.theme.LocalRideHudColors
import kotlin.math.roundToInt

// What the phone knows besides the ride itself.
internal data class GroupPhone(
    val units: UnitSystem = UnitSystem.METRIC,
    // At 8 km/h or more, unless a passenger holds the phone.
    val isLocked: Boolean = false,
    // The same for a passenger, who may look but not end the ride for everyone.
    val isMoving: Boolean = false,
    val position: GeoPoint? = null,
    // The shared route that the directions follow just now.
    val directionsRouteId: String? = null,
    // Null when the phone does not know it.
    val line: LinePlace? = null,
    // Regions without a map on this phone, and those already on their way.
    val regions: List<RegionCatalogEntry> = emptyList(),
    val loadingRegions: Set<String> = emptySet(),
    val sellsPlans: Boolean = false,
    // Without it this phone shares no position and shows none.
    val hasPreciseLocation: Boolean = true,
    val riderLook: RiderLook = RiderLook.DEFAULT,
    val positionRate: PositionRate = PositionRate.DEFAULT,
    val now: () -> Long = System::currentTimeMillis,
)

internal data class GroupActions(
    val onBack: () -> Unit = {},
    val onClose: () -> Unit = {},
    val onRideName: (String) -> Unit = {},
    val onRiderName: (String) -> Unit = {},
    val onAdult: (Boolean) -> Unit = {},
    val onTerms: (Boolean) -> Unit = {},
    val onPickMeetingPoint: (position: GeoPoint?) -> Unit = {},
    val onMeetingPosition: (GeoPoint) -> Unit = {},
    val onSearch: (String) -> Unit = {},
    val onMeetingPlace: (MeetingPlace) -> Unit = {},
    val onMeetingTap: (MapTap) -> Unit = {},
    val onMeetingMapMoved: () -> Unit = {},
    val onMeetHere: () -> Unit = {},
    val onPlanAgain: () -> Unit = {},
    val onShowRoute: (Boolean) -> Unit = {},
    val onCreate: () -> Unit = {},
    val onDownloadMap: (RegionCatalogEntry) -> Unit = {},
    val onManageMaps: () -> Unit = {},
    val onOpenPlans: () -> Unit = {},
    val onShareTrip: () -> Unit = {},
    val onSignIn: () -> Unit = {},
    val onLookAgain: () -> Unit = {},
    val onAskToJoin: (leaveOtherPhone: Boolean) -> Unit = {},
    val onOpenRide: () -> Unit = {},
    val onInvite: () -> Unit = {},
    val onSendLink: (String) -> Unit = {},
    val onCopyLink: (String) -> Unit = {},
    val onNewLink: () -> Unit = {},
    val onLetIn: (Int) -> Unit = {},
    val onDecline: (Int) -> Unit = {},
    val onRemove: (Int) -> Unit = {},
    val onReport: (reference: String, name: String) -> Unit = { _, _ -> },
    val onBlock: (Int) -> Unit = {},
    val onSweep: (number: Int, isSweep: Boolean) -> Unit = { _, _ -> },
    val onHandOver: (Int) -> Unit = {},
    val onTakeOver: () -> Unit = {},
    val onStartForAll: () -> Unit = {},
    val onStartRiding: () -> Unit = {},
    val onDirectionsTo: (RouteStop) -> Unit = {},
    val onOpenRegroup: (fromMeters: Double?) -> Unit = {},
    val onChooseRegroup: (RegroupStop) -> Unit = {},
    val onPickRegroup: (Boolean) -> Unit = {},
    val onMapTap: (GeoPoint, name: String?, fromMeters: Double?) -> Unit = { _, _, _ -> },
    val onSetRegroup: () -> Unit = {},
    val onClearRegroup: (RegroupStop) -> Unit = {},
    val onShowCheckIn: (RegroupStop) -> Unit = {},
    val onCheckIn: (RegroupStop) -> Unit = {},
    val onRetry: () -> Unit = {},
    val onConnectAgain: () -> Unit = {},
    val onDismissFailure: () -> Unit = {},
    val onAskToLeave: (Boolean) -> Unit = {},
    val onLeave: () -> Unit = {},
    val onLeaveAndEndRide: () -> Unit = {},
    val onEndForEveryone: () -> Unit = {},
    val onGiveUp: () -> Unit = {},
    val onPassenger: () -> Unit = {},
    val onAllowLocation: () -> Unit = {},
    val onRiderLook: (RiderLook) -> Unit = {},
    val onPositionRate: (PositionRate) -> Unit = {},
)

@Composable
internal fun GroupNote(text: String, icon: ImageVector = RideHudIcons.Info, isWarning: Boolean = false, isFixed: Boolean = false, action: String? = null, onAction: () -> Unit = {}) {
    val colors = LocalRideHudColors.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (isWarning) colors.warnContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (isWarning) colors.onWarnContainer else MaterialTheme.colorScheme.onSurface,
        // Read out when it appears, because it often answers a button that was just pressed. A fixed part of the page is not news.
        modifier = Modifier.fillMaxWidth().then(if (isFixed) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite }),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
            if (action != null) {
                // In the colour of the text, because a filled button all but disappears on these grounds in light mode.
                OutlinedButton(
                    onClick = onAction,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = LocalContentColor.current),
                    border = BorderStroke(1.5.dp, LocalContentColor.current),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) { Text(action, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center) }
            }
        }
    }
}

// Why the server did not take a form, with what the rider can do about it.
@Composable
internal fun RefusedNote(why: RideFailure, phone: GroupPhone, actions: GroupActions) {
    val text = why.text(LocalContext.current)
    when {
        why == RideFailure.SignInAgain -> GroupNote(text, RideHudIcons.Alert, isWarning = true, action = stringResource(R.string.group_sign_in), onAction = actions.onSignIn)
        why == RideFailure.SubscriptionRequired && phone.sellsPlans -> GroupNote(text, RideHudIcons.Alert, isWarning = true, action = stringResource(R.string.group_plan_see), onAction = actions.onOpenPlans)
        else -> GroupNote(text, RideHudIcons.Alert, isWarning = true)
    }
}

@Composable
internal fun GroupProgress(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 14.dp)) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun NameField(label: String, name: String, onName: (String) -> Unit, enabled: Boolean, last: Boolean = false) {
    OutlinedTextField(
        value = name,
        onValueChange = onName,
        label = { Text(label) },
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = if (last) ImeAction.Done else ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
}

// Who sees what, for how long, and that nobody watches. The same before creating and before asking. [showsPositions] has to be the value that the ride gets.
@Composable
internal fun Consent(isLeader: Boolean, showsPositions: Boolean, isAdult: Boolean, terms: Terms, enabled: Boolean, actions: GroupActions) {
    SectionHeading(stringResource(R.string.group_consent_title))
    SurfaceGroup {
        RideHudListItem(
            title = stringResource(if (isLeader) R.string.group_consent_who_leader else R.string.group_consent_who_rider),
            subtitle = stringResource(if (showsPositions) R.string.group_live_consent_what else R.string.group_consent_what),
            leadingIcon = RideHudIcons.Eye,
        )
        GroupDivider()
        RideHudListItem(
            title = stringResource(if (showsPositions) R.string.group_live_consent_time else R.string.group_consent_time),
            subtitle = stringResource(if (showsPositions) R.string.group_live_consent_time_body else R.string.group_consent_time_body),
            leadingIcon = RideHudIcons.Clock,
        )
        GroupDivider()
        RideHudListItem(
            title = stringResource(if (showsPositions) R.string.group_live_consent_server else R.string.group_consent_server),
            subtitle = stringResource(if (showsPositions) R.string.group_live_consent_server_body else R.string.group_consent_server_body),
            leadingIcon = RideHudIcons.Lock,
        )
    }
    GroupNote(stringResource(R.string.group_not_a_safety_service), RideHudIcons.Alert, isWarning = true, isFixed = true)
    SurfaceGroup {
        TickRow(stringResource(R.string.group_adult), isAdult, enabled, actions.onAdult)
        GroupDivider()
        TermsOfUseLink()
        if (terms != Terms.ACCEPTED) {
            GroupDivider()
            TickRow(stringResource(R.string.group_terms_accept), terms == Terms.TICKED, enabled, actions.onTerms)
        }
    }
}

@Composable
private fun TickRow(text: String, isTicked: Boolean, enabled: Boolean, onTick: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().toggleable(isTicked, enabled = enabled, role = Role.Checkbox, onValueChange = onTick).heightIn(min = 56.dp).padding(horizontal = 14.dp),
    ) {
        Checkbox(checked = isTicked, onCheckedChange = null, enabled = enabled)
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

// Right above the button, because pressing it is the agreement.
@Composable
internal fun AgreesByButton(isLeader: Boolean, showsPositions: Boolean) {
    if (showsPositions) Text(stringResource(if (isLeader) R.string.group_live_agree_create else R.string.group_live_agree_join), style = MaterialTheme.typography.bodyMedium)
}

// The regions that would close the gaps. Which of several fits, only the rider knows.
@Composable
internal fun MissingMaps(gaps: LineMapGaps, phone: GroupPhone, actions: GroupActions) {
    val context = LocalContext.current
    val missing = gaps.regionsFor(phone.regions, onTheWay = phone.loadingRegions)
    val loading = phone.regions.filter { it.regionId in phone.loadingRegions }.let { gaps.likelyRegions(it) }
    val offered = missing.needed + missing.possible
    if (offered.isNotEmpty() || loading.isNotEmpty()) {
        SurfaceGroup {
            (loading.map { it to true } + offered.map { it to false }).forEachIndexed { i, (region, isLoading) ->
                if (i > 0) GroupDivider()
                RideHudListItem(
                    title = if (isLoading) region.displayName else stringResource(R.string.map_prompt_action_download_region, region.displayName),
                    subtitle = if (isLoading) stringResource(R.string.offline_download_downloading) else region.resolvedDownloadBytes.takeIf { it > 0 }?.let { RideHudFormat.storage(context, it) },
                    leadingIcon = RideHudIcons.Download,
                    onClick = { actions.onDownloadMap(region) }.takeUnless { isLoading },
                )
            }
        }
    }
    SheetButton(stringResource(R.string.map_prompt_action_manage_maps), RideHudIcons.Layers, actions.onManageMaps, Modifier.fillMaxWidth(), primary = false)
}

@Composable
internal fun Confirm(title: String, body: String, confirm: String, dismiss: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { DialogText(body) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss) } },
    )
}

@Composable
internal fun placeName(place: RouteStop): String =
    if (place.label.isBlank() || isDroppedPinLabel(place.label)) stringResource(R.string.explore_dropped_pin) else place.label

// Tells the rider whether it is the place they mean, also when it has no useful name.
@Composable
internal fun distanceFromRider(place: RouteStop, phone: GroupPhone): String? = phone.position?.let {
    val meters = ReplayNavigationEngine.haversineMeters(it, place.point).roundToInt()
    stringResource(R.string.group_distance_from_you, RideHudFormat.distance(LocalContext.current, meters, phone.units))
}

@Composable
internal fun lengthAndStops(meters: Int, stops: List<String>, units: UnitSystem): String {
    val length = RideHudFormat.distance(LocalContext.current, meters, units)
    if (stops.isEmpty()) return length
    return length + "\n" + pluralStringResource(R.plurals.trip_stops_summary, stops.size, stops.size, stops.joinToString())
}
