package com.radr.app.data.share

import android.content.Context
import com.radr.app.R
import com.radr.app.data.gpx.GpxCodec
import com.radr.app.data.gpx.GpxWaypoint
import com.radr.app.domain.navigation.DROPPED_PIN
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.i18n.AppLocales
import com.radr.core.protocol.RiderProfile
import java.util.Locale

private const val TRIP_TO = "Ride to "
private const val TRIP_VIA = " via "
private const val UNNAMED_END = "a dropped pin"

private data class TripTitlePattern(val prefix: String, val via: String, val unnamedEnd: String)

private val KNOWN_TRIP_PATTERNS: List<TripTitlePattern> = listOf(
    TripTitlePattern("Ride to ", " via ", "a dropped pin"),
    TripTitlePattern("Fahrt nach ", " \u00fcber ", "eine gesetzte Markierung"),
    TripTitlePattern("Trajet vers ", " via ", "un rep\u00e8re plac\u00e9"),
)

// What a rider sends to someone else. The link is Google's documented form, which opens in any browser and needs no key.
sealed interface OutgoingShare {
    val title: String
    val link: String
    val message: String get() = "$title\n$link"

    fun title(context: Context): String = title

    fun message(context: Context): String = "${title(context)}\n$link"

    data class Place(val place: SharedPoint) : OutgoingShare {
        override val title: String get() = place.label ?: DROPPED_PIN
        override val link: String get() = "https://www.google.com/maps/search/?api=1&query=${coordinates(place.point)}"

        override fun title(context: Context): String =
            place.label ?: AppLocales.localizedContext(context).getString(R.string.share_dropped_pin)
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

        override fun title(context: Context): String {
            val localized = AppLocales.localizedContext(context)
            val end = destination.label ?: localized.getString(R.string.share_trip_unnamed_end)
            val via = stops.mapNotNull { it.label }
            return if (via.isEmpty()) {
                localized.getString(R.string.share_trip_to, end)
            } else {
                localized.getString(R.string.share_trip_to_via, end, via.joinToString(", "))
            }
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

        fun gpx(context: Context): String {
            val localized = AppLocales.localizedContext(context)
            val startLabel = localized.getString(R.string.share_trip_start)
            return GpxCodec.exportTrip(
                name = title(localized),
                places = (listOfNotNull(from?.let { SharedPoint(it, startLabel) }) + stops + destination).map { GpxWaypoint(it.label, it.point) },
            )
        }

        fun gpx(): String = GpxCodec.exportTrip(
            name = title,
            places = (listOfNotNull(from?.let { SharedPoint(it, "Start") }) + stops + destination).map { GpxWaypoint(it.label, it.point) },
        )
    }

    companion object {
        const val BROWSER_STOPS = 3

        // The place a [Trip.title] names, for a trip shared from one Radr to another. Null for a pin without a name.
        fun destinationIn(title: String, hasStops: Boolean): String? {
            val pattern = KNOWN_TRIP_PATTERNS.firstOrNull { title.startsWith(it.prefix) } ?: return title
            val end = title.removePrefix(pattern.prefix)
            val destination = if (hasStops && pattern.via in end) end.substringBeforeLast(pattern.via) else end
            return destination.takeIf { it != pattern.unnamedEnd }
        }

        fun coordinates(point: GeoPoint): String = String.format(Locale.US, "%.6f,%.6f", point.latitude, point.longitude)
    }
}
