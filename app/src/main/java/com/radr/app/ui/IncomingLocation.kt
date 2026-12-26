package com.radr.app.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.radr.app.data.share.SharedLocation
import com.radr.app.data.share.SharedLocationParser
import com.radr.app.data.share.SharedPoint
import com.radr.app.domain.navigation.LocationFix
import com.radr.app.domain.navigation.MAX_STOPS
import com.radr.app.domain.navigation.SearchResult
import java.util.Locale

internal enum class IncomingStep { NONE, WAIT_UNTIL_STOPPED, ASK_ABOUT_RIDE, ASK_BEFORE_PLANNING, OPEN, EXPLAIN_SHORT_LINK, SAY_UNREADABLE }

// What has to be known before something another app sent may ask the rider anything.
internal data class ShareChecks(val moving: Boolean, val ready: Boolean, val usesTrial: Boolean) {
    val mayAsk: Boolean get() = ready && !moving
}

internal fun IncomingStep.showsDialog(): Boolean =
    this == IncomingStep.EXPLAIN_SHORT_LINK || this == IncomingStep.ASK_ABOUT_RIDE || this == IncomingStep.ASK_BEFORE_PLANNING

// A share never changes or ends a ride by itself, and waits for a moving rider unless they turned Motion Search Lockout off.
internal fun incomingStep(shared: SharedLocation?, moving: Boolean, navigating: Boolean, ready: Boolean = true, usesTrial: Boolean = false): IncomingStep = when {
    shared == null -> IncomingStep.NONE
    moving -> IncomingStep.WAIT_UNTIL_STOPPED
    !ready -> IncomingStep.NONE
    shared == SharedLocation.Unreadable -> IncomingStep.SAY_UNREADABLE
    shared == SharedLocation.ShortLink -> IncomingStep.EXPLAIN_SHORT_LINK
    navigating -> IncomingStep.ASK_ABOUT_RIDE
    // Planning spends one of the free online requests, and another app or web page may have sent this.
    usesTrial && shared is SharedLocation.Place -> IncomingStep.ASK_BEFORE_PLANNING
    else -> IncomingStep.OPEN
}

// Only a fix taken since the share arrived tells whether the rider is moving now. The wait ends, so a share still opens without GPS.
internal fun awaitingPosition(fix: LocationFix?, sharedAtEpochMs: Long, waited: Boolean): Boolean =
    !waited && (fix == null || fix.timestampEpochMs < sharedAtEpochMs)

// A second share Radr cannot read must not cost the rider the place that is still waiting.
internal fun waitingShare(waiting: SharedLocation?, next: SharedLocation): SharedLocation =
    waiting?.takeIf { next == SharedLocation.Unreadable && (it is SharedLocation.Place || it is SharedLocation.Named) } ?: next

// Null when every shared stop is part of the plan.
internal fun leftOutStops(place: SharedLocation.Place): String? = when {
    place.stops.size > MAX_STOPS -> "Radr plans up to $MAX_STOPS stops, so the others were left out."
    place.skippedStops == 1 -> "One stop was left out, because the link does not say where it is."
    place.skippedStops > 1 -> "${place.skippedStops} stops were left out, because the link does not say where they are."
    else -> null
}

private fun SharedLocation.Place.summary(): String = destination.title() + when (stops.size) {
    0 -> ""
    1 -> " with 1 stop"
    else -> " with ${stops.size} stops"
}

internal fun SharedPoint.title(): String = label ?: String.format(Locale.US, "%.4f, %.4f", point.latitude, point.longitude)

// Null when the text still has to be looked up.
internal fun pastedResult(text: String, pasted: SharedLocation): SearchState? = when (pasted) {
    is SharedLocation.Place -> {
        val point = pasted.destination
        SearchState(query = text, results = listOf(SearchResult("shared", point.title(), "Shared location", point.point)), shared = pasted)
    }
    SharedLocation.ShortLink -> SearchState(query = text, error = "This short link hides its location. Paste the address or coordinates instead.")
    // Searching for a web address finds nothing and would use up an online search.
    SharedLocation.Unreadable -> if (SharedLocationParser.containsLink(text)) SearchState(query = text, error = "Radr could not find a place in that link.") else null
    is SharedLocation.Named -> null
}

// Typed words go to the search untouched; only a link has to be reduced to the name inside it.
internal fun searchWords(text: String, pasted: SharedLocation): String =
    (pasted as? SharedLocation.Named)?.query?.takeIf { SharedLocationParser.containsLink(text) } ?: text

internal class IncomingLocationActions(
    val onOpen: (SharedLocation) -> Unit,
    val onSave: (SharedPoint) -> Unit,
    val onNotify: (String) -> Unit,
    val onDone: () -> Unit,
)

@Composable
internal fun IncomingLocationHandler(
    shared: SharedLocation?,
    step: IncomingStep,
    actions: IncomingLocationActions,
) {
    LaunchedEffect(shared, step) {
        when (step) {
            IncomingStep.WAIT_UNTIL_STOPPED -> actions.onNotify("Shared place received. It opens when you stop.")
            IncomingStep.SAY_UNREADABLE -> {
                actions.onNotify("Radr could not find a place in that share.")
                actions.onDone()
            }
            IncomingStep.OPEN -> {
                shared?.let(actions.onOpen)
                actions.onDone()
            }
            else -> Unit
        }
    }
    when (step) {
        IncomingStep.EXPLAIN_SHORT_LINK -> AlertDialog(
            onDismissRequest = actions.onDone,
            title = { Text("This link hides its location") },
            text = { Text("Only the map service knows where a short link leads. Copy the address or coordinates from the place instead, then paste them into Radr's search.") },
            confirmButton = { Button(onClick = actions.onDone) { Text("OK") } },
        )
        IncomingStep.ASK_ABOUT_RIDE -> {
            val place = shared as? SharedLocation.Place
            val name = place?.summary() ?: (shared as? SharedLocation.Named)?.query.orEmpty()
            AlertDialog(
                onDismissRequest = actions.onDone,
                title = { Text("Shared place") },
                text = {
                    val effect = if (place != null) "Going there ends your current ride." else "Your ride goes on until you pick a search result."
                    Text("$name\n\n$effect")
                },
                confirmButton = {
                    Button(onClick = {
                        shared?.let(actions.onOpen)
                        actions.onDone()
                    }) { Text(if (place != null) "Go there" else "Search") }
                },
                dismissButton = {
                    Row {
                        if (place != null) {
                            TextButton(onClick = {
                                actions.onSave(place.destination)
                                actions.onDone()
                            }) { Text("Save") }
                        }
                        TextButton(onClick = actions.onDone) { Text("Keep riding") }
                    }
                },
            )
        }
        IncomingStep.ASK_BEFORE_PLANNING -> (shared as? SharedLocation.Place)?.let { place ->
            AlertDialog(
                onDismissRequest = actions.onDone,
                title = { Text("Shared place") },
                text = { Text("${place.summary()}\n\nPlanning a route can use one of your free online requests for this month.") },
                confirmButton = {
                    Button(onClick = {
                        actions.onOpen(place)
                        actions.onDone()
                    }) { Text("Plan route") }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = {
                            actions.onSave(place.destination)
                            actions.onDone()
                        }) { Text("Save") }
                        TextButton(onClick = actions.onDone) { Text("Close") }
                    }
                },
            )
        }
        else -> Unit
    }
}
