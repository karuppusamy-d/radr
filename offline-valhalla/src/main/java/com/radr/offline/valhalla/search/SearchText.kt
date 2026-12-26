package com.radr.offline.valhalla.search

import java.text.Normalizer
import java.util.Locale

/** Text handling shared by the FTS5 query, category-keyword matching, and ranking, kept in step with tools/region-builder/radr_region_builder/places.py. */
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
        "supermarkt" to setOf("shop"),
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
