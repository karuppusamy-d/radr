package net.techbuz.ridehud.data.share

import net.techbuz.ridehud.domain.navigation.GeoPoint
import java.net.URLDecoder
import java.util.Locale

data class SharedPoint(val point: GeoPoint, val label: String? = null)

sealed interface SharedLocation {
    // start is set only when the sender shared a trip between two places.
    data class Place(
        val destination: SharedPoint,
        val start: SharedPoint? = null,
        val stops: List<SharedPoint> = emptyList(),
        // Stops the link names without saying where they are.
        val skippedStops: Int = 0,
    ) : SharedLocation

    // A name or address without coordinates, to look up in the installed maps.
    data class Named(val query: String) : SharedLocation

    // Only the link's owner knows where it leads, and RideHud does not ask them.
    data object ShortLink : SharedLocation

    data object Unreadable : SharedLocation
}

// Reads places from text and links other apps send, without any network request. Everything here is untrusted input.
object SharedLocationParser {
    private const val MAX_CHARS = 4096
    private const val MAX_NAME_CHARS = 120
    private const val NUMBER = """[-+]?\d{1,3}(?:\.\d{1,30})?"""

    // Free text needs four decimals on both numbers, so prices, dates and phone numbers are not mistaken for places.
    private val TEXT_PAIR = Regex(
        """(?<![\d.])([-+]?\d{1,2}\.\d{4,30})\s?\u00B0?\s?([NSns])?\s?,\s?([-+]?\d{1,3}\.\d{4,30})(?!\d|\.\d)(?:[ \t]?\u00B0?[ \t]?([EWew])(?![A-Za-z/]))?""",
    )
    private val AFTER_COORDINATES = Regex("""\s*(?:[.,;()\n-]|$)""")
    private const val DEGREE = '\u00B0'
    private val PAIR = Regex("""\s*($NUMBER)\s*,\s*($NUMBER)\s*(?:,\s*$NUMBER\s*)?""")
    private val LABELLED_PAIR = Regex("""\s*($NUMBER)\s*,\s*($NUMBER)\s*(?:\((.*?)\)?)?\s*""")
    private val LINK = Regex("""(?:https?://|geo:|google\.navigation:)\S+""", RegexOption.IGNORE_CASE)
    private val GOOGLE_HOST = Regex("""(?:www\.|maps\.)?google\.[a-z]{2,3}(?:\.[a-z]{2})?""")
    private val SHORT_HOSTS = setOf("maps.app.goo.gl", "goo.gl", "maps.apple", "g.co")
    // Settings such as am=t and data=... follow the stops of a directions link.
    private val LINK_SETTING = Regex("""[a-z]+=.*""")
    private val WHITESPACE = Regex("""\s+""")
    private val PLACEHOLDER_NAMES = setOf(
        "dropped pin",
        "shared location",
        "location",
        "my location",
        "your location",
        "current location",
        "gesetzte markierung",
        "geteilter standort",
        "mein standort",
        "dein standort",
        "aktueller standort",
        "standort",
        "rep\u00e8re plac\u00e9",
        "position partag\u00e9e",
        "lieu partag\u00e9",
        "ma position",
        "votre position",
        "position actuelle",
        "position",
        "marcador colocado",
        "ubicaci\u00f3n compartida",
        "mi ubicaci\u00f3n",
        "tu ubicaci\u00f3n",
        "ubicaci\u00f3n actual",
        "ubicaci\u00f3n",
        "segnaposto",
        "posizione condivisa",
        "la mia posizione",
        "la tua posizione",
        "posizione attuale",
        "posizione",
        "geplaatste pin",
        "gedeelde locatie",
        "mijn locatie",
        "jouw locatie",
        "huidige locatie",
        "locatie",
        "\u30c9\u30ed\u30c3\u30d7\u3057\u305f\u30d4\u30f3",
        "\u5171\u6709\u3055\u308c\u305f\u4f4d\u7f6e\u60c5\u5831",
        "\u5171\u6709\u3055\u308c\u305f\u5834\u6240",
        "\u73fe\u5728\u5730",
        "\u4f4d\u7f6e\u60c5\u5831",
        "\uc9c0\uc815\ud55c \ud540",
        "\uacf5\uc720\ub41c \uc704\uce58",
        "\ub0b4 \uc704\uce58",
        "\ud604\uc7ac \uc704\uce58",
        "\uc704\uce58",
        "\u0b95\u0bc1\u0bb1\u0bbf\u0ba4\u0bcd\u0ba4 \u0b87\u0b9f\u0bae\u0bcd",
        "\u0baa\u0b95\u0bbf\u0bb0\u0bcd\u0ba8\u0bcd\u0ba4 \u0b87\u0b9f\u0bae\u0bcd",
        "\u0b8e\u0ba9\u0bcd \u0b87\u0b9f\u0bae\u0bcd",
        "\u0b89\u0b99\u0bcd\u0b95\u0bb3\u0bcd \u0b87\u0bb0\u0bc1\u0baa\u0bcd\u0baa\u0bbf\u0b9f\u0bae\u0bcd",
        "\u0ba4\u0bb1\u0bcd\u0baa\u0bcb\u0ba4\u0bc8\u0baf \u0b87\u0b9f\u0bae\u0bcd",
        "\u0b87\u0b9f\u0bae\u0bcd",
        "\u092a\u093f\u0928 \u0915\u093f\u092f\u093e \u0917\u092f\u093e \u0938\u094d\u0925\u093e\u0928",
        "\u0938\u093e\u091d\u093e \u0915\u093f\u092f\u093e \u0917\u092f\u093e \u0938\u094d\u0925\u093e\u0928",
        "\u092e\u0947\u0930\u093e \u0938\u094d\u0925\u093e\u0928",
        "\u0906\u092a\u0915\u0940 \u0932\u094b\u0915\u0947\u0936\u0928",
        "\u0935\u0930\u094d\u0924\u092e\u093e\u0928 \u0938\u094d\u0925\u093e\u0928",
        "\u0938\u094d\u0925\u093e\u0928",
    )

