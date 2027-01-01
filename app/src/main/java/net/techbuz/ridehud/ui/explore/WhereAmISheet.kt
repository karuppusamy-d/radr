package net.techbuz.ridehud.ui.explore

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ElevatedFilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.share.OutgoingShare
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.domain.navigation.LocationFix
import net.techbuz.ridehud.domain.navigation.RiderSafetyPolicy
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.FitRow
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.core.protocol.UnitSystem
import kotlinx.coroutines.delay
import kotlin.math.ceil

// What the card says about a fix; built apart from the screen so the wording of an old position can be tested.
internal data class PositionReport(val coordinates: String, val accuracy: String, val age: String, val isStale: Boolean, val message: String)

internal fun positionReport(context: Context, fix: LocationFix, units: UnitSystem, nowMs: Long): PositionReport {
    val localized = AppLocales.localizedContext(context)
    val coordinates = OutgoingShare.coordinates(fix.point)
    val accuracy = accuracyText(localized, fix.horizontalAccuracyMeters, units)
    val ageMs = (nowMs - fix.timestampEpochMs).coerceAtLeast(0)
    val minutes = (ageMs / 60_000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    return PositionReport(
        coordinates = coordinates,
        accuracy = accuracy,
        age = if (minutes == 0) localized.getString(R.string.where_am_i_age_now) else localized.getString(R.string.where_am_i_age, RideHudFormat.duration(localized, minutes)),
        isStale = ageMs > RiderSafetyPolicy.FIX_MAX_AGE_MS,
        // The time stays in the message, because it may be read long after it was sent.
        message = localized.getString(
            R.string.where_am_i_message,
            coordinates,
            accuracy,
            RideHudFormat.rideDate(localized, fix.timestampEpochMs),
            OutgoingShare.Place(SharedPoint(fix.point, null)).link,
        ),
    )
}

// Rounded up and not to tens like distances, so the card never promises more than the GPS does.
private fun accuracyText(context: Context, meters: Double, units: UnitSystem): String {
    if (!meters.isFinite() || meters <= 0) return context.getString(R.string.where_am_i_accuracy_unknown)
    val locale = AppLocales.effectiveLocale(context)
    val value = if (units == UnitSystem.IMPERIAL) {
        context.getString(R.string.unit_feet_short, RideHudFormat.formatInt(ceil(meters * 3.28084).toInt(), locale))
    } else {
        context.getString(R.string.unit_meters_short, RideHudFormat.formatInt(ceil(meters).toInt(), locale))
    }
    return context.getString(R.string.where_am_i_accuracy, value)
}

@Composable
internal fun WhereAmIChip(onClick: () -> Unit) {
    ElevatedFilterChip(
        selected = false,
        onClick = onClick,
        leadingIcon = { Icon(RideHudIcons.Crosshair, contentDescription = null, modifier = Modifier.size(16.dp)) },
        label = { Text(stringResource(R.string.where_am_i_title)) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WhereAmISheet(
    fix: LocationFix?,
    locationAllowed: Boolean,
    units: UnitSystem,
    onAllowLocation: () -> Unit,
    onSend: (String) -> Unit,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.where_am_i_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
            if (fix == null) {
                Text(stringResource(if (locationAllowed) R.string.where_am_i_waiting else R.string.explore_permission_location), style = MaterialTheme.typography.bodyMedium)
                if (!locationAllowed) SheetButton(stringResource(R.string.explore_action_allow), RideHudIcons.Crosshair, onAllowLocation, Modifier.fillMaxWidth())
            } else {
                val report = positionReport(context, fix, units, now)
                SelectionContainer { Text(report.coordinates, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold) }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(report.accuracy, style = MaterialTheme.typography.bodyMedium)
                    Text(report.age, style = MaterialTheme.typography.bodyMedium)
                    if (report.isStale) {
                        Text(stringResource(R.string.where_am_i_stale), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                    }
                }
                Text(stringResource(R.string.where_am_i_private), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FitRow {
                    SheetButton(stringResource(R.string.share_action_send), RideHudIcons.Send, { onSend(report.message) })
                    SheetButton(stringResource(R.string.explore_action_copy), RideHudIcons.Copy, { onCopy(report.message) }, primary = false)
                }
            }
        }
    }
}
