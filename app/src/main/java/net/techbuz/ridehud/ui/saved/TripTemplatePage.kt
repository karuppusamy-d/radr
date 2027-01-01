package net.techbuz.ridehud.ui.saved

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.navigation.allowedFor
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.data.trips.TemplatePlace
import net.techbuz.ridehud.data.trips.TripTemplate
import net.techbuz.ridehud.data.trips.TripTemplateStore
import net.techbuz.ridehud.domain.navigation.isDroppedPinLabel
import net.techbuz.ridehud.domain.navigation.stopLetter
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.RoutePlanState
import net.techbuz.ridehud.ui.components.ButtonLabel
import net.techbuz.ridehud.ui.components.DialogText
import net.techbuz.ridehud.ui.components.FitRow
import net.techbuz.ridehud.ui.components.GroupDivider
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.components.SectionHeading
import net.techbuz.ridehud.ui.components.SurfaceGroup
import net.techbuz.ridehud.ui.components.SyncBadge
import net.techbuz.ridehud.ui.components.SyncTone
import net.techbuz.ridehud.ui.explore.DestinationBadge
import net.techbuz.ridehud.ui.explore.LetterBadge
import net.techbuz.ridehud.ui.explore.SheetButton
import net.techbuz.ridehud.ui.explore.StartBadge
import net.techbuz.ridehud.ui.explore.SwitchRow
import net.techbuz.ridehud.ui.explore.avoidSummary
import net.techbuz.ridehud.ui.i18n.labelRes
import net.techbuz.ridehud.ui.title
import net.techbuz.ridehud.core.protocol.RiderProfile

data class TemplateActions(
    val onPlan: (TripTemplate) -> Unit = {},
    val onRename: (id: String, String) -> Unit = { _, _ -> },
    val onDuplicate: (id: String) -> Unit = {},
    val onDelete: (id: String) -> Unit = {},
    val onOpenPlans: (() -> Unit)? = null,
    // Null while there are no group rides.
    val onRideTogether: ((TripTemplate) -> Unit)? = null,
)

// The place a saved start would be: a chosen one, or where the rider was when the route was planned.
internal fun RoutePlanState.knownStart(unnamed: String): SharedPoint? = start ?: origin?.let { SharedPoint(it, unnamed) }

internal fun RoutePlanState.toTemplate(name: String, fixedStart: SharedPoint?): TripTemplate? = destination?.let { end ->
    TripTemplate(
        id = "",
        name = name,
        destination = TemplatePlace.of(end, label, end in ownPositions),
        start = fixedStart?.let { TemplatePlace.of(it.point, it.label, it.point in ownPositions) },
        stops = stops.map { TemplatePlace.of(it.point, it.label, it.point in ownPositions) },
        profile = profile.name,
        // The style the rider chose, even when this route had to fall back to another one.
        style = requestedStyle.name,
        avoidHighways = avoid.highways,
        avoidTolls = avoid.tolls,
        avoidFerries = avoid.ferries,
    )
}

private fun TemplatePlace.title(context: Context): String =
    if (isDroppedPinLabel(label)) context.getString(R.string.explore_dropped_pin) else SharedPoint(point, label).title()

@Composable
internal fun TemplatesSection(templates: List<TripTemplate>, entitlement: EntitlementState, locked: Boolean, onOpenPlans: (() -> Unit)?, onOpen: (TripTemplate) -> Unit) {
    val context = LocalContext.current
    SectionHeading(stringResource(R.string.template_section))
    SurfaceGroup {
        if (templates.isEmpty()) EmptyText(stringResource(R.string.template_empty))
        templates.forEachIndexed { index, template ->
            if (index > 0) GroupDivider()
            val end = template.destination.title(context)
            val stops = template.stops.map { it.title(context) }
            RideHudListItem(
                title = template.name,
                subtitle = lockedOr(
                    locked,
                    if (stops.isEmpty()) end else end + "\n" + pluralStringResource(R.plurals.trip_stops_summary, stops.size, stops.size, stops.joinToString()),
                ),
                leadingIcon = RideHudIcons.Directions,
                onClick = { onOpen(template) }.takeUnless { locked },
            )
        }
        if (!entitlement.mayAddTemplate(templates.size) && onOpenPlans != null) {
            GroupDivider()
            RideHudListItem(
                title = stringResource(R.string.template_pro_title),
                subtitle = lockedOr(locked, stringResource(R.string.template_pro_body, RideHudFormat.formatInt(EntitlementState.FREE_TEMPLATE_QUOTA, AppLocales.effectiveLocale(context)))),
                leadingIcon = RideHudIcons.Star,
                onClick = onOpenPlans.takeUnless { locked },
                trailing = { SyncBadge(stringResource(R.string.badge_pro), SyncTone.QUEUED) },
            )
        }
    }
}

