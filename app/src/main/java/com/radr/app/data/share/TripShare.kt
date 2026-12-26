package com.radr.app.data.share

import com.radr.app.data.gpx.GpxCodec
import com.radr.app.data.gpx.GpxWaypoint
import com.radr.app.domain.navigation.DROPPED_PIN
import com.radr.app.domain.navigation.GeoPoint
import com.radr.core.protocol.RiderProfile
import java.util.Locale

private const val TRIP_TO = "Ride to "
private const val TRIP_VIA = " via "
private const val UNNAMED_END = "a dropped pin"

// What a rider sends to someone else. The link is Google's documented form, which opens in any browser and needs no key.
sealed interface OutgoingShare {
    val title: String
    val link: String
    val message: String get() = "$title\n$link"

    data class Place(val place: SharedPoint) : OutgoingShare {
        override val title: String get() = place.label ?: DROPPED_PIN
        override val link: String get() = "https://www.google.com/maps/search/?api=1&query=${coordinates(place.point)}"
    }

    // [from] stays null unless the rider asks for it, because it is where they are now.
    data class Trip(
        val destination: SharedPoint,
        val stops: List<SharedPoint>,
        val profile: RiderProfile,
        val from: GeoPoint? = null,
    ) : OutgoingShare {
        override val title: String
            get() {
                val via = stops.mapNotNull { it.label }
                return "$TRIP_TO${destination.label ?: UNNAMED_END}" + if (via.isEmpty()) "" else "$TRIP_VIA${via.joinToString(", ")}"
            }
        override val link: String
            get() = buildString {
                append("https://www.google.com/maps/dir/?api=1")
                from?.let { append("&origin=").append(coordinates(it)) }
                append("&destination=").append(coordinates(destination.point))
                if (stops.isNotEmpty()) append("&waypoints=").append(stops.joinToString("%7C") { coordinates(it.point) })
                append("&travelmode=").append(if (profile == RiderProfile.BICYCLE) "bicycling" else "two-wheeler")
            }

        // Google opens at most this many in a phone browser, and up to nine in its app.
        val exceedsBrowserStops: Boolean get() = stops.size > BROWSER_STOPS

        fun gpx(): String = GpxCodec.exportTrip(
            name = title,
            places = (listOfNotNull(from?.let { SharedPoint(it, "Start") }) + stops + destination).map { GpxWaypoint(it.label, it.point) },
        )
    }

    companion object {
        const val BROWSER_STOPS = 3

        // The place a [Trip.title] names, for a trip shared from one Radr to another. Null for a pin without a name.
        fun destinationIn(title: String, hasStops: Boolean): String? {
            if (!title.startsWith(TRIP_TO)) return title
            val end = title.removePrefix(TRIP_TO)
            return (if (hasStops) end.substringBeforeLast(TRIP_VIA) else end).takeIf { it != UNNAMED_END }
        }

        fun coordinates(point: GeoPoint): String = String.format(Locale.US, "%.6f,%.6f", point.latitude, point.longitude)
    }
}