    fun parse(raw: String?): SharedLocation {
        val text = raw?.take(MAX_CHARS)?.trim().orEmpty()
        if (text.isEmpty()) return SharedLocation.Unreadable
        // A geo link may hold spaces in its label, so its line is read whole first.
        if (text.startsWith("geo:", ignoreCase = true)) {
            geo(text.lineSequence().first().substring(4)).takeIf { it != SharedLocation.Unreadable }?.let { return it }
        }
        if (text.startsWith("google.navigation:", ignoreCase = true)) return navigation(text.substringAfter(':'))

        val links = LINK.findAll(text).map { trimLink(it.value) }.toList()
        val prose = LINK.replace(text, "\n")
        val name = nameIn(prose)
        val fromLinks = links.map(::link)
        fromLinks.filterIsInstance<SharedLocation.Place>().firstOrNull()?.let { place ->
            val label = place.destination.label ?: if (links.any { "/maps/dir/" in it }) name?.let { OutgoingShare.destinationIn(it, place.stops.isNotEmpty()) } else name
            return place.copy(destination = place.destination.copy(label = label))
        }
        for (match in TEXT_PAIR.findAll(prose)) {
            val (latitude, northSouth, longitude, letter) = match.destructured
            // A lone W can also start a name ("W Hotel") or mean "with", so it needs other signs of being a compass point.
            val sure = northSouth.isNotEmpty() || DEGREE in match.value || AFTER_COORDINATES.matchesAt(prose, match.range.last + 1)
            val eastWest = letter.takeIf { sure }.orEmpty()
            val found = point(signed(latitude, northSouth), signed(longitude, eastWest)) ?: continue
            return SharedLocation.Place(SharedPoint(found, nameIn(prose.replace(if (sure) match.value else match.value.dropLast(letter.length), "\n"))))
        }
        // The link names the place; the words around it may only be chat.
        fromLinks.filterIsInstance<SharedLocation.Named>().firstOrNull()?.let { return it }
        if (name != null) return SharedLocation.Named(name)
        return if (SharedLocation.ShortLink in fromLinks) SharedLocation.ShortLink else SharedLocation.Unreadable
    }

