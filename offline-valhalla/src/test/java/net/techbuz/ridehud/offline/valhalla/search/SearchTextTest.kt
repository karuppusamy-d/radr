package net.techbuz.ridehud.offline.valhalla.search

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchTextTest {

    @Test
    fun matchesGermanAndFrenchCategoryKeywordsWithDiacriticFolding() {
        val emptyDb = emptyMap<String, Set<String>>()
        assertEquals(setOf("fuel"), SearchText.matchingCategories("tankstelle", emptyDb))
        assertEquals(setOf("health"), SearchText.matchingCategories("krankenhaus", emptyDb))
        assertEquals(setOf("emergency"), SearchText.matchingCategories("polizei", emptyDb))
        assertEquals(setOf("food"), SearchText.matchingCategories("b\u00e4ckerei", emptyDb))
        assertEquals(setOf("fuel"), SearchText.matchingCategories("essence", emptyDb))
        assertEquals(setOf("health"), SearchText.matchingCategories("pharmacie", emptyDb))
        assertEquals(setOf("health"), SearchText.matchingCategories("h\u00f4pital", emptyDb))
        assertEquals(setOf("toilets"), SearchText.matchingCategories("toilettes", emptyDb))
        assertEquals(setOf("atm"), SearchText.matchingCategories("distributeur", emptyDb))
    }

    @Test
    fun matchesWave2TamilAndHindiCategoryKeywords() {
        val emptyDb = emptyMap<String, Set<String>>()
        assertEquals(setOf("fuel"), SearchText.matchingCategories("gasolinera", emptyDb))
        assertEquals(setOf("toilets"), SearchText.matchingCategories("ba\u00f1os", emptyDb))
        assertEquals(setOf("transport"), SearchText.matchingCategories("estaci\u00f3n", emptyDb))
        assertEquals(setOf("food"), SearchText.matchingCategories("panader\u00eda", emptyDb))
        assertEquals(setOf("emergency"), SearchText.matchingCategories("polic\u00eda", emptyDb))
        assertEquals(setOf("fuel"), SearchText.matchingCategories("benzinaio", emptyDb))
        assertEquals(setOf("health"), SearchText.matchingCategories("farmacia", emptyDb))
        assertEquals(setOf("atm"), SearchText.matchingCategories("bancomat", emptyDb))
        assertEquals(setOf("fuel"), SearchText.matchingCategories("tankstation", emptyDb))
        assertEquals(setOf("health"), SearchText.matchingCategories("ziekenhuis", emptyDb))
        assertEquals(setOf("food"), SearchText.matchingCategories("bakkerij", emptyDb))
        assertEquals(setOf("fuel"), SearchText.matchingCategories("\u30ac\u30bd\u30ea\u30f3\u30b9\u30bf\u30f3\u30c9", emptyDb))
        assertEquals(setOf("transport"), SearchText.matchingCategories("\u99c5", emptyDb))
        assertEquals(setOf("fuel"), SearchText.matchingCategories("\uc8fc\uc720\uc18c", emptyDb))
        assertEquals(setOf("toilets"), SearchText.matchingCategories("\ud654\uc7a5\uc2e4", emptyDb))
        assertEquals(setOf("fuel"), SearchText.matchingCategories("\u0baa\u0bc6\u0b9f\u0bcd\u0bb0\u0bcb\u0bb2\u0bcd", emptyDb))
        assertEquals(setOf("health"), SearchText.matchingCategories("\u0bae\u0bb0\u0bc1\u0ba4\u0bcd\u0ba4\u0bc1\u0bb5\u0bae\u0ba9\u0bc8", emptyDb))
        assertEquals(setOf("fuel"), SearchText.matchingCategories("\u092a\u0947\u091f\u094d\u0930\u094b\u0932", emptyDb))
        assertEquals(setOf("health"), SearchText.matchingCategories("\u0905\u0938\u094d\u092a\u0924\u093e\u0932", emptyDb))
    }
}
