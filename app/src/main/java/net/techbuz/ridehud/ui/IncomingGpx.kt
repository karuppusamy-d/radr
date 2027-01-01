package net.techbuz.ridehud.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.gpx.GpxDocument
import net.techbuz.ridehud.data.gpx.GpxTrip
import net.techbuz.ridehud.data.gpx.title
import net.techbuz.ridehud.data.gpx.trip
import net.techbuz.ridehud.domain.navigation.MAX_STOPS
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.components.DialogText

// Says what planning this file does, because RideHud picks its own roads and never follows a recorded line.
internal fun gpxSummary(context: Context, trip: GpxTrip, navigating: Boolean, usesTrial: Boolean): String {
    val localized = AppLocales.localizedContext(context)
    val places = trip.stops.size + 1
    val destination = trip.destination.title()
    val plan = when {
        !trip.isExact -> localized.getString(R.string.gpx_summary_inexact, destination)
        places == 1 -> localized.getString(R.string.gpx_summary_single, destination)
        else -> localized.resources.getQuantityString(R.plurals.gpx_summary_multi, places, places, destination)
    }
    val effects = listOfNotNull(
        localized.getString(R.string.gpx_effect_ends_ride).takeIf { navigating },
        localized.getString(R.string.gpx_effect_uses_trial).takeIf { usesTrial },
    )
    return (listOf(plan) + effects).joinToString("\n\n")
}

@Deprecated("Use Context overload for localized summary")
internal fun gpxSummary(trip: GpxTrip, navigating: Boolean, usesTrial: Boolean): String {
    val places = trip.stops.size + 1
    val plan = when {
        !trip.isExact -> "RideHud cannot follow this file's exact line. It can plan its own route to the end, ${trip.destination.title()}."
        places == 1 -> "RideHud can plan a route to ${trip.destination.title()}."
        else -> "$places places. RideHud can plan its own route through them, ending at ${trip.destination.title()}."
    }
    val effects = listOfNotNull(
        "That ends your current ride.".takeIf { navigating },
        "Planning can use one of your free online requests for this month.".takeIf { usesTrial },
    )
    return (listOf(plan) + effects).joinToString("\n\n")
}

@Composable
internal fun IncomingGpxHandler(
    document: GpxDocument?,
    checks: ShareChecks,
    navigating: Boolean,
    onPlan: (GpxTrip) -> Unit,
    onSave: (GpxDocument) -> Unit,
    onNotify: (String) -> Unit,
    onDone: () -> Unit,
) {
    val trip = document?.trip(MAX_STOPS) ?: return
    val context = LocalContext.current
    val lockedMessage = stringResource(R.string.gpx_received_locked)
    LaunchedEffect(document, checks.locked) {
        if (checks.locked) onNotify(lockedMessage)
    }
    if (!checks.mayAsk) return
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(document.title) },
        text = { DialogText(gpxSummary(context, trip, navigating, checks.usesTrial)) },
        confirmButton = {
            Button(onClick = {
                onPlan(trip)
                onDone()
            }) { Text(stringResource(R.string.gpx_action_plan_route)) }
        },
        dismissButton = {
            FlowRow(horizontalArrangement = Arrangement.End) {
                TextButton(onClick = {
                    onSave(document)
                    onDone()
                }) { Text(stringResource(R.string.gpx_action_save_places)) }
                TextButton(onClick = onDone) { Text(stringResource(R.string.gpx_action_close)) }
            }
        },
    )
}
