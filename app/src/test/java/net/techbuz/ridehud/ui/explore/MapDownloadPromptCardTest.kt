package net.techbuz.ridehud.ui.explore

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import net.techbuz.ridehud.data.map.catalog.BundledRegionCatalog
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.map.download.MapDownloadPrompt
import net.techbuz.ridehud.data.map.download.RegionDownloadProgress
import net.techbuz.ridehud.data.map.download.RegionDownloadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    private val resumed = mutableListOf<String>()
    private var closed = 0

    private fun show(prompt: MapDownloadPrompt) = compose.setContent {
        MapDownloadPromptCard(prompt, false, MapPromptActions(onDownload = { downloads += it }, onResumeDownload = { resumed += it }, onClose = { closed++ }))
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
        show(MapDownloadPrompt.RouteOffer(regions.take(3), room = 1))
        compose.onNodeWithText("Still missing: Kerala and Karnataka.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Download Tamil Nadu").assertIsDisplayed()
    }

    @Test
    fun aRouteWithoutDoubtHasNothingToTick() {
        show(MapDownloadPrompt.RouteOffer(regions.take(2)))
        compose.onAllNodes(isToggleable()).assertCountEquals(0)
        compose.onNodeWithText("Tick every region", substring = true).assertDoesNotExist()
    }

    private fun row(name: String) = compose.onNode(isToggleable() and hasText(name))

    @Test
    fun theRiderTicksTheUnclearRegionsAndTheNeededOnesAreTicked() {
        show(MapDownloadPrompt.RouteOffer(regions.take(1), possible = regions.subList(1, 3)))
        compose.onNodeWithText("Tick every region your route runs through.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("This route needs more regions", substring = true).assertDoesNotExist()
        compose.onNodeWithText("has room for", substring = true).assertDoesNotExist()
        row("Tamil Nadu").assertIsOn()
        row("Kerala").assertIsOff()
        row("Karnataka").assertIsOff().performScrollTo().performClick().assertIsOn()
        compose.onNodeWithText("Download 2 regions").performClick()
        assertEquals(listOf(listOf(regions[0], regions[2])), downloads)
    }

    private fun loading(vararg statuses: RegionDownloadStatus) =
        statuses.mapIndexed { i, status -> RegionDownloadProgress(regions[i].regionId, regions[i].displayName, status) }

    @Test
    fun saysAboveTheChoiceWhichRegionsAreAlreadyLoading() {
        val loading = loading(RegionDownloadStatus.QUEUED, RegionDownloadStatus.PAUSED, RegionDownloadStatus.FAILED)
        show(MapDownloadPrompt.RouteOffer(emptyList(), possible = regions.subList(3, 5), loading = loading))
        val lines = listOf("Downloading Tamil Nadu", "Kerala download is paused", "Karnataka did not download")
        val firstRow = row(regions[3].displayName).fetchSemanticsNode().positionInRoot.y
        for (line in lines) assertTrue(line, compose.onNodeWithText(line).fetchSemanticsNode().positionInRoot.y < firstRow)

        // Only the two that wait for the rider can be resumed.
        compose.onAllNodesWithText("Resume").assertCountEquals(2)
        compose.onAllNodesWithText("Resume")[1].performScrollTo().performClick()
        compose.onAllNodesWithText("Resume")[0].performScrollTo().performClick()
        assertEquals(listOf(regions[2].regionId, regions[1].regionId), resumed)

        // A screen reader hears which region each button is for.
        compose.onNodeWithContentDescription("Resume, Kerala download is paused").assertExists()
        compose.onNodeWithContentDescription("Resume, Karnataka did not download").assertExists()

        // The rider can still tick another one.
        row(regions[3].displayName).performScrollTo().performClick()
        compose.onNodeWithText("Download ${regions[3].displayName}").performClick()
        assertEquals(listOf(listOf(regions[3])), downloads)
    }

    @Test
    fun saysWhatAWaitingOrFailedRegionNeeds() {
        val (queued, failed) = loading(RegionDownloadStatus.QUEUED, RegionDownloadStatus.FAILED)
        val loading = listOf(queued.copy(requiresWifi = true), failed.copy(errorMessage = "Not enough storage"))
        show(MapDownloadPrompt.RouteOffer(emptyList(), possible = regions.subList(3, 5), loading = loading))
        compose.onNodeWithText("Waiting for Wi-Fi. It starts by itself.").assertExists()
        compose.onNodeWithText("Not enough storage").assertExists()
    }

    @Test
    fun aResumedDownloadThatTakesRoomKeepsTheTicksThatStillFit() {
        var offer by mutableStateOf(MapDownloadPrompt.RouteOffer(emptyList(), possible = regions.take(3), room = 2))
        compose.setContent { MapDownloadPromptCard(offer, false, MapPromptActions()) }
        row("Karnataka").performScrollTo().performClick()
        offer = offer.copy(room = 1)
        row("Karnataka").assertIsOn()
        offer = offer.copy(room = 2)
        row("Tamil Nadu").performScrollTo().performClick()
        offer = offer.copy(room = 1)
        row("Karnataka").assertIsOn()
        row("Tamil Nadu").assertIsOff()
        compose.onNodeWithText("Download Karnataka").assertIsEnabled()
    }

    @Test
    fun moreRoomTakesMoreOfTheRegionsTheRouteNeeds() {
        var offer by mutableStateOf(MapDownloadPrompt.RouteOffer(regions.take(3), room = 1))
        compose.setContent { MapDownloadPromptCard(offer, false, MapPromptActions()) }
        compose.onNodeWithText("Download Tamil Nadu").assertExists()
        offer = offer.copy(room = 2)
        compose.onNodeWithText("Download 2 regions").assertExists()
    }

    @Test
    fun theButtonStaysOffUntilSomethingIsTicked() {
        show(MapDownloadPrompt.RouteOffer(emptyList(), possible = regions.take(3), room = 2))
        compose.onNodeWithText("Choose a region").assertIsNotEnabled()
        compose.onNodeWithText("Your free plan has room for 2 more regions.").assertIsDisplayed()
        compose.onNodeWithText("This route needs more regions", substring = true).assertDoesNotExist()
        row("Tamil Nadu").performScrollTo().performClick()
        compose.onNodeWithText("Download Tamil Nadu").assertIsEnabled()
        row("Karnataka").performScrollTo().performClick()
        // The plan is full, so only the ticked ones can change.
        row("Kerala").assertIsNotEnabled()
        row("Karnataka").performScrollTo().performClick()
        row("Tamil Nadu").performScrollTo().performClick()
        row("Kerala").assertIsEnabled()
        compose.onNodeWithText("Choose a region").assertIsNotEnabled().performClick()
        assertEquals(emptyList<List<RegionCatalogEntry>>(), downloads)
    }

    @Test
    fun saysWhenTheRouteNeedsMoreThanTheFreePlanTakes() {
        show(MapDownloadPrompt.RouteOffer(regions.take(1), possible = regions.subList(1, 3), room = 1))
        compose.onNodeWithText("This route needs more regions than your free plan has room for.").assertIsDisplayed()
        compose.onNodeWithText("Your free plan has room for 1 more region.").assertIsDisplayed()
        // The rider may still trade the ticked region for another one.
        row("Kerala").assertIsNotEnabled()
        row("Tamil Nadu").performScrollTo().performClick()
        row("Kerala").performScrollTo().performClick()
        compose.onNodeWithText("Download Kerala").performClick()
        assertEquals(listOf(listOf(regions[1])), downloads)
    }

    @Test
    fun aFullPlanNamesTheRouteAndNotTheRidersArea() {
        show(MapDownloadPrompt.LimitReached(2, aboutRoute = true, routeNeeds = regions.take(1)))
        compose.onNodeWithText("Part of your route has no offline map").assertIsDisplayed()
        compose.onNodeWithText("Still missing: Tamil Nadu.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Manage maps").assertIsDisplayed()
    }

    @Test
    fun aFullPlanDoesNotNameRegionsItIsNotSureOf() {
        show(MapDownloadPrompt.LimitReached(2, aboutRoute = true))
        compose.onNodeWithText("This route needs more regions than your free plan has room for.").assertIsDisplayed()
        compose.onNodeWithText("Still missing", substring = true).assertDoesNotExist()
    }

    @Test
    fun aFullPlanSaysOnlyThatItIsFullWhenADownloadMayBeEnough() {
        show(MapDownloadPrompt.LimitReached(2, aboutRoute = true, routeNeedsMore = false))
        compose.onNodeWithText("Part of your route has no offline map").assertIsDisplayed()
        compose.onNodeWithText("both of your free regions", substring = true).assertIsDisplayed()
        compose.onNodeWithText("This route needs more regions", substring = true).assertDoesNotExist()
    }

    @Test
    fun aLongListOfMissingRegionsScrollsAndKeepsTheButtonsOnTheScreen() {
        compose.setContent {
            Box(Modifier.height(320.dp)) {
                MapDownloadPromptCard(MapDownloadPrompt.LimitReached(2, aboutRoute = true, routeNeeds = regions.take(36)), false, MapPromptActions())
            }
        }
        compose.onNode(hasScrollAction()).assertExists()
        compose.onNodeWithText("Manage maps").assertIsDisplayed()
        compose.onNodeWithText("Not now").assertIsDisplayed()
    }
}
