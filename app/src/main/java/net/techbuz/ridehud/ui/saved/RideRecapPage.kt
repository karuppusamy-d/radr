package net.techbuz.ridehud.ui.saved

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.ridelog.RideLogEntry
import net.techbuz.ridehud.data.ridelog.RideLogStore
import net.techbuz.ridehud.data.ridelog.RideTotals
import net.techbuz.ridehud.data.ridelog.recapMonths
import net.techbuz.ridehud.data.ridelog.recapOf
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.SectionHeading
import net.techbuz.ridehud.ui.components.StatRow
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.UnitSystem
import java.time.ZoneId

@Composable
internal fun RideRecapPage(rides: List<RideLogEntry>, droppedThroughEpochMs: Long?, units: UnitSystem, nowEpochMs: Long = System.currentTimeMillis()) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    val months = remember(rides) { recapMonths(rides, nowEpochMs, zone) }
    // Counted back from the newest month, so a ride that ends while this is open does not move the choice.
    var monthsBack by rememberSaveable { mutableIntStateOf(0) }
    val index = (months.lastIndex - monthsBack).coerceIn(months.indices)
    val month = months[index]
    val recap = remember(rides, month, droppedThroughEpochMs) { recapOf(rides, month, zone, droppedThroughEpochMs) }

    SurfaceGroup {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = { monthsBack = months.lastIndex - index + 1 }, enabled = index > 0) {
                Icon(RideHudIcons.Back, contentDescription = stringResource(R.string.recap_cd_previous))
            }
            Text(
                RideHudFormat.month(context, month),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            )
            IconButton(onClick = { monthsBack = months.lastIndex - index - 1 }, enabled = index < months.lastIndex) {
                Icon(RideHudIcons.ChevronRight, contentDescription = stringResource(R.string.recap_cd_next))
            }
        }
    }
    if (recap.mayMissRides) {
        val kept = RideHudFormat.formatInt(RideLogStore.MAX_ENTRIES, AppLocales.effectiveLocale(context))
        Text(stringResource(R.string.recap_incomplete, kept), style = MaterialTheme.typography.bodyMedium)
    }
    if (recap.all.rides == 0) {
        SurfaceGroup { EmptyText(stringResource(R.string.recap_empty)) }
    } else {
        Totals(stringResource(R.string.recap_all_rides), recap.all, units)
        Totals(RideHudFormat.profile(context, RiderProfile.MOTORCYCLE), recap.motorcycle, units)
        Totals(RideHudFormat.profile(context, RiderProfile.BICYCLE), recap.bicycle, units)
    }
    Text(stringResource(R.string.recap_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Totals(title: String, totals: RideTotals, units: UnitSystem) {
    val context = LocalContext.current
    SectionHeading(title)
    SurfaceGroup {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatRow(stringResource(R.string.recap_distance), RideHudFormat.distance(context, totals.distanceMeters.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), units))
            StatRow(stringResource(R.string.recap_count), RideHudFormat.formatInt(totals.rides, AppLocales.effectiveLocale(context)))
            StatRow(stringResource(R.string.recap_time), RideHudFormat.duration(context, ((totals.seconds + 59) / 60).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()))
        }
    }
}
