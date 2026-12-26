package com.radr.app.ui.explore

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.radr.app.R
import com.radr.app.domain.navigation.DROPPED_PIN
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.MAX_STOPS
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.domain.navigation.stopLetter
import com.radr.app.domain.navigation.withStop
import com.radr.app.ui.components.RadrIcons
import kotlin.math.roundToInt

// The trip as the rider is rearranging it. Nothing is planned until Done, so any number of changes costs one request.
internal data class TripDraft(val rows: List<Row>, val changed: Boolean = false) {
    // Two stops can be the same place, so each row needs its own identity while it moves.
    data class Row(val id: Int, val place: RouteStop)

    val places: List<RouteStop> get() = rows.map { it.place }
    val canAdd: Boolean get() = rows.size <= MAX_STOPS

    // A trip needs somewhere to go.
    val canRemove: Boolean get() = rows.size > 1

    fun move(from: Int, to: Int): TripDraft =
        if (from == to || from !in rows.indices || to !in rows.indices) this else copy(rows = rows.toMutableList().apply { add(to, removeAt(from)) }, changed = true)

    fun remove(index: Int): TripDraft = if (!canRemove || index !in rows.indices) this else copy(rows = rows.filterIndexed { i, _ -> i != index }, changed = true)

    fun add(stop: RouteStop, origin: GeoPoint?): TripDraft {
        if (!canAdd) return this
        val stops = places.dropLast(1)
        val at = stops.withStop(stop, origin, places.last().point).let { longer -> longer.indices.first { it > stops.lastIndex || longer[it] != stops[it] } }
        val id = (rows.maxOfOrNull { it.id } ?: 0) + 1
        return copy(rows = rows.take(at) + Row(id, stop) + rows.drop(at), changed = true)
    }

    companion object {
        fun of(stops: List<RouteStop>, destination: RouteStop) = TripDraft((stops + destination).mapIndexed(::Row))
    }
}

// Turning the phone must not lose the changes the rider has not planned yet.
internal val TripDraftSaver: Saver<TripDraft?, Any> = listSaver(
    save = { draft -> draft?.let { d -> listOf<Any>(d.changed) + d.rows.flatMap { listOf(it.id, it.place.point.latitude, it.place.point.longitude, it.place.label) } }.orEmpty() },
    restore = { saved ->
        saved.firstOrNull()?.let { changed ->
            TripDraft(saved.drop(1).chunked(4) { (id, lat, lon, label) -> TripDraft.Row(id as Int, RouteStop(GeoPoint(lat as Double, lon as Double), label as String)) }, changed as Boolean)
        }
    },
)

private val ROW_HEIGHT = 52.dp

@Composable
internal fun StopEditor(
    draft: TripDraft,
    startLabel: String,
    onChange: (TripDraft) -> Unit,
    onAdd: () -> Unit,
    onDiscard: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    // The name of a stop whose position is still being looked up. Done waits for it, or the stop would be lost.
    finding: String? = null,
) {
    val latest by rememberUpdatedState(draft)
    val change by rememberUpdatedState(onChange)
    val rowPx = with(LocalDensity.current) { ROW_HEIGHT.toPx() }
    var dragged by remember { mutableStateOf<Int?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    MapCard(modifier) {
        Column(modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDiscard) { Icon(RadrIcons.Back, contentDescription = stringResource(R.string.stop_editor_cd_discard)) }
                Text(stringResource(R.string.stop_editor_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).semantics { heading() })
            }
            Column(modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                EditorRow({ StartBadge() }, startLabel)
                draft.rows.forEachIndexed { index, row ->
                    // Keeps the drag gesture alive while its row changes places.
                    key(row.id) {
                        val isDragged = dragged == row.id
                        val label = if (row.place.label.isBlank() || row.place.label == DROPPED_PIN) stringResource(R.string.explore_dropped_pin) else row.place.label
                        val moveUpLabel = stringResource(R.string.stop_editor_a11y_move_up)
                        val moveDownLabel = stringResource(R.string.stop_editor_a11y_move_down)
                        EditorRow(
                            badge = { if (index == draft.rows.lastIndex) DestinationBadge() else LetterBadge(stopLetter(index)) },
                            label = label,
                            modifier = Modifier
                                .zIndex(if (isDragged) 1f else 0f)
                                .graphicsLayer {
                                    translationY = if (isDragged) offset else 0f
                                    alpha = if (isDragged) 0.85f else 1f
                                }
                                .semantics {
                                    customActions = listOfNotNull(
                                        CustomAccessibilityAction(moveUpLabel) { change(latest.move(index, index - 1)); true }.takeIf { index > 0 },
                                        CustomAccessibilityAction(moveDownLabel) { change(latest.move(index, index + 1)); true }.takeIf { index < draft.rows.lastIndex },
                                    )
                                },
                        ) {
                            Box(
                                modifier = Modifier.size(48.dp).pointerInput(row.id) {
                                    detectDragGestures(
                                        onDragStart = {
                                            dragged = row.id
                                            offset = 0f
                                        },
                                        onDragEnd = { dragged = null },
                                        onDragCancel = { dragged = null },
                                    ) { moved, by ->
                                        moved.consume()
                                        offset += by.y
                                        val from = latest.rows.indexOfFirst { it.id == row.id }
                                        val to = (from + (offset / rowPx).roundToInt()).coerceIn(0, latest.rows.lastIndex)
                                        if (from >= 0 && to != from) {
                                            change(latest.move(from, to))
                                            offset -= (to - from) * rowPx
                                        }
                                    }
                                },
                                contentAlignment = Alignment.Center,
                            ) { Icon(RadrIcons.Grip, contentDescription = stringResource(R.string.stop_editor_cd_drag, label), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                            IconButton(onClick = { onChange(draft.remove(index)) }, enabled = draft.canRemove) {
                                Icon(RadrIcons.Close, contentDescription = stringResource(R.string.stop_editor_cd_remove, label), modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
            if (draft.canAdd) {
                TextButton(onClick = onAdd, enabled = finding == null, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(RadrIcons.Plus, contentDescription = null, modifier = Modifier.size(20.dp))
                    Text(stringResource(R.string.place_action_add_stop), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp, end = 8.dp)) {
                Text(
                    when {
                        finding != null -> stringResource(R.string.stop_editor_finding, finding)
                        draft.changed -> stringResource(R.string.stop_editor_hint_changed)
                        else -> stringResource(R.string.stop_editor_hint_reorder)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = onDone, enabled = finding == null, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.explore_action_done), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun EditorRow(badge: @Composable () -> Unit, label: String, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth().height(ROW_HEIGHT).padding(start = 12.dp)) {
        badge()
        Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 12.dp))
        trailing()
    }
}
