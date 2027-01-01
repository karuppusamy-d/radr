package net.techbuz.ridehud.ui

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.SearchResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorStopLookupTest {
    private val point = GeoPoint(13.05, 80.25)
    private val answer = CompletableDeferred<GeoPoint?>()
    private val cafe = SearchResult("1", "Cafe", "Cafe", null)

    @Test
    fun aStopIsOnItsWayUntilItsPositionIsFound() = runTest {
        val lookup = EditorStopLookup(this) { answer.await() }
        lookup.find(cafe)
        assertEquals(EditorStop.Finding("Cafe"), lookup.stop.value)
        answer.complete(point)
        runCurrent()
        assertEquals(EditorStop.Found(RouteStop(point, "Cafe")), lookup.stop.value)
        lookup.clear()
        assertNull(lookup.stop.value)
    }

    @Test
    fun aFailedLookupFreesTheEditor() = runTest {
        val lookup = EditorStopLookup(this) { answer.await() }
        lookup.find(cafe)
        answer.complete(null)
        runCurrent()
        assertNull(lookup.stop.value)
    }

    @Test
    fun aClosedEditorGetsNoLateStop() = runTest {
        val lookup = EditorStopLookup(this) { answer.await() }
        lookup.find(cafe)
        runCurrent()
        lookup.clear()
        answer.complete(point)
        runCurrent()
        assertNull(lookup.stop.value)
    }
}
