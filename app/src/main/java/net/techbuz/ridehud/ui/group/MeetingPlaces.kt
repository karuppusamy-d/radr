package net.techbuz.ridehud.ui.group

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.techbuz.ridehud.data.group.MAX_OFF_LINE_METERS
import net.techbuz.ridehud.data.group.SharedTrip
import net.techbuz.ridehud.data.group.isAtHome
import net.techbuz.ridehud.data.map.LineMapGaps
import net.techbuz.ridehud.data.navigation.NearbyPlaces
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.navigation.RouteLine
import net.techbuz.ridehud.domain.navigation.DROPPED_PIN
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.Geocoder
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.domain.navigation.samePlace
import net.techbuz.ridehud.map.MapTap
import net.techbuz.ridehud.ui.toSelectedPlace
import kotlin.math.cos

// The public places that are suggested, by their names in the region packs. A tea stall is a cafe there.
internal enum class MeetingType(val category: String, vararg val kinds: String) {
    FUEL("fuel", "fuel"),
    TEA("food", "cafe"),
    MEAL("food", "restaurant", "fast_food"),
}

// Only the [place] ever goes to the group. The [detail], such as "Cafe, Old Town", is for the leader.
internal data class MeetingPlace(val place: RouteStop, val detail: String? = null, val type: MeetingType? = null) {
    val point: GeoPoint get() = place.point

    fun isSame(other: MeetingPlace) = samePlace(point, place.label, other.point, other.place.label)

    // Closer than [isSame], because the pump across the road can have the same name and is another place to meet.
    fun isAt(other: MeetingPlace) = isSame(other) && ReplayNavigationEngine.haversineMeters(point, other.point) <= SAME_ROW_METERS

    override fun toString(): String = "MeetingPlace"
}

// What the map shows. Raising [request] looks at the same places again.
internal data class MapAim(val at: List<GeoPoint> = emptyList(), val request: Int = 0) {
    fun moveTo(places: List<GeoPoint>) = MapAim(places, request + 1)

    override fun toString(): String = "MapAim"
}

// The open page behind "Choose meeting point". Nothing here is part of the ride before the leader confirms the [chosen] place.
internal data class MeetingDraft(
    val chosen: MeetingPlace? = null,
    // From the map or the search, or the meeting point until now, when no list below has it.
    val added: MeetingPlace? = null,
    // Null while it looks for them.
    val suggested: List<MeetingPlace>? = null,
    val onTrip: List<MeetingPlace> = emptyList(),
    val saved: List<MeetingPlace> = emptyList(),
    // Set when there is no map on this phone where the suggestions would be.
    val gap: LineMapGaps? = null,
    // The listed places without a map on this phone.
    val unmapped: Set<GeoPoint> = emptySet(),
    // Where the leader was when this page first knew it.
    val position: GeoPoint? = null,
    // Null while the search is closed.
    val query: String? = null,
    // Null before anything was searched, and while a search runs.
    val found: List<MeetingPlace>? = null,
    val aim: MapAim = MapAim(),
    // Until the leader touches the map or chooses a place, or it has shown the suggestions.
    val mayMoveMap: Boolean = true,
) {
    // Every place once, in the first list that has it.
    val rows: List<MeetingPlace> get() = onTrip + suggested.orEmpty() + saved

    fun with(place: MeetingPlace): MeetingDraft {
        val row = rows.firstOrNull { it.isAt(place) }
        return copy(chosen = row ?: place, added = if (row == null) place else added)
    }

    override fun toString(): String = "MeetingDraft"
}

// Where a group of this trip would meet, so the map, the suggestions and the search all look there.
internal fun CreateDraft.meetingArea(position: GeoPoint?): GeoPoint = preview.firstOrNull() ?: trip.start?.point ?: position ?: trip.destination.point

// Places that can tell where the leader lives.
internal fun CreateDraft.privatePlaces(position: GeoPoint?): List<GeoPoint> =
    listOfNotNull(position, home, preview.firstOrNull()?.takeIf { trip.start == null }) + trip.ownPositions

// Null when the trip has a start that can be the meeting point.
internal fun CreateDraft.suggestsAround(position: GeoPoint?): GeoPoint? {
    val start = trip.start?.point ?: return position
    return start.takeIf { it in trip.ownPositions || it.isAtHome(home) }
}

// The nearest pump or tea stall can hint at a home, and so can one that the leader taps.
internal fun GeoPoint.isCloseTo(places: List<GeoPoint>): Boolean = places.any { ReplayNavigationEngine.haversineMeters(it, this) < CLOSE_METERS }

// Places of the trip itself where a group could meet. Home and a place that is only where the leader was are never among them.
internal fun SharedTrip.meetingPoints(home: GeoPoint?): List<RouteStop> =
    (listOfNotNull(start) + stops).filter { it.point !in ownPositions && !it.point.isAtHome(home) }.distinct()

internal fun List<MeetingPlace>.withoutTwins(): List<MeetingPlace> = fold(emptyList()) { kept, place -> if (kept.any { it.isSame(place) }) kept else kept + place }

