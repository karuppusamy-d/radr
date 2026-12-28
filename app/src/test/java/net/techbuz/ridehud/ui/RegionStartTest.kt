package net.techbuz.ridehud.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import net.techbuz.ridehud.data.map.catalog.BundledRegionCatalog
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.map.catalog.RegionCatalogHttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class RegionStartTest {
    private val regions = BundledRegionCatalog.downloadableRegions.take(3)
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    private val starting = MutableStateFlow(emptyList<String>())

    @Test
    fun aRegionCountsAsStartingUntilItsLastRequestHasEnded() = runTest {
        val answers = List(2) { CompletableDeferred<Result<Unit>>() }
        val requests = answers.map { answer -> launch { startInOrder(regions.take(1), starting) { answer.await() } } }
        runCurrent()
        // The newer request took over, as when the rider taps twice on a weak signal.
        answers[0].completeExceptionally(CancellationException("superseded"))
        runCurrent()
        assertTrue(requests[0].isCompleted)
        assertEquals(listOf(regions[0].regionId), starting.value.distinct())
        answers[1].complete(Result.success(Unit))
        runCurrent()
        assertEquals(emptyList<String>(), starting.value)
    }

    @Test
    fun everyRegionCountsAsStartingWhileItWaitsForItsTurn() = runTest {
        val seen = mutableListOf<List<String>>()
        startInOrder(regions, starting) { seen += starting.value; Result.success(Unit) }
        val ids = regions.map { it.regionId }
        assertEquals(listOf(ids, ids.drop(1), ids.drop(2)), seen)
        assertEquals(emptyList<String>(), starting.value)
    }

    @Test
    fun aPickCountsOnlyForItsRouteAndUntilItsDownloadIsCancelled() {
        val picks = RouteRegionPicks()
        picks.add("north", listOf("in-karnataka"))
        picks.add("north", listOf("in-goa"))
        picks.add("south", listOf("in-kerala"))
        assertEquals(setOf("in-karnataka", "in-goa"), picks.on("north"))
        assertEquals(setOf("in-kerala"), picks.on("south"))
        assertEquals(emptySet<String>(), picks.on("east"))
        assertEquals(emptySet<String>(), picks.on(null))
        picks.drop("in-karnataka")
        assertEquals(setOf("in-goa"), picks.on("north"))
        assertEquals(setOf("in-kerala"), picks.on("south"))
    }

    @Test
    fun regionsStartOneAfterAnotherInOrderEvenWhenTheFirstAnswerIsSlow() = runTest {
        val log = mutableListOf<String>()
        val waits = listOf(300L, 200L, 100L)
        startInOrder(regions, starting) { entry ->
            log += "ask ${entry.regionId}"
            delay(waits[regions.indexOf(entry)])
            log += "queued ${entry.regionId}"
            Result.success(Unit)
        }
        assertEquals(regions.flatMap { listOf("ask ${it.regionId}", "queued ${it.regionId}") }, log)
    }

    @Test
    fun aRequestTakenOverByANewerOneDoesNotStopTheRest() = runTest {
        val results = startInOrder(regions, starting) { if (it == regions[0]) throw CancellationException("superseded") else Result.success(Unit) }
        assertEquals(regions.drop(1), results.map { it.first })
    }

    @Test
    fun oneMessageNamesEveryRegion() {
        fun message(results: List<Result<Unit>>, wifiOnly: Boolean = false) = startedMessage(context, regions.zip(results), wifiOnly)
        val ok = Result.success(Unit)
        val full = Result.failure<Unit>(IllegalStateException("No room"))
        assertEquals("Queued Tamil Nadu", message(listOf(ok)))
        assertEquals("Queued Tamil Nadu and Kerala (Wi-Fi only)", message(listOf(ok, ok), wifiOnly = true))
        assertEquals("Queued Tamil Nadu\nNo room", message(listOf(ok, full, full)))
        assertEquals("No room", message(listOf(full)))
        val gone = message(listOf(Result.failure(RegionCatalogHttpException(404, "gone"))))
        assertEquals(context.getString(net.techbuz.ridehud.R.string.vm_region_unavailable, "Tamil Nadu"), gone)
    }
}
