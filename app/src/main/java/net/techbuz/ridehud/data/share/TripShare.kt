package net.techbuz.ridehud.data.share

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.gpx.GpxCodec
import net.techbuz.ridehud.data.gpx.GpxWaypoint
import net.techbuz.ridehud.domain.navigation.DROPPED_PIN
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.i18n.AppLocales
import net.techbuz.ridehud.core.protocol.RiderProfile
import java.util.Locale

private const val TRIP_TO = "Ride to "
private const val TRIP_VIA = " via "
private const val UNNAMED_END = "a dropped pin"

private data class TripTitlePattern(
    val prefix: String,
    val suffix: String = "",
    val viaPrefix: String,
    val viaSuffix: String = "",
    val unnamedEnd: String,
)

private val KNOWN_TRIP_PATTERNS: List<TripTitlePattern> = listOf(
    TripTitlePattern(prefix = "Ride to ", viaPrefix = " via ", unnamedEnd = "a dropped pin"),
    TripTitlePattern(prefix = "Fahrt nach ", viaPrefix = " \u00fcber ", unnamedEnd = "eine gesetzte Markierung"),
    TripTitlePattern(prefix = "Trajet vers ", viaPrefix = " via ", unnamedEnd = "un rep\u00e8re plac\u00e9"),
    TripTitlePattern(prefix = "Ruta hacia ", viaPrefix = " por ", unnamedEnd = "un marcador colocado"),
    TripTitlePattern(prefix = "Percorso verso ", viaPrefix = " via ", unnamedEnd = "un segnaposto"),
    TripTitlePattern(prefix = "Rit naar ", viaPrefix = " via ", unnamedEnd = "een geplaatste pin"),
    TripTitlePattern(prefix = "", suffix = "\u3078\u306e\u30e9\u30a4\u30c9", viaPrefix = "\uff08", viaSuffix = "\u7d4c\u7531\uff09", unnamedEnd = "\u30c9\u30ed\u30c3\u30d7\u3057\u305f\u30d4\u30f3"),
    TripTitlePattern(prefix = "", suffix = " \ub77c\uc774\ub4dc", viaPrefix = " (", viaSuffix = " \uacbd\uc720)", unnamedEnd = "\uc9c0\uc815\ud55c \ud540"),
    TripTitlePattern(prefix = "", suffix = " \u0baa\u0baf\u0ba3\u0bae\u0bcd", viaPrefix = " (", viaSuffix = " \u0bb5\u0bb4\u0bbf\u0baf\u0bbe\u0b95)", unnamedEnd = "\u0b95\u0bc1\u0bb1\u0bbf\u0ba4\u0bcd\u0ba4 \u0b87\u0b9f\u0bae\u0bcd"),
    TripTitlePattern(prefix = "", suffix = " \u0915\u0940 \u0938\u0935\u093e\u0930\u0940", viaPrefix = " (", viaSuffix = " \u0939\u094b\u0924\u0947 \u0939\u0941\u090f)", unnamedEnd = "\u092a\u093f\u0928 \u0915\u093f\u092f\u093e \u0917\u092f\u093e \u0938\u094d\u0925\u093e\u0928"),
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

        // The place a [Trip.title] names, for a trip shared from one RideHud to another. Null for a pin without a name.
        fun destinationIn(title: String, hasStops: Boolean): String? {
            for (pattern in KNOWN_TRIP_PATTERNS) {
                if (!title.startsWith(pattern.prefix)) continue
                val body = title.removePrefix(pattern.prefix)
                // Include the ride suffix in the delimiter because a stop name may itself contain parentheses.
                val destination = if (hasStops && body.endsWith(pattern.viaSuffix) && pattern.suffix + pattern.viaPrefix in body) {
                    body.substringBeforeLast(pattern.suffix + pattern.viaPrefix)
                } else {
                    if (!body.endsWith(pattern.suffix)) continue
                    body.removeSuffix(pattern.suffix)
                }
                return destination.takeIf { it != pattern.unnamedEnd }
            }
            return title
        }

        fun coordinates(point: GeoPoint): String = String.format(Locale.US, "%.6f,%.6f", point.latitude, point.longitude)
    }
}
