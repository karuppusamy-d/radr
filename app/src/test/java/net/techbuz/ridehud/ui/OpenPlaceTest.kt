package net.techbuz.ridehud.ui

import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.SearchResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class OpenPlaceTest {
    private val point = GeoPoint(13.05, 80.25)
    private val online = SearchResult("1", "Cafe", "Cafe", null).toSelectedPlace()
    private val answer = CompletableDeferred<Result<GeoPoint>>()
    private var lookups = 0
    private val used = mutableListOf<SelectedPlace>()
    private val failures = mutableListOf<String>()

    private fun TestScope.place() = OpenPlace(this, { lookups += 1; answer.await() }) { result, _ -> failures += result.title }

    private fun TestScope.answer(result: Result<GeoPoint>) {
        answer.complete(result)
        runCurrent()
    }

    @Test
    fun aTappedActionRunsOnceThePositionIsKnown() = runTest {
        val place = place().apply { show(online) }
        repeat(2) { place.withPosition(use = used::add) }
        runCurrent()
        assertEquals(true, place.shown.value?.isLocating)
        answer(Result.success(point))
        assertEquals(listOf(point), used.map { it.point })
        assertEquals(1, lookups)
    }

    @Test
    fun closingAPlaceCallsOffWhatWasTappedOnIt() = runTest {
        val place = place().apply { show(online) }
        place.withPosition(use = used::add)
        runCurrent()
        place.close()
        answer(Result.success(point))
        assertEquals(emptyList<SelectedPlace>(), used)
        assertNull(place.shown.value)
    }

    @Test
    fun openingAnotherPlaceCallsItOffToo() = runTest {
        val place = place().apply { show(online) }
        place.withPosition(use = used::add)
        runCurrent()
        val other = SelectedPlace("Pump", point)
        place.show(other)
        answer(Result.failure(IOException()))
        assertEquals(emptyList<SelectedPlace>(), used)
        assertEquals(emptyList<String>(), failures)
        assertEquals(other, place.shown.value)
    }

    @Test
    fun aRiderWhoSetsOffStillGetsTheStopTheyAdded() = runTest {
        val place = place().apply { show(online) }
        place.withPosition(runsAfterHide = true, use = used::add)
        runCurrent()
        place.hide()
        place.close()
        assertNull(place.shown.value)
        answer(Result.success(point))
        assertEquals(listOf(point), used.map { it.point })
        assertNull(place.shown.value)
    }

    @Test
    fun aRiderWhoSetsOffGetsNothingElseTheyTapped() = runTest {
        val place = place().apply { show(online) }
        place.withPosition(use = used::add)
        runCurrent()
        place.hide()
        answer(Result.success(point))
        assertEquals(emptyList<SelectedPlace>(), used)
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun anOldLookupThatFailsLeavesTheNewOneRunning() = runTest {
        val answers = ArrayDeque(List(2) { CompletableDeferred<Result<GeoPoint>>() })
        val (first, second) = answers.toList()
        val place = OpenPlace(this, { answers.removeFirst().await() }) { result, _ -> failures += result.title }
        repeat(2) {
            place.show(online)
            place.withPosition(use = used::add)
            runCurrent()
        }
        first.complete(Result.failure(IOException()))
        runCurrent()
        assertEquals("its buttons still wait", true, place.shown.value?.isLocating)
        second.complete(Result.success(point))
        runCurrent()
        assertEquals(false, place.shown.value?.isLocating)
        assertEquals(listOf(point), used.map { it.point })
    }

    @Test
    fun aPlaceOpenedAgainKeepsTheAnswerWithoutRunningTheOldAction() = runTest {
        val place = place().apply { show(online) }
        place.withPosition(use = used::add)
        runCurrent()
        place.show(null)
        place.show(online)
        answer(Result.success(point))
        assertEquals(emptyList<SelectedPlace>(), used)
        assertEquals(point, place.shown.value?.point)
    }

    @Test
    fun aFailedLookupSaysSo() = runTest {
        val place = place().apply { show(online) }
        place.withPosition(use = used::add)
        answer(Result.failure(IOException()))
        assertEquals(listOf("Cafe"), failures)
        assertEquals(false, place.shown.value?.isLocating)
    }
}
