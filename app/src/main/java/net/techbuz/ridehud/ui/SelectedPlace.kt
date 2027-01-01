package net.techbuz.ridehud.ui

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.navigation.NearbyPlace
import net.techbuz.ridehud.data.navigation.NearbyResult
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.navigation.placeTypeLabel
import net.techbuz.ridehud.domain.navigation.DROPPED_PIN
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.domain.navigation.samePlace
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.i18n.UiText
import net.techbuz.ridehud.map.MapTap
import net.techbuz.ridehud.map.TapSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal const val AREA_TYPE = "Area"

// The place whose sheet is open. It is not part of the trip, so opening it plans nothing and uses no online request.
data class SelectedPlace(
    val name: String,
    // Null for an online result, whose position costs a request and is looked up only when an action needs it.
    val point: GeoPoint?,
    val localName: String? = null,
    val type: String? = null,
    val area: String? = null,
    val result: SearchResult? = null,
    // Back returns to the search results, which may have cost an online request.
    val fromSearch: Boolean = false,
    val isLocating: Boolean = false,
) {
    val detail: String get() = when {
        type != null && area != null -> "$type in $area"
        else -> type ?: area.orEmpty()
    }

    fun detail(context: Context): String = when {
        type != null && area != null -> AppLocales.localizedContext(context).getString(R.string.place_detail_in, type, area)
        else -> type ?: area.orEmpty()
    }
}

// The place whose sheet is open, and what the rider tapped on it while its position is still being looked up.
internal class OpenPlace(
    private val scope: CoroutineScope,
    private val locate: suspend (SearchResult) -> Result<GeoPoint>,
    private val onFailure: (SearchResult, Throwable) -> Unit,
) {
    private val _shown = MutableStateFlow<SelectedPlace?>(null)
    val shown: StateFlow<SelectedPlace?> = _shown.asStateFlow()

    // Counts the rider's own choices, because closing a place or opening another also calls off what they tapped on it.
    private var choice = 0

    // Counts the times the sheet made way for a rider who set off.
    private var hides = 0
    private var lookups = 0

    fun show(place: SelectedPlace?) {
        choice += 1
        _shown.value = place
    }

    // With no sheet open there is nothing to call off, so a tap on the empty map keeps a stop that is still on its way.
    fun close() {
        if (_shown.value != null) show(null)
    }

    // For a rider who sets off: the sheet makes way, and only an action that asked for it still runs.
    fun hide() {
        hides += 1
        _shown.value = null
    }

    fun update(change: (SelectedPlace) -> SelectedPlace) = _shown.update { it?.let(change) }

    // Looks an online result up once, however many buttons need its position. An action that would end the ride or open a window must not run once the rider is moving.
    fun withPosition(runsAfterHide: Boolean = false, use: (SelectedPlace) -> Unit) {
        val selected = _shown.value ?: return
        if (selected.isLocating) return
        if (selected.point != null) return use(selected)
        val result = selected.result ?: return
        val tapped = choice
        val hidden = hides
        lookups += 1
        val lookup = lookups
        update { it.copy(isLocating = true) }
        scope.launch {
            val found = locate(result)
            val point = found.getOrNull()
            // The lookup is paid for, so a place opened again keeps the answer even when its action was called off.
            // Opened again, it can have a newer lookup running that its buttons still wait for.
            update { if (it.result == result) it.copy(isLocating = it.isLocating && lookup != lookups, point = point ?: it.point) else it }
            if (choice != tapped || (hides != hidden && !runsAfterHide)) return@launch
            if (point != null) use(selected.copy(point = point)) else found.exceptionOrNull()?.let { onFailure(result, it) }
        }
    }
}

// Where the open place stands in the trip on the map.
sealed interface TripRole {
    data object None : TripRole
    data class Stop(val index: Int) : TripRole
    data object Destination : TripRole
}

