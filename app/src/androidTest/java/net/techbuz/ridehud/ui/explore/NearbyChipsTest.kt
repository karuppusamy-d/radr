package net.techbuz.ridehud.ui.explore

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import net.techbuz.ridehud.data.navigation.NearbyPlace
import net.techbuz.ridehud.data.navigation.NearbyResult
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.ui.NearbyState
import net.techbuz.ridehud.core.protocol.UnitSystem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class NearbyChipsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun eachButtonAsksForItsOwnKindWithoutARoute() {
        var asked: NearbyPlace? = null
        compose.setContent { NearbyChips(onSelect = { asked = it }) }
        compose.onNodeWithText("Toilets").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(NearbyPlace.TOILETS, asked) }
    }

    @Test
    fun theSheetListsResultsAndExplainsAnEmptyList() {
        val found = NearbyResult(SearchResult("1", "Found Police", "0.4 km", GeoPoint(9.9, 78.1)))
        var state by mutableStateOf(NearbyState(NearbyPlace.POLICE, alongRoute = false, isSearching = false, results = listOf(found)))
        var opened: NearbyResult? = null
        compose.setContent { NearbySheet(state, UnitSystem.METRIC, onOpen = { opened = it }, onClose = {}) }
        compose.onNodeWithText("Police stations near you").assertIsDisplayed()
        compose.onNodeWithText("Found Police").performClick()
        compose.runOnIdle {
            assertEquals(found, opened)
            state = NearbyState(NearbyPlace.TOILETS, alongRoute = false, isSearching = false)
        }
        compose.onNodeWithText("No toilets within", substring = true).assertIsDisplayed()
    }
}
