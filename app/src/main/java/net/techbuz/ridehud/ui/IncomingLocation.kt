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
import net.techbuz.ridehud.data.share.SharedLocation
import net.techbuz.ridehud.data.share.SharedLocationParser
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.domain.navigation.MAX_STOPS
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.components.DialogText
import java.util.Locale

internal enum class IncomingStep { NONE, WAIT_UNTIL_STOPPED, ASK_ABOUT_RIDE, ASK_BEFORE_PLANNING, OPEN, EXPLAIN_SHORT_LINK, SAY_UNREADABLE }

// What has to be known before something another app sent may ask the rider anything.
internal data class ShareChecks(val locked: Boolean, val ready: Boolean, val usesTrial: Boolean) {
    val mayAsk: Boolean get() = ready && !locked
}

internal fun IncomingStep.showsDialog(): Boolean =
    this == IncomingStep.EXPLAIN_SHORT_LINK || this == IncomingStep.ASK_ABOUT_RIDE || this == IncomingStep.ASK_BEFORE_PLANNING

// A share never changes or ends a ride by itself, and waits while controls are locked during a ride.
internal fun incomingStep(shared: SharedLocation?, locked: Boolean, navigating: Boolean, ready: Boolean = true, usesTrial: Boolean = false): IncomingStep = when {
    shared == null -> IncomingStep.NONE
    locked -> IncomingStep.WAIT_UNTIL_STOPPED
    !ready -> IncomingStep.NONE
    shared == SharedLocation.Unreadable -> IncomingStep.SAY_UNREADABLE
    shared == SharedLocation.ShortLink -> IncomingStep.EXPLAIN_SHORT_LINK
    navigating -> IncomingStep.ASK_ABOUT_RIDE
    // Planning spends one of the free online requests, and another app or web page may have sent this.
    usesTrial && shared is SharedLocation.Place -> IncomingStep.ASK_BEFORE_PLANNING
    else -> IncomingStep.OPEN
}

// A second share RideHud cannot read must not cost the rider the place that is still waiting.
internal fun waitingShare(waiting: SharedLocation?, next: SharedLocation): SharedLocation =
    waiting?.takeIf { next == SharedLocation.Unreadable && (it is SharedLocation.Place || it is SharedLocation.Named) } ?: next

// Null when every shared stop is part of the plan.
internal fun leftOutStops(context: Context, place: SharedLocation.Place): String? {
    val localized = AppLocales.localizedContext(context)
    return when {
        place.stops.size > MAX_STOPS -> localized.resources.getQuantityString(R.plurals.incoming_left_out_max_stops, MAX_STOPS, MAX_STOPS)
        place.skippedStops > 0 -> localized.resources.getQuantityString(R.plurals.incoming_left_out_skipped_stops, place.skippedStops, place.skippedStops)
        else -> null
    }
}

@Deprecated("Use Context overload for localized warnings")
internal fun leftOutStops(place: SharedLocation.Place): String? = when {
    place.stops.size > MAX_STOPS -> "RideHud plans up to $MAX_STOPS stops, so the others were left out."
    place.skippedStops == 1 -> "One stop was left out, because the link does not say where it is."
    place.skippedStops > 1 -> "${place.skippedStops} stops were left out, because the link does not say where they are."
    else -> null
}

private fun SharedLocation.Place.summary(context: Context): String {
    val localized = AppLocales.localizedContext(context)
    val base = destination.title()
    return if (stops.isEmpty()) base else localized.resources.getQuantityString(R.plurals.incoming_place_with_stops, stops.size, base, stops.size)
}

internal fun SharedPoint.title(): String = label ?: String.format(Locale.US, "%.4f, %.4f", point.latitude, point.longitude)