internal fun tripRole(place: SelectedPlace, stops: List<RouteStop>, destination: RouteStop?): TripRole {
    val point = place.point ?: return TripRole.None
    if (destination != null && samePlace(destination.point, destination.label, point, place.name)) return TripRole.Destination
    val index = stops.indexOfFirst { samePlace(it.point, it.label, point, place.name) }
    return if (index >= 0) TripRole.Stop(index) else TripRole.None
}

data class NearbyState(
    val kind: NearbyPlace,
    val alongRoute: Boolean,
    val isSearching: Boolean = true,
    val results: List<NearbyResult> = emptyList(),
    val error: String? = null,
    val errorText: UiText? = null,
)

// The rider's own markers carry no names, and zoomed out the map returns their position up to hundreds of metres off, so the closest known place is the one tapped.
internal fun MapTap.toSelectedPlace(
    context: Context,
    trip: List<RouteStop>,
    saved: List<RouteStop>,
    results: List<NearbyResult>,
): SelectedPlace? {
    val localized = AppLocales.localizedContext(context)
    val tapped = place ?: return null
    return when (tapped.source) {
        TapSource.TRIP -> trip.closestTo(tapped.point) { it.point }?.let { SelectedPlace(it.label, it.point) }
        TapSource.SAVED -> saved.closestTo(tapped.point) { it.point }?.let { SelectedPlace(it.label, it.point) }
        TapSource.RESULT -> results.closestTo(tapped.point) { it.place.point }?.place?.toSelectedPlace()
        TapSource.AREA -> SelectedPlace(tapped.name ?: return null, tapped.point, tapped.localName, type = localized.getString(R.string.place_area_type))
        TapSource.POI -> {
            val type = tapped.kind?.let { placeTypeLabel(localized, it) }
            SelectedPlace(tapped.name ?: type ?: return null, tapped.point, tapped.localName, type.takeIf { tapped.name != null })
        }
    }
}

@Deprecated("Use Context overload for localized place types")
@Suppress("DEPRECATION")
internal fun MapTap.toSelectedPlace(trip: List<RouteStop>, saved: List<RouteStop>, results: List<NearbyResult>): SelectedPlace? {
    val tapped = place ?: return null
    return when (tapped.source) {
        TapSource.TRIP -> trip.closestTo(tapped.point) { it.point }?.let { SelectedPlace(it.label, it.point) }
        TapSource.SAVED -> saved.closestTo(tapped.point) { it.point }?.let { SelectedPlace(it.label, it.point) }
        TapSource.RESULT -> results.closestTo(tapped.point) { it.place.point }?.place?.toSelectedPlace()
        TapSource.AREA -> SelectedPlace(tapped.name ?: return null, tapped.point, tapped.localName, type = AREA_TYPE)
        TapSource.POI -> {
            val type = tapped.kind?.let(::placeTypeLabel)
            SelectedPlace(tapped.name ?: type ?: return null, tapped.point, tapped.localName, type.takeIf { tapped.name != null })
        }
    }
}

private fun <T> List<T>.closestTo(point: GeoPoint, at: (T) -> GeoPoint?): T? =
    filter { at(it) != null }.minByOrNull { ReplayNavigationEngine.haversineMeters(at(it)!!, point) }

internal fun MapTap.toDroppedPin(context: Context): SelectedPlace {
    val localized = AppLocales.localizedContext(context)
    return SelectedPlace(
        localized.getString(R.string.place_dropped_pin),
        point,
        type = roadName?.let { localized.getString(R.string.place_near_road, it) },
    )
}

@Deprecated("Use Context overload for localized dropped pin labels")
internal fun MapTap.toDroppedPin(): SelectedPlace = SelectedPlace(DROPPED_PIN, point, type = roadName?.let { "Near $it" })

internal fun SearchResult.toSelectedPlace(fromSearch: Boolean = false): SelectedPlace =
    SelectedPlace(title, point, type = subtitle.substringBefore(" - ").ifBlank { null }, result = this, fromSearch = fromSearch)
