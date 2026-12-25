package com.radr.app.ui

import com.radr.app.data.navigation.NearbyPlace
import com.radr.app.data.navigation.NearbyResult
import com.radr.app.data.navigation.placeTypeLabel
import com.radr.app.domain.navigation.DROPPED_PIN
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.domain.navigation.SearchResult
import com.radr.app.domain.navigation.samePlace
import com.radr.app.map.MapTap
import com.radr.app.map.TapSource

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
)

// [mine] are the trip's stops and the rider's saved places, whose names the map markers do not carry.
internal fun MapTap.toSelectedPlace(mine: List<RouteStop>, results: List<NearbyResult>): SelectedPlace? {
    val tapped = place ?: return null
    return when (tapped.source) {
        TapSource.TRIP, TapSource.SAVED -> mine.firstOrNull { samePlace(it.point, null, tapped.point, null) }?.let { SelectedPlace(it.label, it.point) }
        TapSource.RESULT -> results.firstOrNull { it.place.point?.let { at -> samePlace(at, null, tapped.point, null) } == true }?.place?.toSelectedPlace()
        TapSource.AREA -> SelectedPlace(tapped.name ?: return null, tapped.point, tapped.localName, type = AREA_TYPE)
        TapSource.POI -> {
            val type = tapped.kind?.let(::placeTypeLabel)
            SelectedPlace(tapped.name ?: type ?: return null, tapped.point, tapped.localName, type.takeIf { tapped.name != null })
        }
    }
}

internal fun MapTap.toDroppedPin(): SelectedPlace = SelectedPlace(DROPPED_PIN, point, type = roadName?.let { "Near $it" })

internal fun SearchResult.toSelectedPlace(fromSearch: Boolean = false): SelectedPlace =
    SelectedPlace(title, point, type = subtitle.substringBefore(" (offline)").substringBefore(" - ").ifBlank { null }, result = this, fromSearch = fromSearch)
