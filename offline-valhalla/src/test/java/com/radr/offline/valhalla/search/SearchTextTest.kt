package com.radr.offline.valhalla.search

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
}
