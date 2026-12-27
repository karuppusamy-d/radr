package net.techbuz.ridehud.data.gpx

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.i18n.AppLocales

private const val DEFAULT_NAME = "GPX"

val GpxDocument.title: String get() = name?.takeIf { it.isNotBlank() } ?: DEFAULT_NAME

fun GpxDocument.title(context: Context): String =
    name?.takeIf { it.isNotBlank() } ?: AppLocales.localizedContext(context).getString(R.string.gpx_default_name)

private fun GpxDocument.named(points: List<GpxWaypoint>, context: Context? = null): List<SharedPoint> {
    val label = context?.let(::title) ?: title
    return points.mapIndexed { i, it -> SharedPoint(it.point, it.name?.takeIf(String::isNotBlank) ?: "$label ${i + 1}") }
}

private fun GpxDocument.trackEnd(context: Context? = null): SharedPoint? = track.lastOrNull()?.let {
    val endLabel = if (context != null) {
        val localized = AppLocales.localizedContext(context)
        localized.getString(R.string.gpx_track_end_suffix, title(localized))
    } else {
        "$title (track end)"
    }
    SharedPoint(it, endLabel)
}

// Track-only files become one pin at the track end so the rider can route to where it finishes.
fun GpxDocument.placesToSave(context: Context? = null): List<SharedPoint> = named(waypoints, context).ifEmpty { listOfNotNull(trackEnd(context)) }

// What RideHud can plan from a file. It picks its own roads, so [isExact] says whether every place in the file is on the way.
data class GpxTrip(val stops: List<RouteStop>, val destination: SharedPoint, val isExact: Boolean)

fun GpxDocument.trip(maxStops: Int, context: Context? = null): GpxTrip? {
    // Waypoints beside a recorded track only mark places along it, and need not be in riding order.
    if (routePoints.isEmpty()) trackEnd(context)?.let { return GpxTrip(emptyList(), it, isExact = false) }
    val places = named(routePoints.ifEmpty { waypoints }, context)
    // Longer lists only shape the line, and stopping at every bend of it would be useless.
    if (places.isEmpty() || places.size > maxStops + 1) {
        val end = places.lastOrNull() ?: return null
        return GpxTrip(emptyList(), end, isExact = false)
    }
    return GpxTrip(places.dropLast(1).map { RouteStop(it.point, it.label.orEmpty()) }, places.last(), isExact = true)
}