    // A closing bracket belongs to the link only when the link also opened it.
    private fun trimLink(raw: String): String {
        var unmatched = raw.count { it == ')' } - raw.count { it == '(' }
        var end = raw.length
        while (end > 0 && (raw[end - 1] in ".,;!]>\"" || (raw[end - 1] == ')' && unmatched > 0))) {
            if (raw[end - 1] == ')') unmatched -= 1
            end -= 1
        }
        return raw.substring(0, end)
    }

    private fun signed(number: String, hemisphere: String): String =
        if (hemisphere.uppercase(Locale.ROOT) == "S" || hemisphere.uppercase(Locale.ROOT) == "W") "-" + number.trimStart('-', '+') else number

    fun containsLink(text: String): Boolean = LINK.containsMatchIn(text)

    private fun link(link: String): SharedLocation = when {
        link.startsWith("geo:", ignoreCase = true) -> geo(link.substring(4))
        link.startsWith("google.navigation:", ignoreCase = true) -> navigation(link.substringAfter(':'))
        else -> web(link)
    }

    // RFC 5870 plus Android's 0,0?q= form, whose q is either "lat,lon(Label)" or an address.
    private fun geo(body: String): SharedLocation {
        val center = pair(body.substringBefore('?').substringBefore(';'))
        val q = query(body)["q"] ?: return center?.let { SharedLocation.Place(SharedPoint(it)) } ?: SharedLocation.Unreadable
        labelledPair(q)?.let { return SharedLocation.Place(it) }
        // Next to real coordinates q is a search around them, such as "restaurants", so it does not name the point.
        if (center != null) return SharedLocation.Place(SharedPoint(center))
        return cleanName(q)?.let(SharedLocation::Named) ?: SharedLocation.Unreadable
    }

    private fun navigation(body: String): SharedLocation = target(query("?$body")["q"])

    private fun web(link: String): SharedLocation {
        val rest = link.substringAfter("://")
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        // "https://maps.google.com@evil.example/" is not a Google link.
        if ('@' in authority) return SharedLocation.Unreadable
        val host = authority.substringBefore(':').lowercase(Locale.ROOT)
        val path = rest.removePrefix(authority).substringBefore('?').substringBefore('#')
        val q = query(rest)
        return when {
            host in SHORT_HOSTS -> SharedLocation.ShortLink
            GOOGLE_HOST.matches(host) && (host.startsWith("maps.") || path == "/maps" || path.startsWith("/maps/")) -> google(path, q)
            host == "maps.apple.com" -> apple(q)
            host == "www.openstreetmap.org" || host == "openstreetmap.org" -> place(q["mlat"], q["mlon"])
            host == "osmand.net" || host == "www.osmand.net" -> target(q["pin"])
            host == "waze.com" || host == "www.waze.com" || host == "ul.waze.com" -> target(q["ll"] ?: q["to"]?.removePrefix("ll.") ?: q["q"])
            else -> SharedLocation.Unreadable
        }
    }

    // Reads only what the link spells out. Its @lat,lon is the map view, not the place, and its data block is Google's own.
    private fun google(path: String, q: Map<String, String>): SharedLocation {
        if (path.startsWith("/maps/dir/")) {
            val legs = path.removePrefix("/maps/dir/").split('/').map(::decode)
            val stops = legs.takeWhile { !it.startsWith("@") && !LINK_SETTING.matches(it) }.dropLastWhile { it.isBlank() }
            // The first leg is always the start, and an empty one means "from where I am".
            if (stops.size == 1) return SharedLocation.Unreadable
            if (stops.isNotEmpty()) return trip(stops.first(), stops.last(), stops.subList(1, stops.size - 1))
        }
        for (form in listOf("/maps/place/", "/maps/search/")) {
            // A pin without a name has its position in degrees here, which is not a name to search for.
            val written = decode(path.substringAfter(form, "").substringBefore('/')).takeIf { DEGREE !in it && !it.startsWith("@") && !LINK_SETTING.matches(it) }
            target(written).takeIf { it != SharedLocation.Unreadable }?.let { return it }
        }
        val end = q["destination"] ?: q["daddr"]
        if (end != null) {
            val via = q["waypoints"]?.split('|').orEmpty().map { it.removePrefix("via:") }
            return trip(q["origin"] ?: q["saddr"], end, via)
        }
        return target(q["q"]?.removePrefix("loc:") ?: q["query"] ?: q["ll"])
    }

