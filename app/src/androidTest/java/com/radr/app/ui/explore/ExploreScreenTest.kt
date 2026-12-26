package com.radr.app.ui.explore

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.radr.app.data.entitlement.DistributionChannel
import com.radr.app.data.entitlement.EntitlementState
import com.radr.app.data.entitlement.RadrTier
import com.radr.app.data.map.MapBounds
import com.radr.app.data.navigation.NearbyPlace
import com.radr.app.data.navigation.NearbyResult
import com.radr.app.data.navigation.ReplayNavigationEngine
import com.radr.app.data.settings.MapBaseStyle
import com.radr.app.data.settings.MapRenderSpec
import com.radr.app.data.settings.RadrSettings
import com.radr.app.data.settings.ThemeStudioState
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.RouteStop
import com.radr.app.domain.navigation.SearchResult
import com.radr.app.ui.EditorStop
import com.radr.app.ui.NearbyState
import com.radr.app.ui.RoutePlanState
import com.radr.app.ui.SearchState
import com.radr.app.ui.SelectedPlace
import com.radr.app.ui.components.SyncTone
import com.radr.app.ui.settings.AccountSummary
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.RiderProfile
import com.radr.core.protocol.SessionState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ExploreScreenTest {
    @get:Rule val compose = createComposeRule()

    private val route = ReplayNavigationEngine.sampleRoute(RiderProfile.MOTORCYCLE)
    private val plan = RoutePlanState(route.geometry.last(), "Beach", route = route, stops = listOf(RouteStop(route.geometry[1], "Tea")))

    @Test
    fun editingStopsClosesAnOpenPlaceFirst() {
        var place by mutableStateOf<SelectedPlace?>(SelectedPlace("Cafe", route.geometry[0]))
        compose.setContent { ExploreScreen(state(place), actions(onClosePlace = { place = null }), PaddingValues()) }
        compose.onNodeWithText("Add stop").assertIsDisplayed()

        compose.onNodeWithContentDescription("Edit stops").performClick()

        compose.onNodeWithText("Done").assertIsDisplayed()
        compose.onNodeWithText("Cafe").assertDoesNotExist()
    }

    @Test
    fun editingStopsClosesTheNearbySheetToo() {
        var nearby by mutableStateOf<NearbyState?>(NearbyState(NearbyPlace.FUEL, alongRoute = true, isSearching = false))
        compose.setContent { ExploreScreen(state(null).copy(nearby = nearby), actions(onCloseNearby = { nearby = null }), PaddingValues()) }
        compose.onNodeWithText("Fuel stations along your route").assertIsDisplayed()

        compose.onNodeWithContentDescription("Edit stops").performClick()

        compose.onNodeWithText("Done").assertIsDisplayed()
        compose.onNodeWithText("Fuel stations along your route").assertDoesNotExist()
    }

    @Test
    fun doneWaitsForAStopThatIsStillLookedUp() {
        var coming by mutableStateOf<EditorStop?>(null)
        var saved = emptyList<RouteStop>()
        val phone = StateRestorationTester(compose)
        phone.setContent { ExploreScreen(state(null).copy(editorStop = coming), actions(onEditorStopHandled = { coming = null }, onEdit = { saved = it }), PaddingValues()) }
        compose.onNodeWithContentDescription("Edit stops").performClick()
        compose.runOnIdle { coming = EditorStop.Finding("Cafe") }
        compose.onNodeWithText("Finding Cafe...").assertIsDisplayed()
        compose.onNodeWithText("Done").assertIsNotEnabled()
        compose.onNodeWithText("Add stop").assertIsNotEnabled()

        // As when the rider turns the phone.
        phone.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Finding Cafe...").assertIsDisplayed()

        compose.runOnIdle { coming = EditorStop.Found(RouteStop(route.geometry[0], "Cafe")) }
        compose.onNodeWithText("Done").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(setOf("Cafe", "Tea", "Beach"), saved.map { it.label }.toSet()) }
    }

    @Test
    fun aDiscardedEditorCallsTheLookupOff() {
        var coming by mutableStateOf<EditorStop?>(null)
        compose.setContent { ExploreScreen(state(null).copy(editorStop = coming), actions(onEditorStopHandled = { coming = null }), PaddingValues()) }
        compose.onNodeWithContentDescription("Edit stops").performClick()
        compose.runOnIdle { coming = EditorStop.Finding("Cafe") }
        compose.onNodeWithContentDescription("Discard changes").performClick()
        compose.runOnIdle { assertEquals(null, coming) }
    }

    @Test
    fun theTripCannotBeChangedWhileAStopIsLookedUp() {
        var place by mutableStateOf<SelectedPlace?>(SelectedPlace("Cafe", GeoPoint(13.2, 80.4)))
        val busy = plan.copy(route = null, isRouting = true, isAddingStop = true)
        compose.setContent { ExploreScreen(state(place).copy(plan = busy), actions(), PaddingValues()) }
        compose.onNodeWithContentDescription("Edit stops").assertIsNotEnabled()
        compose.onNodeWithText("Add stop").assertIsNotEnabled()
        compose.onNodeWithText("Go here instead").assertIsNotEnabled()

        compose.runOnIdle { place = SelectedPlace("Tea", route.geometry[1]) }
        compose.onNodeWithText("Remove stop").assertIsNotEnabled()

        compose.runOnIdle { place = null }
        compose.onNodeWithText("Add stop").assertIsNotEnabled()
        compose.onNodeWithText("This trip has all", substring = true).assertDoesNotExist()
    }

    @Test
    fun newNearbyResultsAreShownAfterTheCompassReturnedToTheRider() {
        val far = GeoPoint(13.2, 80.4)
        fun list(kind: NearbyPlace, at: GeoPoint) = NearbyState(kind, alongRoute = true, isSearching = false, results = listOf(NearbyResult(SearchResult("1", "$kind", "", at))))
        var nearby by mutableStateOf(list(NearbyPlace.FUEL, route.geometry[1]))
        var view: MapBounds? = null
        compose.setContent { ExploreScreen(riding(null).copy(nearby = nearby), actions(onViewport = { view = it }), PaddingValues()) }
        compose.onNodeWithText("Fuel stations along your route").assertIsDisplayed()
        compose.onNodeWithContentDescription("Turn the map to north").performClick()
        compose.waitForIdle()

        compose.runOnIdle { nearby = list(NearbyPlace.TOILETS, far) }

        compose.waitUntil("the new results", 10_000) { view.shows(far) }
    }

    @Test
    fun anotherPlaceIsShownAfterTheCompassReturnedToTheRider() {
        val far = GeoPoint(13.2, 80.4)
        var place by mutableStateOf(SelectedPlace("Cafe", route.geometry[1]))
        var view: MapBounds? = null
        compose.setContent { ExploreScreen(riding(place), actions(onViewport = { view = it }), PaddingValues()) }
        compose.onNodeWithText("Cafe").assertIsDisplayed()
        compose.onNodeWithContentDescription("Turn the map to north").performClick()
        compose.waitForIdle()

        compose.runOnIdle { place = SelectedPlace("Hill", far) }

        compose.waitUntil("the second place", 10_000) { view.shows(far) }
    }

    private fun MapBounds?.shows(point: GeoPoint) = this != null && point.latitude in south..north && point.longitude in west..east

    private fun riding(place: SelectedPlace?): ExploreUiState {
        val here = route.geometry[0]
        val tick = NavTickPayload(sessionId = "s", routeRevision = 1, sequenceNumber = 1, timestampMs = 1, state = SessionState.NAVIGATING, latitude = here.latitude, longitude = here.longitude)
        return state(place).copy(isNavigating = true, rideRoute = route, tick = tick)
    }

    private fun state(place: SelectedPlace?) = ExploreUiState(
        settings = RadrSettings(),
        spec = MapRenderSpec(ThemeStudioState().phoneActiveTokens, emptySet(), MapBaseStyle.OLED_STEALTH, camera3d = false),
        activePhoneThemeKey = "",
        entitlement = EntitlementState(RadrTier.FREE, DistributionChannel.PLAY, true),
        showProBadgeForStudio = false,
        regionFiles = null,
        plan = plan,
        place = place,
        isNavigating = false,
        rideRoute = null,
        tick = null,
        status = "",
        pins = emptyList(),
        account = AccountSummary(null, "", "", "", SyncTone.entries.first()),
        recoverable = null,
        isMotionLocked = false,
        search = SearchState(),
    )

    private fun actions(onClosePlace: () -> Unit = {}, onCloseNearby: () -> Unit = {}, onViewport: (MapBounds) -> Unit = {}, onEditorStopHandled: () -> Unit = {}, onEdit: (List<RouteStop>) -> Unit = {}) = ExploreActions(
        place = PlaceCommands({}, {}, {}, onClosePlace, {}, {}, {}, {}, {}, { _, _, _, _ -> }, {}, {}, onCloseNearby),
        trip = TripCommands({}, {}, {}, {}, {}, null, {}, {}, {}, onEditorStopHandled, {}, onEdit, {}),
        ride = RideCommands({}, {}, {}, {}, {}),
        share = ShareActions({}, {}, {}),
        layers = MapLayerActions({}, {}, {}, {}, {}, {}, {}),
        mapPrompt = MapPromptActions(),
        onOpenAccount = {},
        onMapViewport = { bounds, _ -> onViewport(bounds) },
        onOpenSavedPlaces = {},
        onSearchQuery = {},
        onSearchOnline = {},
        onSearchResult = {},
        onClearSearch = {},
        onPin = {},
        onSharedRequestHandled = {},
        onResumeRecovered = {},
        onDiscardRecovered = {},
    )
}