// Wider than high, like the map.
internal fun GeoPoint.surroundings(): List<GeoPoint> {
    val north = SHOWN_METERS_NORTH / METERS_PER_DEGREE
    val east = SHOWN_METERS_EAST / (METERS_PER_DEGREE * cos(Math.toRadians(latitude)).coerceAtLeast(0.01))
    return listOf(GeoPoint(latitude - north, longitude - east), GeoPoint(latitude + north, longitude + east))
}

// Beside the first part of the previewed route, in the order of the ride.
internal suspend fun NearbyPlaces.meetingPlacesAlong(route: List<GeoPoint>, avoid: List<GeoPoint>): List<MeetingPlace> = withContext(Dispatchers.Default) {
    val whole = RouteLine(route)
    val end = minOf(whole.lengthMeters, MAX_AWAY_METERS)
    // In a town the places around the start would fill the whole answer, and then all be left out.
    val from = generateSequence(0.0) { it + STEP_METERS }.takeWhile { it < end }.firstOrNull { !whole.pointAt(it).isCloseTo(avoid) } ?: return@withContext emptyList()
    val ahead = whole.between(from, end)
    suggested { category, kind ->
        along(category, kind, ahead) { it.offset!!.offMeters <= MAX_OFF_LINE_METERS && it.place.point?.isCloseTo(avoid) == false }
            .getOrDefault(emptyList()).map { it.place to it.offset!!.alongMeters }
    }
}

// Closest first.
internal suspend fun NearbyPlaces.meetingPlacesAround(point: GeoPoint, avoid: List<GeoPoint>): List<MeetingPlace> = withContext(Dispatchers.Default) {
    suggested { category, kind -> closest(category, kind, point, avoid) }
}

private suspend fun NearbyPlaces.closest(category: String, kind: String, point: GeoPoint, avoid: List<GeoPoint>): List<Pair<SearchResult, Double>> {
    var limit = FIRST_LIMIT
    while (true) {
        val found = around(category, kind, point, limit).getOrDefault(emptyList()).mapNotNull { place -> place.point?.let { place to ReplayNavigationEngine.haversineMeters(point, it) } }
        val near = found.filter { (place, meters) -> meters <= MAX_AWAY_METERS && !place.point!!.isCloseTo(avoid) }
        // In a city centre more than the first answer can be too close to the leader.
        if (near.firstDifferent().size >= PER_TYPE || found.size < limit || limit >= LAST_LIMIT || found.any { it.second > MAX_AWAY_METERS }) return near
        limit *= 4
    }
}

private suspend fun suggested(find: suspend (category: String, kind: String) -> List<Pair<SearchResult, Double>>): List<MeetingPlace> =
    MeetingType.entries.flatMap { type ->
        type.kinds.flatMap { find(type.category, it) }.sortedBy { it.second }.firstDifferent().map { (place, meters) -> place.toMeetingPlace(type) to meters }
    }.sortedBy { it.second }.map { it.first }.withoutTwins()

// Two pumps with one name on both sides of a road are shown as one, and must not take the place of the next pump.
private fun List<Pair<SearchResult, Double>>.firstDifferent(): List<Pair<SearchResult, Double>> = fold(emptyList()) { kept, next ->
    if (kept.size == PER_TYPE || kept.any { samePlace(it.first.point!!, it.first.title, next.first.point!!, next.first.title) }) kept else kept + next
}

// Every place that [onPhone] finds, also those with the same name. [merged] is the search of the main map, which measures from [near] and helps out with older maps.
internal suspend fun meetingPlacesNamed(query: String, near: GeoPoint, onPhone: Geocoder, merged: Geocoder): List<MeetingPlace> =
    onPhone.search(query, near).getOrDefault(emptyList())
        .ifEmpty { merged.search(query, near).getOrDefault(emptyList()).map { it.copy(subtitle = "") } }
        .mapNotNull { place -> place.point?.let { MeetingPlace(RouteStop(it, place.title), place.subtitle.ifBlank { null }) } }

private fun SearchResult.toMeetingPlace(type: MeetingType) = MeetingPlace(RouteStop(checkNotNull(point), title), subtitle.ifBlank { null }, type)

// A pump without a name is "Fuel station". A pin without any name gets one on the phone of each rider.
internal fun MapTap.toMeetingPlace(context: Context): MeetingPlace {
    val known = toSelectedPlace(context, emptyList(), emptyList(), emptyList())
    return MeetingPlace(RouteStop(known?.point ?: point, known?.name ?: roadName ?: DROPPED_PIN), known?.type)
}

private const val PER_TYPE = 2
private const val SAME_ROW_METERS = 30.0
private const val CLOSE_METERS = 500.0
private const val MAX_AWAY_METERS = 15_000.0
private const val STEP_METERS = 100.0
private const val FIRST_LIMIT = 50
private const val LAST_LIMIT = 800
private const val SHOWN_METERS_NORTH = 1_000.0
private const val SHOWN_METERS_EAST = 2_500.0
private const val METERS_PER_DEGREE = 111_320.0
