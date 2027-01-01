package net.techbuz.ridehud.ui.explore

import android.content.Context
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.navigation.NearbyPlace
import net.techbuz.ridehud.data.navigation.NearbyPlaces
import net.techbuz.ridehud.data.navigation.NearbyResult
import net.techbuz.ridehud.map.MapTokenPaint
import net.techbuz.ridehud.ui.NearbyState
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.ui.components.RideHudIcons
import net.techbuz.ridehud.ui.components.RideHudListItem
import net.techbuz.ridehud.ui.i18n.emptyAlongRouteRes
import net.techbuz.ridehud.ui.i18n.emptyNearYouRes
import net.techbuz.ridehud.ui.i18n.labelRes
import net.techbuz.ridehud.ui.i18n.titleAlongRouteRes
import net.techbuz.ridehud.ui.i18n.titleNearYouRes
import net.techbuz.ridehud.ui.studio.hexColor
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.offline.valhalla.search.SqlitePlaceSearch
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
    onWhereAmI: () -> Unit = {},
    trailing: @Composable () -> Unit = {},
) {
    Row(modifier = modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOfNotNull(
            homePin?.let { Triple(it, R.string.explore_role_home, RideHudIcons.Home) },
            workPin?.let { Triple(it, R.string.explore_role_work, RideHudIcons.Briefcase) },
        ).forEach { (pin, labelRes, icon) ->
            ElevatedFilterChip(
                selected = false,
                onClick = { onPin(pin) },
                leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text(stringResource(labelRes)) },
            )
        }
        NearbyPlace.entries.forEach { place ->
            ElevatedFilterChip(
                selected = place == selected,
                onClick = { onNearby(place) },
                leadingIcon = { NearbyDot(place) },
                label = { Text(stringResource(place.labelRes())) },
            )
        }
        WhereAmIChip(onWhereAmI)
        trailing()
    }
}

@Composable
internal fun NearbySheet(state: NearbyState, units: UnitSystem, onOpen: (NearbyResult) -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    BottomCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (state.alongRoute) state.kind.titleAlongRouteRes() else state.kind.titleNearYouRes()),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            IconButton(onClick = onClose) { Icon(RideHudIcons.Close, contentDescription = stringResource(R.string.nearby_cd_close)) }
        }
        when {
            state.isSearching -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            state.error != null -> Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            state.results.isEmpty() -> Text(emptyMessage(context, state, units), style = MaterialTheme.typography.bodyMedium)
            // Short enough to keep the places themselves in view on the map.
            else -> LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 232.dp)) {
                items(state.results, key = { it.place.id }) { result ->
                    RideHudListItem(title = result.place.title, subtitle = nearbySubtitle(context, result, units), leadingIcon = RideHudIcons.Pin, onClick = { onOpen(result) })
                }
            }
        }
    }
}

private fun emptyMessage(context: Context, state: NearbyState, units: UnitSystem): String {
    val meters = if (state.alongRoute) NearbyPlaces.MAX_OFF_ROUTE_METERS else SqlitePlaceSearch.NEAREST_MAX_RADIUS_KM * 1000
    val distance = RideHudFormat.distance(context, meters.roundToInt(), units)
    return context.getString(if (state.alongRoute) state.kind.emptyAlongRouteRes() else state.kind.emptyNearYouRes(), distance)
}

internal fun nearbySubtitle(context: Context, result: NearbyResult, units: UnitSystem): String {
    val offset = result.offset ?: return result.place.subtitle
    val off = offset.offMeters.roundToInt()
    val ahead = RideHudFormat.distance(context, offset.alongMeters.roundToInt(), units)
    return if (off < ON_ROUTE_METERS) {
        context.getString(R.string.nearby_subtitle_on_route_ahead, ahead)
    } else {
        context.getString(R.string.nearby_subtitle_off_route_ahead, RideHudFormat.distance(context, off, units), ahead)
    }
}

private const val ON_ROUTE_METERS = 30
