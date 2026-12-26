package com.radr.app.domain.navigation

import com.radr.app.data.navigation.ReplayNavigationEngine

internal const val MAX_STOPS = 8
internal const val DROPPED_PIN = "Dropped pin"
private val DROPPED_PIN_SENTINELS = setOf(
    DROPPED_PIN,
    "Gesetzte Markierung",
    "Rep\u00e8re plac\u00e9",
)

internal fun isDroppedPinLabel(label: String?): Boolean =
    label.isNullOrBlank() || DROPPED_PIN_SENTINELS.any { it.equals(label.trim(), ignoreCase = true) }

// The same letters are on the trip card, the stop editor and the map.
internal fun stopLetter(index: Int): String = ('A' + index).toString()

// Tiles, search and saved pins give one shop slightly different coordinates, while its neighbour in a mall can be just as close. Every pin has the same name, so only its position counts.
internal fun samePlace(a: GeoPoint, aLabel: String?, b: GeoPoint, bLabel: String?): Boolean {
    val meters = ReplayNavigationEngine.haversineMeters(a, b)
    return meters <= SAME_SPOT_METERS || (meters <= SAME_NAME_METERS && !isDroppedPinLabel(aLabel) && !isDroppedPinLabel(bLabel) && aLabel.equals(bLabel, ignoreCase = true))
}

internal fun alreadyOnTrip(label: String): String = "$label is already on this trip."

private const val SAME_SPOT_METERS = 3.0
private const val SAME_NAME_METERS = 150.0

// Riders add stops in any order, so each goes where it lengthens the trip least.
internal fun List<RouteStop>.withStop(stop: RouteStop, origin: GeoPoint?, destination: GeoPoint): List<RouteStop> {
    if (origin == null) return this + stop
    val points = listOf(origin) + map { it.point } + destination
    val at = (0..size).minBy { i ->
        ReplayNavigationEngine.haversineMeters(points[i], stop.point) + ReplayNavigationEngine.haversineMeters(stop.point, points[i + 1]) -
            ReplayNavigationEngine.haversineMeters(points[i], points[i + 1])
    }
    return take(at) + stop + drop(at)
}
