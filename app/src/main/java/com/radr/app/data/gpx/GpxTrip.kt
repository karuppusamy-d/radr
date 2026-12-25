package com.radr.app.data.gpx

import com.radr.app.data.share.SharedPoint
import com.radr.app.domain.navigation.RouteStop

private const val DEFAULT_NAME = "GPX"

val GpxDocument.title: String get() = name?.takeIf { it.isNotBlank() } ?: DEFAULT_NAME

private fun GpxDocument.named(points: List<GpxWaypoint>): List<SharedPoint> =
    points.mapIndexed { i, it -> SharedPoint(it.point, it.name?.takeIf(String::isNotBlank) ?: "$title ${i + 1}") }

private fun GpxDocument.trackEnd(): SharedPoint? = track.lastOrNull()?.let { SharedPoint(it, "$title (track end)") }

// Track-only files become one pin at the track end so the rider can route to where it finishes.
fun GpxDocument.placesToSave(): List<SharedPoint> = named(waypoints).ifEmpty { listOfNotNull(trackEnd()) }

// What Radr can plan from a file. It picks its own roads, so [isExact] says whether every place in the file is on the way.
data class GpxTrip(val stops: List<RouteStop>, val destination: SharedPoint, val isExact: Boolean)

fun GpxDocument.trip(maxStops: Int): GpxTrip? {
    // Waypoints beside a recorded track only mark places along it, and need not be in riding order.
    if (routePoints.isEmpty()) trackEnd()?.let { return GpxTrip(emptyList(), it, isExact = false) }
    val places = named(routePoints.ifEmpty { waypoints })
    // Longer lists only shape the line, and stopping at every bend of it would be useless.
    if (places.isEmpty() || places.size > maxStops + 1) {
        val end = places.lastOrNull() ?: return null
        return GpxTrip(emptyList(), end, isExact = false)
    }
    return GpxTrip(places.dropLast(1).map { RouteStop(it.point, it.label.orEmpty()) }, places.last(), isExact = true)
}
