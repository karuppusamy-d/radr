package com.radr.app.ui.explore

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.radr.app.data.navigation.NearbyPlace
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.SearchResult
import com.radr.app.ui.SearchState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class NearbyChipsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun eachButtonShowsItsOwnResults() {
        var search by mutableStateOf(SearchState())
        var opened: SearchResult? = null
        compose.setContent {
            InlineSearchOverlay(
                search = search,
                isMotionLocked = false,
                pins = emptyList(),
                homePin = null,
                workPin = null,
                onDismiss = {},
                onQuery = {},
                onSearchOnline = {},
                onNearby = { place ->
                    val found = SearchResult("1", "Found ${place.label}", "0.4 km", GeoPoint(9.9, 78.1))
                    search = SearchState(nearby = place, results = if (place == NearbyPlace.TOILETS) emptyList() else listOf(found))
                },
                onResult = { opened = it },
                onPin = {},
                onSetHomeOrWorkHint = {},
            )
        }

        compose.onNodeWithText("Police").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithText("Nearest police stations").assertIsDisplayed()
        compose.onNodeWithText("Found Police").performClick()
        compose.runOnIdle { assertEquals("Found Police", opened?.title) }

        compose.onNodeWithText("Toilets").performScrollTo().performClick()
        compose.onNodeWithText("No toilets within 250 km in your installed maps.").assertIsDisplayed()
    }
}