// Null when the text still has to be looked up.
internal fun pastedResult(context: Context, text: String, pasted: SharedLocation): SearchState? {
    val localized = AppLocales.localizedContext(context)
    return when (pasted) {
        is SharedLocation.Place -> {
            val point = pasted.destination
            SearchState(
                query = text,
                results = listOf(SearchResult("shared", point.title(), localized.getString(R.string.incoming_shared_location), point.point)),
                shared = pasted,
            )
        }
        SharedLocation.ShortLink -> SearchState(query = text, error = localized.getString(R.string.incoming_short_link_error))
        // Searching for a web address finds nothing and would use up an online search.
        SharedLocation.Unreadable -> if (SharedLocationParser.containsLink(text)) {
            SearchState(query = text, error = localized.getString(R.string.incoming_unreadable_link_error))
        } else {
            null
        }
        is SharedLocation.Named -> null
    }
}

@Deprecated("Use Context overload for localized results")
internal fun pastedResult(text: String, pasted: SharedLocation): SearchState? = when (pasted) {
    is SharedLocation.Place -> {
        val point = pasted.destination
        SearchState(query = text, results = listOf(SearchResult("shared", point.title(), "Shared location", point.point)), shared = pasted)
    }
    SharedLocation.ShortLink -> SearchState(query = text, error = "This short link hides its location. Paste the address or coordinates instead.")
    // Searching for a web address finds nothing and would use up an online search.
    SharedLocation.Unreadable -> if (SharedLocationParser.containsLink(text)) SearchState(query = text, error = "RideHud could not find a place in that link.") else null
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
    val context = LocalContext.current
    val lockedMessage = stringResource(R.string.incoming_received_locked)
    val unreadableMessage = stringResource(R.string.incoming_unreadable_share)
    LaunchedEffect(shared, step) {
        when (step) {
            IncomingStep.WAIT_UNTIL_STOPPED -> actions.onNotify(lockedMessage)
            IncomingStep.SAY_UNREADABLE -> {
                actions.onNotify(unreadableMessage)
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
            title = { Text(stringResource(R.string.incoming_short_link_title)) },
            text = { DialogText(stringResource(R.string.incoming_short_link_body)) },
            confirmButton = { Button(onClick = actions.onDone) { Text(stringResource(R.string.incoming_action_ok)) } },
        )
        IncomingStep.ASK_ABOUT_RIDE -> {
            val place = shared as? SharedLocation.Place
            val name = place?.summary(context) ?: (shared as? SharedLocation.Named)?.query.orEmpty()
            val effectRes = if (place != null) R.string.incoming_effect_ends_ride else R.string.incoming_effect_keeps_riding
            AlertDialog(
                onDismissRequest = actions.onDone,
                title = { Text(stringResource(R.string.incoming_shared_place_title)) },
                text = { DialogText("$name\n\n${stringResource(effectRes)}") },
                confirmButton = {
                    Button(onClick = {
                        shared?.let(actions.onOpen)
                        actions.onDone()
                    }) { Text(stringResource(if (place != null) R.string.incoming_action_go_there else R.string.incoming_action_search)) }
                },
                dismissButton = {
                    FlowRow(horizontalArrangement = Arrangement.End) {
                        if (place != null) {
                            TextButton(onClick = {
                                actions.onSave(place.destination)
                                actions.onDone()
                            }) { Text(stringResource(R.string.incoming_action_save)) }
                        }
                        TextButton(onClick = actions.onDone) { Text(stringResource(R.string.incoming_action_keep_riding)) }
                    }
                },
            )
        }
        IncomingStep.ASK_BEFORE_PLANNING -> (shared as? SharedLocation.Place)?.let { place ->
            AlertDialog(
                onDismissRequest = actions.onDone,
                title = { Text(stringResource(R.string.incoming_shared_place_title)) },
                text = { DialogText("${place.summary(context)}\n\n${stringResource(R.string.incoming_effect_uses_trial)}") },
                confirmButton = {
                    Button(onClick = {
                        actions.onOpen(place)
                        actions.onDone()
                    }) { Text(stringResource(R.string.incoming_action_plan_route)) }
                },
                dismissButton = {
                    FlowRow(horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = {
                            actions.onSave(place.destination)
                            actions.onDone()
                        }) { Text(stringResource(R.string.incoming_action_save)) }
                        TextButton(onClick = actions.onDone) { Text(stringResource(R.string.incoming_action_close)) }
                    }
                },
            )
        }
        else -> Unit
    }
}
