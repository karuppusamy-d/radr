package net.techbuz.ridehud.ui.explore

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import net.techbuz.ridehud.data.map.catalog.BundledRegionCatalog
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.map.download.MapDownloadPrompt
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h780dp-xhdpi", application = android.app.Application::class)
class MapDownloadPromptCardTest {
    @get:Rule
    val compose = createComposeRule()

    private val regions = BundledRegionCatalog.downloadableRegions
    private val downloads = mutableListOf<List<RegionCatalogEntry>>()
    private var closed = 0

    private fun show(prompt: MapDownloadPrompt) = compose.setContent {
        MapDownloadPromptCard(prompt, false, MapPromptActions(onDownload = { downloads += it }, onClose = { closed++ }))
    }

    @Test
    fun oneTapDownloadsEveryRegionTheRouteNeeds() {
        show(MapDownloadPrompt.RouteOffer(regions.take(2)))
        compose.onNodeWithText("Part of your route has no offline map").assertIsDisplayed()
        compose.onNodeWithText("Still missing", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Download 2 regions").performClick()
        assertEquals(listOf(regions.take(2)), downloads)
        compose.onNodeWithContentDescription("Close").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun saysWhichRegionsTheFreePlanHasNoRoomFor() {
        show(MapDownloadPrompt.RouteOffer(regions.take(1), leftOut = regions.subList(1, 3)))
        compose.onNodeWithText("Still missing: Kerala and Karnataka.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Download Tamil Nadu").assertIsDisplayed()
    }

    @Test
    fun aFullPlanNamesTheRouteAndNotTheRidersArea() {
        show(MapDownloadPrompt.LimitReached(2, routeNeeds = regions.take(1)))
        compose.onNodeWithText("Part of your route has no offline map").assertIsDisplayed()
        compose.onNodeWithText("Still missing: Tamil Nadu.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Manage maps").assertIsDisplayed()
    }
}
