package com.radr.app.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.radr.app.data.gpx.GpxDocument
import com.radr.app.data.gpx.GpxTrip
import com.radr.app.data.gpx.title
import com.radr.app.data.gpx.trip
import com.radr.app.domain.navigation.MAX_STOPS

// Says what planning this file does, because Radr picks its own roads and never follows a recorded line.
internal fun gpxSummary(trip: GpxTrip, navigating: Boolean, usesTrial: Boolean): String {
    val places = trip.stops.size + 1
    val plan = when {
        !trip.isExact -> "Radr cannot follow this file's exact line. It can plan its own route to the end, ${trip.destination.title()}."
        places == 1 -> "Radr can plan a route to ${trip.destination.title()}."
        else -> "$places places. Radr can plan its own route through them, ending at ${trip.destination.title()}."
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
    LaunchedEffect(document, checks.locked) {
        if (checks.locked) onNotify("GPX file received. It opens when you stop.")
    }
    if (!checks.mayAsk) return
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(document.title) },
        text = { Text(gpxSummary(trip, navigating, checks.usesTrial)) },
        confirmButton = {
            Button(onClick = {
                onPlan(trip)
                onDone()
            }) { Text("Plan route") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    onSave(document)
                    onDone()
                }) { Text("Save places") }
                TextButton(onClick = onDone) { Text("Close") }
            }
        },
    )
}
