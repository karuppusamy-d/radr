package com.radr.app.map

import com.radr.app.domain.navigation.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapTapTest {
    private val finger = GeoPoint(13.0, 80.0)

    private fun at(layer: String, metersNorth: Int, vararg properties: Pair<String, String>) =
        TapCandidate(layer, GeoPoint(13.0 + metersNorth / 111_000.0, 80.0), properties.toMap())

    @Test
    fun theRidersOwnMarkersWinAndThenTheClosestPlace() {
        val cafe = at("poi-names@1", 5, "name" to "Cafe", "kind" to "cafe")
        val pump = at("pois@ofm", 20, "name" to "Pump", "subclass" to "fuel", "class" to "fuel")
        val saved = at(RadrMapLayers.SAVED_PINS, 25)
        assertEquals("Cafe", pickTapped(listOf(pump, cafe), finger)?.name)
        assertEquals(TapSource.SAVED, pickTapped(listOf(pump, cafe, saved), finger)?.source)
        assertEquals(TapSource.TRIP, pickTapped(listOf(saved, at(RadrMapLayers.STOP_PINS, 30)), finger)?.source)
        assertEquals(TapSource.POI, pickTapped(listOf(at("labels-places@1", 1, "name" to "Adyar"), pump), finger)?.source)
    }

    @Test
    fun aPlaceWithoutANameStillOpensByItsType() {
        assertEquals("fuel", pickTapped(listOf(at("pois@1", 5, "kind" to "fuel")), finger)?.kind)
        assertNull(pickTapped(listOf(at("pois@1", 5)), finger))
        assertNull(pickTapped(listOf(at("roads-major@1", 0, "name" to "NH 45")), finger))
        assertNull(pickTapped(emptyList(), finger))
    }

    @Test
    fun theLocalNameIsKeptOnlyWhenItDiffers() {
        val both = pickTapped(listOf(at("pois@1", 5, "name" to "Kovil", "name:en" to "Temple", "kind" to "place_of_worship")), finger)!!
        assertEquals("Temple" to "Kovil", both.name to both.localName)
        val one = pickTapped(listOf(at("pois@1", 5, "name" to "Temple", "name:en" to "Temple")), finger)!!
        assertNull(one.localName)
    }

    @Test
    fun theCompassShowsOnlyWhenTheMapIsTurned() {
        listOf(0f, 0.5f, 359.6f, 360f, -0.4f).forEach { assertFalse("$it", isTurned(it)) }
        listOf(2f, 90f, 180f, 358f, -30f).forEach { assertTrue("$it", isTurned(it)) }
    }
}
