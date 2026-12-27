package net.techbuz.ridehud.offline.valhalla.search

import java.text.Normalizer
import java.util.Locale

/** Text handling shared by the FTS5 query, category-keyword matching, and ranking, kept in step with tools/region-builder/ridehud_region_builder/places.py. */
internal object SearchText {

    private const val MAX_TOKENS = 6

    // Only combining marks used by Latin, Greek and Cyrillic, matching unicode61 remove_diacritics; Indic vowel signs stay.
    private val latinDiacritics = Regex("[\\u0300-\\u036f]")
    private val whitespace = Regex("\\s+")

    // Rider shorthand fallback when a query matches a category keyword missing from categories.keywords.
    private val fallbackCategoryKeywords: Map<String, Set<String>> = mapOf(
        "petrol" to setOf("fuel"),
        "gas" to setOf("fuel"),
        "diesel" to setOf("fuel"),
        "bunk" to setOf("fuel"),
        "fuel" to setOf("fuel"),
        "ev" to setOf("charging"),
        "charger" to setOf("charging"),
        "charging" to setOf("charging"),
        "mechanic" to setOf("vehicle_service"),
        "garage" to setOf("vehicle_service"),
        "repair" to setOf("vehicle_service"),
        "puncture" to setOf("vehicle_service"),
        "food" to setOf("food"),
        "coffee" to setOf("food"),
        "tea" to setOf("food"),
        "chai" to setOf("food"),
        "cafe" to setOf("food"),
        "restaurant" to setOf("food"),
        "lodge" to setOf("lodging"),
        "stay" to setOf("lodging"),
        "hotel" to setOf("lodging", "food"),
        "restroom" to setOf("toilets"),
        "toilet" to setOf("toilets"),
        "toilets" to setOf("toilets"),
        // German keywords (diacritics stripped to match normalize()).
        "tankstelle" to setOf("fuel"),
        "tanken" to setOf("fuel"),
        "benzin" to setOf("fuel"),
        "ladestation" to setOf("charging"),
        "werkstatt" to setOf("vehicle_service"),
        "krankenhaus" to setOf("health"),
        "apotheke" to setOf("health"),
        "polizei" to setOf("emergency"),
        "toilette" to setOf("toilets"),
        "wc" to setOf("toilets"),
        "geldautomat" to setOf("atm"),
        "bank" to setOf("bank"),
        "essen" to setOf("food"),
        "backerei" to setOf("food"),
        "unterkunft" to setOf("lodging"),
        "parkplatz" to setOf("parking"),
        "bahnhof" to setOf("transport"),
        "supermarkt" to setOf("shop"), // Shared by de and nl.
        // French keywords (diacritics stripped to match normalize()).
        "essence" to setOf("fuel"),
        "carburant" to setOf("fuel"),
        "recharge" to setOf("charging"),
        "hopital" to setOf("health"),
        "pharmacie" to setOf("health"),
        "police" to setOf("emergency"),
        "toilettes" to setOf("toilets"),
        "distributeur" to setOf("atm"),
        "banque" to setOf("bank"),
        "boulangerie" to setOf("food"),
        "hebergement" to setOf("lodging"),
        "parking" to setOf("parking"),
        "gare" to setOf("transport"),
        "supermarche" to setOf("shop"),
        // Spanish keywords (diacritics stripped to match normalize()).
        "gasolinera" to setOf("fuel"),
        "combustible" to setOf("fuel"),
        "cargador" to setOf("charging"),
        "taller" to setOf("vehicle_service"),
        "hospital" to setOf("health"),
        "farmacia" to setOf("health"), // Shared by es and it.
        "policia" to setOf("emergency"),
        "banos" to setOf("toilets"),
        "aseos" to setOf("toilets"),
        "cajero" to setOf("atm"),
        "banco" to setOf("bank"),
        "comida" to setOf("food"),
        "panaderia" to setOf("food"),
        "alojamiento" to setOf("lodging"),
        "aparcamiento" to setOf("parking"),
        "estacion" to setOf("transport"),
        "supermercado" to setOf("shop"),
        // Italian keywords (diacritics stripped to match normalize()).
        "benzinaio" to setOf("fuel"),
        "carburante" to setOf("fuel"),
        "ricarica" to setOf("charging"),
        "officina" to setOf("vehicle_service"),
        "ospedale" to setOf("health"),
        "polizia" to setOf("emergency"),
        "bagni" to setOf("toilets"),
        "bancomat" to setOf("atm"),
        "banca" to setOf("bank"),
        "cibo" to setOf("food"),
        "panificio" to setOf("food"),
        "alloggio" to setOf("lodging"),
        "parcheggio" to setOf("parking"),
        "stazione" to setOf("transport"),
        "supermercato" to setOf("shop"),
        // Dutch keywords (diacritics stripped to match normalize()).
        "tankstation" to setOf("fuel"),
        "brandstof" to setOf("fuel"),
        "laadpaal" to setOf("charging"),
        "ziekenhuis" to setOf("health"),
        "apotheek" to setOf("health"),
        "politie" to setOf("emergency"),
        "toiletten" to setOf("toilets"),
        "geldautomaat" to setOf("atm"),
        "eten" to setOf("food"),
        "bakkerij" to setOf("food"),
        "verblijf" to setOf("lodging"),
        "parkeerplaats" to setOf("parking"),
        "station" to setOf("transport"),
        // Japanese keywords.
        "\u30ac\u30bd\u30ea\u30f3\u30b9\u30bf\u30f3\u30c9" to setOf("fuel"),
        "\u5145\u96fb" to setOf("charging"),
        "\u4fee\u7406" to setOf("vehicle_service"),
        "\u75c5\u9662" to setOf("health"),
        "\u85ac\u5c40" to setOf("health"),
        "\u8b66\u5bdf" to setOf("emergency"),
        "\u30c8\u30a4\u30ec" to setOf("toilets"),
        "\u9280\u884c" to setOf("bank"),
        "\u98df\u4e8b" to setOf("food"),
        "\u30d1\u30f3\u5c4b" to setOf("food"),
        "\u5bbf\u6cca" to setOf("lodging"),
        "\u99d0\u8eca\u5834" to setOf("parking"),
        "\u99c5" to setOf("transport"),
        "\u30b9\u30fc\u30d1\u30fc" to setOf("shop"),
        // Korean keywords.
        "\uc8fc\uc720\uc18c" to setOf("fuel"),
        "\ucda9\uc804\uc18c" to setOf("charging"),
        "\uc815\ube44\uc18c" to setOf("vehicle_service"),
        "\ubcd1\uc6d0" to setOf("health"),
        "\uc57d\uad6d" to setOf("health"),
        "\uacbd\ucc30\uc11c" to setOf("emergency"),
        "\ud654\uc7a5\uc2e4" to setOf("toilets"),
        "\uc740\ud589" to setOf("bank"),
        "\uc74c\uc2dd\uc810" to setOf("food"),
        "\ube75\uc9d1" to setOf("food"),
        "\uc219\uc18c" to setOf("lodging"),
        "\uc8fc\ucc28\uc7a5" to setOf("parking"),
        "\uc5ed" to setOf("transport"),
        "\ub9c8\ud2b8" to setOf("shop"),
        // Tamil keywords.
        "\u0baa\u0bc6\u0b9f\u0bcd\u0bb0\u0bcb\u0bb2\u0bcd" to setOf("fuel"),
        "\u0b8e\u0bb0\u0bbf\u0baa\u0bca\u0bb0\u0bc1\u0bb3\u0bcd" to setOf("fuel"),
        "\u0b9a\u0bbe\u0bb0\u0bcd\u0b9c\u0bbf\u0b99\u0bcd" to setOf("charging"),
        "\u0baa\u0bb4\u0bc1\u0ba4\u0bc1\u0baa\u0bbe\u0bb0\u0bcd\u0baa\u0bcd\u0baa\u0bc1" to setOf("vehicle_service"),
        "\u0bae\u0bb0\u0bc1\u0ba4\u0bcd\u0ba4\u0bc1\u0bb5\u0bae\u0ba9\u0bc8" to setOf("health"),
        "\u0bae\u0bb0\u0bc1\u0ba8\u0bcd\u0ba4\u0b95\u0bae\u0bcd" to setOf("health"),
        "\u0b95\u0bbe\u0bb5\u0bb2\u0bcd" to setOf("emergency"),
        "\u0b95\u0bb4\u0bbf\u0bb5\u0bcd\u0baa\u0bb1\u0bc8" to setOf("toilets"),
        "\u0b8f\u0b9f\u0bbf\u0b8e\u0bae\u0bcd" to setOf("atm"),
        "\u0bb5\u0b99\u0bcd\u0b95\u0bbf" to setOf("bank"),
        "\u0b89\u0ba3\u0bb5\u0bc1" to setOf("food"),
        "\u0ba4\u0b99\u0bcd\u0b95\u0bc1\u0bae\u0bbf\u0b9f\u0bae\u0bcd" to setOf("lodging"),
        "\u0baa\u0bbe\u0bb0\u0bcd\u0b95\u0bcd\u0b95\u0bbf\u0b99\u0bcd" to setOf("parking"),
        "\u0ba8\u0bbf\u0bb2\u0bc8\u0baf\u0bae\u0bcd" to setOf("transport"),
        "\u0b9a\u0bc2\u0baa\u0bcd\u0baa\u0bb0\u0bcd\u0bae\u0bbe\u0bb0\u0bcd\u0b95\u0bcd\u0b95\u0bc6\u0b9f\u0bcd" to setOf("shop"),
        // Hindi keywords.
        "\u092a\u0947\u091f\u094d\u0930\u094b\u0932" to setOf("fuel"),
        "\u0908\u0902\u0927\u0928" to setOf("fuel"),
        "\u091a\u093e\u0930\u094d\u091c\u093f\u0902\u0917" to setOf("charging"),
        "\u092e\u0948\u0915\u0947\u0928\u093f\u0915" to setOf("vehicle_service"),
        "\u0905\u0938\u094d\u092a\u0924\u093e\u0932" to setOf("health"),
        "\u0926\u0935\u093e\u0916\u093e\u0928\u093e" to setOf("health"),
        "\u092a\u0941\u0932\u093f\u0938" to setOf("emergency"),
        "\u0936\u094c\u091a\u093e\u0932\u092f" to setOf("toilets"),
        "\u090f\u091f\u0940\u090f\u092e" to setOf("atm"),
        "\u092c\u0948\u0902\u0915" to setOf("bank"),
        "\u092d\u094b\u091c\u0928" to setOf("food"),
        "\u0916\u093e\u0928\u093e" to setOf("food"),
        "\u0920\u0939\u0930\u0928\u093e" to setOf("lodging"),
        "\u092a\u093e\u0930\u094d\u0915\u093f\u0902\u0917" to setOf("parking"),
        "\u0938\u094d\u091f\u0947\u0936\u0928" to setOf("transport"),
        "\u0938\u0941\u092a\u0930\u092e\u093e\u0930\u094d\u0915\u0947\u091f" to setOf("shop"),
    )

