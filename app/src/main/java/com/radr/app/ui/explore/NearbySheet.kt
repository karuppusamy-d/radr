package com.radr.app.ui.explore

import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ElevatedFilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.radr.app.data.navigation.NearbyPlace
import com.radr.app.data.navigation.NearbyPlaces
import com.radr.app.data.navigation.NearbyResult
import com.radr.app.map.MapTokenPaint
import com.radr.app.ui.NearbyState
import com.radr.app.ui.RadrFormat
import com.radr.app.ui.components.RadrIcons
import com.radr.app.ui.components.RadrListItem
import com.radr.app.ui.studio.hexColor
import com.radr.core.protocol.UnitSystem
import com.radr.offline.valhalla.search.SqlitePlaceSearch
import kotlin.math.roundToInt

// The dot repeats the colour of that place's marker on the map.
@Composable
internal fun NearbyDot(place: NearbyPlace) {
    val color = hexColor(MapTokenPaint.POI_KIND_COLORS[place.kind] ?: MapTokenPaint.POI_DEFAULT_COLOR)
    Box(Modifier.size(10.dp).border(2.dp, color, CircleShape))
}

// One row of shortcuts: the rider's own places first, then what they may need on the way.
@Composable
internal fun QuickChips(
    homePin: PinUi?,
    workPin: PinUi?,
    onPin: (PinUi) -> Unit,
    onNearby: (NearbyPlace) -> Unit,
    modifier: Modifier = Modifier,
    selected: NearbyPlace? = null,
    trailing: @Composable () -> Unit = {},
) {
    Row(modifier = modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOfNotNull(homePin?.let { Triple(it, "Home", RadrIcons.Home) }, workPin?.let { Triple(it, "Work", RadrIcons.Briefcase) }).forEach { (pin, label, icon) ->
            ElevatedFilterChip(
                selected = false,
                onClick = { onPin(pin) },
                leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text(label) },
            )
        }
        NearbyPlace.entries.forEach { place ->
            ElevatedFilterChip(
                selected = place == selected,
                onClick = { onNearby(place) },
                leadingIcon = { NearbyDot(place) },
                label = { Text(place.label) },
            )
        }
        trailing()
    }
}

@Composable
internal fun NearbySheet(state: NearbyState, units: UnitSystem, onOpen: (NearbyResult) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    BottomCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${state.kind.plural.replaceFirstChar(Char::uppercase)} ${if (state.alongRoute) "along your route" else "near you"}",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            IconButton(onClick = onClose) { Icon(RadrIcons.Close, contentDescription = "Close results") }
        }
        when {
            state.isSearching -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            state.error != null -> Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            state.results.isEmpty() -> Text(emptyMessage(state, units), style = MaterialTheme.typography.bodyMedium)
            // Short enough to keep the places themselves in view on the map.
            else -> LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 232.dp)) {
                items(state.results, key = { it.place.id }) { result ->
                    RadrListItem(title = result.place.title, subtitle = nearbySubtitle(result, units), leadingIcon = RadrIcons.Pin, onClick = { onOpen(result) })
                }
            }
        }
    }
}

private fun emptyMessage(state: NearbyState, units: UnitSystem): String {
    val km = if (state.alongRoute) NearbyPlaces.MAX_OFF_ROUTE_METERS else SqlitePlaceSearch.NEAREST_MAX_RADIUS_KM * 1000
    val where = if (state.alongRoute) "of your route" else "of you"
    return "No ${state.kind.plural} within ${RadrFormat.distance(km.roundToInt(), units)} $where in your installed maps."
}

internal fun nearbySubtitle(result: NearbyResult, units: UnitSystem): String {
    val offset = result.offset ?: return result.place.subtitle
    val off = offset.offMeters.roundToInt()
    val near = if (off < ON_ROUTE_METERS) "On your route" else "${RadrFormat.distance(off, units)} from your route"
    return "$near, ${RadrFormat.distance(offset.alongMeters.roundToInt(), units)} ahead"
}

private const val ON_ROUTE_METERS = 30
