package net.techbuz.ridehud.data.map.search

import net.techbuz.ridehud.offline.valhalla.LatLon
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchException
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class InstalledPlacesSearchTest {

    private class FakeDatabase(var answer: Result<List<PlaceSearchResult>>) : PlacesDatabase {
        var closed = false
        override suspend fun search(query: String, focus: LatLon?, limit: Int) = answer
        override suspend fun nearest(focus: LatLon, category: String, kind: String, limit: Int) = answer
        override fun close() {
            closed = true
        }
    }

    private fun place(name: String, score: Double, lat: Double = 12.0, id: Long = 1, meters: Double? = null) = PlaceSearchResult(
        id = id, name = name, nameEn = null, category = "poi", kind = "fuel", location = LatLon(lat, 78.0), context = null,
        isGenericName = false, importance = 0.5, distanceMeters = meters, score = score,
    )

    private val north = File("north.sqlite")
    private val south = File("south.sqlite")

    @Test
    fun mergesRegionsByScoreAndDropsTheSharedBorderCopy() = runTest {
        val databases = mapOf(
            north to FakeDatabase(Result.success(listOf(place("Border Fuel", 0.9), place("North Fuel", 0.4, lat = 13.0)))),
            south to FakeDatabase(Result.success(listOf(place("border fuel", 0.9), place("South Fuel", 0.7, lat = 11.0)))),
        )
        val search = InstalledPlacesSearch({ listOf(north, south) }, databases::getValue)
        val results = search.search("fuel", null, 8).getOrThrow()
        assertEquals(listOf("Border Fuel", "South Fuel", "North Fuel"), results.map { it.name })
        assertEquals(results.size, results.map { it.id }.toSet().size)
        assertEquals(2, search.search("fuel", null, 2).getOrThrow().size)
    }

    @Test
    fun nearestLooksAcrossTheBorder() = runTest {
        val databases = mapOf(
            north to FakeDatabase(Result.success(listOf(place("Far", 0.9, lat = 13.0, meters = 9_000.0)))),
            south to FakeDatabase(Result.success(listOf(place("Near", 0.1, lat = 11.0, meters = 400.0)))),
        )
        val search = InstalledPlacesSearch({ listOf(north, south) }, databases::getValue)
        assertEquals(listOf("Near", "Far"), search.nearest(LatLon(12.0, 78.0), "health", "hospital", 5).getOrThrow().map { it.name })
        assertEquals("Near", search.nearest(LatLon(12.0, 78.0), "health", "hospital", 1).getOrThrow().single().name)
    }

    @Test
    fun namesakesInsideOneRegionStaySeparate() = runTest {
        val db = FakeDatabase(Result.success(listOf(place("Shell", 0.9), place("Shell", 0.8, id = 2))))
        val search = InstalledPlacesSearch({ listOf(north) }, { db })
        assertEquals(2, search.search("shell", null, 8).getOrThrow().size)
        assertEquals(2, search.nearest(LatLon(12.0, 78.0), "auto", "fuel", 5).getOrThrow().size)
    }

    @Test
    fun nearestKeepsSameBrandStationsOnEitherSideOfTheBorder() = runTest {
        val shared = place("Indian Oil", 0.9, meters = 100.0)
        val databases = mapOf(
            north to FakeDatabase(Result.success(listOf(shared))),
            // About 165 m further on, across the border.
            south to FakeDatabase(Result.success(listOf(shared, place("Indian Oil", 0.8, lat = 12.0015, id = 2, meters = 265.0)))),
        )
        val results = InstalledPlacesSearch({ listOf(north, south) }, databases::getValue).nearest(LatLon(12.0, 78.0), "auto", "fuel", 5)
        assertEquals(listOf(100.0, 265.0), results.getOrThrow().map { it.distanceMeters })
    }

    @Test
    fun aHighwayCrossingTheBorderIsListedOnce() = runTest {
        fun highway(score: Double, lat: Double) = place("Hosur Road", score, lat).copy(category = "street", kind = "trunk")
        val databases = mapOf(
            north to FakeDatabase(Result.success(listOf(highway(0.8, 12.8), place("Border Fuel", 0.6)))),
            // The same station, mapped 110 m away in the other region's copy.
            south to FakeDatabase(Result.success(listOf(highway(0.9, 12.7), place("Border Fuel", 0.5, lat = 12.001)))),
        )
        val results = InstalledPlacesSearch({ listOf(north, south) }, databases::getValue).search("hosur", null, 8).getOrThrow()
        assertEquals(listOf("Hosur Road", "Border Fuel"), results.map { it.name })
        assertEquals(12.7, results.first().location.latitude, 0.0)
    }

    @Test
    fun sameNamedRoadsInDifferentCitiesAreBothListed() = runTest {
        fun road(lat: Double) = place("MG Road", 0.8, lat).copy(category = "street", kind = "primary")
        val databases = mapOf(
            north to FakeDatabase(Result.success(listOf(road(12.97)))),
            south to FakeDatabase(Result.success(listOf(road(9.97)))),
        )
        assertEquals(2, InstalledPlacesSearch({ listOf(north, south) }, databases::getValue).search("mg road", null, 8).getOrThrow().size)
    }

    @Test
    fun oneDamagedRegionDoesNotHideTheOthers() = runTest {
        val databases = mapOf(
            north to FakeDatabase(Result.failure(IOException("corrupt"))),
            south to FakeDatabase(Result.success(listOf(place("South Fuel", 0.7)))),
        )
        val search = InstalledPlacesSearch({ listOf(north, south) }, databases::getValue)
        assertEquals("South Fuel", search.search("fuel", null, 8).getOrThrow().single().name)
        databases.getValue(south).answer = Result.failure(IOException("corrupt"))
        assertTrue(search.search("fuel", null, 8).isFailure)
    }

    @Test
    fun closesRemovedRegionsAndReportsWhenNoneIsInstalled() = runTest {
        val databases = mapOf(north to FakeDatabase(Result.success(emptyList())), south to FakeDatabase(Result.success(emptyList())))
        var files = listOf(north, south)
        val search = InstalledPlacesSearch({ files }, databases::getValue)
        search.search("fuel", null, 8)
        files = listOf(south)
        search.search("fuel", null, 8)
        assertTrue(databases.getValue(north).closed)
        assertTrue(!databases.getValue(south).closed)
        files = emptyList()
        assertTrue(search.search("fuel", null, 8).exceptionOrNull() is PlaceSearchException.NotInstalled)
    }
}
