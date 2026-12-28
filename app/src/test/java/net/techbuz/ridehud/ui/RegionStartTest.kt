package net.techbuz.ridehud.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import net.techbuz.ridehud.data.map.catalog.BundledRegionCatalog
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.map.catalog.RegionCatalogHttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class RegionStartTest {
    private val regions = BundledRegionCatalog.downloadableRegions.take(3)
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun regionsStartOneAfterAnotherInOrderEvenWhenTheFirstAnswerIsSlow() = runTest {
        val log = mutableListOf<String>()
        val waits = listOf(300L, 200L, 100L)
        startInOrder(regions) { entry ->
            log += "ask ${entry.regionId}"
            delay(waits[regions.indexOf(entry)])
            log += "queued ${entry.regionId}"
            Result.success(Unit)
        }
        assertEquals(regions.flatMap { listOf("ask ${it.regionId}", "queued ${it.regionId}") }, log)
    }

    @Test
    fun aRequestTakenOverByANewerOneDoesNotStopTheRest() = runTest {
        val results = startInOrder(regions) { if (it == regions[0]) throw CancellationException("superseded") else Result.success(Unit) }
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