@Composable
internal fun TripTemplatePage(
    template: TripTemplate,
    entitlement: EntitlementState,
    canCreate: Boolean,
    locked: Boolean,
    contentPadding: PaddingValues,
    actions: TemplateActions,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var renaming by rememberSaveable(template.id) { mutableStateOf(false) }
    var askDelete by rememberSaveable(template.id) { mutableStateOf(false) }

    SavedPage(title = template.name, onBack = onBack, contentPadding = contentPadding, modifier = modifier) {
        SurfaceGroup {
            RideHudListItem(title = template.start?.title(context) ?: stringResource(R.string.explore_your_location), leading = { StartBadge() })
            template.stops.forEachIndexed { index, stop ->
                GroupDivider()
                RideHudListItem(title = stop.title(context), leading = { LetterBadge(stopLetter(index)) })
            }
            GroupDivider()
            RideHudListItem(title = template.destination.title(context), leading = { DestinationBadge() })
        }
        val vehicle = template.riderProfile
        if (vehicle != null) {
            val style = template.rideStyle?.takeIf { vehicle == RiderProfile.MOTORCYCLE }?.let {
                val label = stringResource(it.labelRes())
                if (it.allowedFor(vehicle, entitlement) == it) label else stringResource(R.string.trip_style_pro, label)
            }
            SurfaceGroup {
                RideHudListItem(
                    title = RideHudFormat.profile(context, vehicle),
                    subtitle = listOfNotNull(style, avoidSummary(context, template.avoid, vehicle)).joinToString("\n").ifEmpty { null },
                    leadingIcon = if (vehicle == RiderProfile.MOTORCYCLE) RideHudIcons.Motorcycle else RideHudIcons.Bicycle,
                )
            }
        }
        Button(onClick = { actions.onPlan(template) }, enabled = !locked, modifier = Modifier.fillMaxWidth()) {
            ButtonLabel(stringResource(R.string.template_plan), RideHudIcons.Directions)
        }
        if (actions.onRideTogether != null) {
            SheetButton(stringResource(R.string.group_ride_together), RideHudIcons.User, { actions.onRideTogether(template) }, Modifier.fillMaxWidth(), primary = false, enabled = !locked)
        }
        Text(lockedOr(locked, stringResource(R.string.template_plan_note)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FitRow {
            TextButton(onClick = { renaming = true }, enabled = !locked) { ButtonLabel(stringResource(R.string.template_rename)) }
            val duplicate = stringResource(R.string.template_duplicate)
            if (canCreate || actions.onOpenPlans == null) {
                TextButton(onClick = { actions.onDuplicate(template.id) }, enabled = !locked) { ButtonLabel(duplicate) }
            } else {
                TextButton(onClick = actions.onOpenPlans, enabled = !locked) { ButtonLabel(stringResource(R.string.trip_style_pro, duplicate)) }
            }
            TextButton(onClick = { askDelete = true }, enabled = !locked) { ButtonLabel(stringResource(R.string.common_delete)) }
        }
    }

    if (renaming && !locked) {
        TemplateNameDialog(
            title = stringResource(R.string.template_rename),
            initialName = template.name,
            fixedStartText = null,
            startsFixed = false,
            onSave = { name, _ ->
                renaming = false
                actions.onRename(template.id, name)
            },
            onDismiss = { renaming = false },
        )
    }
    if (askDelete && !locked) {
        DeleteDialog(
            name = template.name,
            body = stringResource(R.string.template_delete_body),
            onDelete = {
                askDelete = false
                actions.onDelete(template.id)
                onBack()
            },
            onDismiss = { askDelete = false },
        )
    }
}

// With a [fixedStartText] the rider also decides whether the template keeps the start.
@Composable
internal fun TemplateNameDialog(title: String, initialName: String, fixedStartText: String?, startsFixed: Boolean, onSave: (name: String, fixedStart: Boolean) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(initialName.take(TripTemplateStore.MAX_NAME_CHARS)) }
    var fixed by rememberSaveable { mutableStateOf(startsFixed) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(TripTemplateStore.MAX_NAME_CHARS) },
                    label = { Text(stringResource(R.string.explore_field_name)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (fixedStartText != null) SwitchRow(fixedStartText, fixed, { fixed = it }, stringResource(R.string.template_fixed_start_hint))
            }
        },
        confirmButton = { Button(onClick = { onSave(name, fixed) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.explore_action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.explore_action_cancel)) } },
    )
}

@Composable
internal fun DeleteDialog(name: String, body: String, onDelete: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.template_delete_title, name)) },
        text = { DialogText(body) },
        confirmButton = { Button(onClick = onDelete) { Text(stringResource(R.string.common_delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.explore_action_cancel)) } },
    )
}