    private fun apple(q: Map<String, String>): SharedLocation {
        val name = q["name"] ?: q["q"] ?: q["address"]
        val point = (q["coordinate"] ?: q["ll"])?.let(::pair)
        return when {
            q["daddr"] != null -> trip(q["saddr"], q.getValue("daddr"), emptyList())
            point != null -> SharedLocation.Place(SharedPoint(point, name?.takeIf { labelledPair(it) == null }?.let(::cleanName)))
            else -> target(name)
        }
    }

    private fun trip(start: String?, end: String, via: List<String>): SharedLocation = when (val destination = target(end)) {
        is SharedLocation.Place -> {
            val named = via.filter { it.isNotBlank() }
            val stops = named.mapNotNull(::labelledPair)
            destination.copy(start = start?.let(::labelledPair), stops = stops, skippedStops = named.size - stops.size)
        }
        else -> destination
    }

    private fun target(value: String?): SharedLocation {
        if (value.isNullOrBlank()) return SharedLocation.Unreadable
        labelledPair(value)?.let { return SharedLocation.Place(it) }
        return cleanName(value)?.let(SharedLocation::Named) ?: SharedLocation.Unreadable
    }

    private fun place(latitude: String?, longitude: String?): SharedLocation =
        point(latitude, longitude)?.let { SharedLocation.Place(SharedPoint(it)) } ?: SharedLocation.Unreadable

    private fun labelledPair(value: String): SharedPoint? {
        val match = LABELLED_PAIR.matchEntire(value) ?: return null
        return point(match.groupValues[1], match.groupValues[2])?.let { SharedPoint(it, cleanName(match.groupValues[3])) }
    }

    private fun pair(value: String): GeoPoint? =
        PAIR.matchEntire(value)?.let { point(it.groupValues[1], it.groupValues[2]) }

    // 0,0 is what apps send when they have no fix.
    private fun point(latitude: String?, longitude: String?): GeoPoint? {
        val lat = latitude?.toDoubleOrNull() ?: return null
        val lon = longitude?.toDoubleOrNull() ?: return null
        return GeoPoint(lat, lon).takeIf { lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0) }
    }

    private fun query(link: String): Map<String, String> {
        // A question mark after # belongs to the page, not to the place.
        return link.substringBefore('#').substringAfter('?', "").split('&')
            .map { it.substringBefore('=').lowercase(Locale.ROOT) to decode(it.substringAfter('=', "")) }
            .filter { (key, value) -> key.isNotEmpty() && value.isNotBlank() }
            .toMap()
    }

    private fun decode(value: String): String = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun nameIn(prose: String): String? = prose.lineSequence().firstNotNullOfOrNull(::cleanName)

    // Control and direction characters could make a label read as something else. Many Indian scripts are spelled with the two joiners, though.
    private fun cleanName(value: String): String? = value
        .filterNot { (it.category == CharCategory.FORMAT && it != '\u200C' && it != '\u200D') || (it.isISOControl() && !it.isWhitespace()) }
        .replace(WHITESPACE, " ")
        .trim()
        .take(MAX_NAME_CHARS)
        .takeIf { name -> name.any(Char::isLetterOrDigit) && name.lowercase(Locale.ROOT).trimEnd(':') !in PLACEHOLDER_NAMES }
}