    fun nfcTrimmed(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFC).trim().replace(whitespace, " ")

    fun normalize(text: String): String {
        val stripped = Normalizer.normalize(text, Normalizer.Form.NFD).replace(latinDiacritics, "")
        return Normalizer.normalize(stripped, Normalizer.Form.NFC).lowercase(Locale.ROOT)
    }

    /** Tokens from NFC-normalized text as unicode61 with categories 'L* N* Co M*' sees them. */
    fun ftsTokens(text: String): List<String> = splitTokens(Normalizer.normalize(text, Normalizer.Form.NFC))

    /** Lowercase, Latin-diacritic-folded tokens for keyword lookup, whole-name matching, and deduplication. */
    fun tokens(text: String): List<String> = splitTokens(normalize(text))

    /** FTS5 MATCH expression over (name, name_en, alt_names): quoted prefix terms joined by spaces. Null when nothing searchable is left. */
    fun matchExpression(query: String): String? {
        val words = ftsTokens(query).take(MAX_TOKENS)
        if (words.isEmpty()) return null
        return words.joinToString(" ") { word ->
            "\"${word.replace("\"", "\"\"")}\"*"
        }
    }

    /** Categories matched by every token in [query] using the DB's categories.keywords merged with rider shorthand fallbacks. */
    fun matchingCategories(query: String, dbKeywords: Map<String, Set<String>>): Set<String> {
        val words = tokens(query)
        if (words.isEmpty()) return emptySet()
        var matched: Set<String>? = null
        for (word in words) {
            val forWord = buildSet {
                dbKeywords[word]?.let(::addAll)
                fallbackCategoryKeywords[word]?.let(::addAll)
            }
            if (forWord.isEmpty()) return emptySet()
            matched = if (matched == null) forWord else matched.intersect(forWord)
            if (matched.isEmpty()) return emptySet()
        }
        return matched.orEmpty()
    }

    private fun splitTokens(text: String): List<String> {
        val tokens = ArrayList<String>()
        val current = StringBuilder()
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            if (isTokenChar(codePoint)) {
                current.appendCodePoint(codePoint)
            } else if (current.isNotEmpty()) {
                tokens += current.toString()
                current.setLength(0)
            }
            index += Character.charCount(codePoint)
        }
        if (current.isNotEmpty()) tokens += current.toString()
        return tokens
    }

    private fun isTokenChar(codePoint: Int): Boolean {
        if (Character.isLetterOrDigit(codePoint)) return true
        return when (Character.getType(codePoint)) {
            Character.NON_SPACING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(),
            Character.PRIVATE_USE.toInt(),
            Character.LETTER_NUMBER.toInt(),
            Character.OTHER_NUMBER.toInt(),
            -> true
            else -> false
        }
    }
}
