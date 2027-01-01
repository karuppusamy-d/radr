package net.techbuz.ridehud.ui.explore

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.gpx.GpxDocument
import net.techbuz.ridehud.data.gpx.GpxWaypoint
import net.techbuz.ridehud.data.map.MapBounds
import net.techbuz.ridehud.data.map.catalog.BundledRegionCatalog
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.map.download.MapDownloadPrompt
import net.techbuz.ridehud.data.navigation.NearbyPlace
import net.techbuz.ridehud.data.navigation.NearbyResult
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.settings.BatterySaverDelay
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.data.settings.ThemeStudioState
import net.techbuz.ridehud.data.share.SharedLocation
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.ui.EditorStop
import net.techbuz.ridehud.ui.IncomingGpxHandler
import net.techbuz.ridehud.ui.IncomingLocationActions
import net.techbuz.ridehud.ui.IncomingLocationHandler
import net.techbuz.ridehud.ui.NearbyState
import net.techbuz.ridehud.ui.RoutePlanState
import net.techbuz.ridehud.ui.SearchState
import net.techbuz.ridehud.ui.SelectedPlace
import net.techbuz.ridehud.ui.ShareChecks
import net.techbuz.ridehud.ui.components.SyncTone
import net.techbuz.ridehud.ui.incomingStep
import net.techbuz.ridehud.ui.settings.AccountSummary
import net.techbuz.ridehud.ui.studio.WatchPresence
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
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
        var cleared = 0
        compose.setContent { ExploreScreen(state(place), actions(onClosePlace = { place = null }).copy(onClearSearch = { cleared += 1 }), PaddingValues()) }
        compose.onNodeWithText("Add stop").assertIsDisplayed()

        compose.onNodeWithContentDescription("Edit stops").performClick()

        compose.onNodeWithText("Done").assertIsDisplayed()
        compose.onNodeWithText("Cafe").assertDoesNotExist()
        assertEquals("the next stop starts with an empty search", 1, cleared)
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
        compose.onNodeWithText("Finding Cafe\u2026").assertIsDisplayed()
        compose.onNodeWithText("Done").assertIsNotEnabled()
        compose.onNodeWithText("Add stop").assertIsNotEnabled()

        // As when the rider turns the phone.
        phone.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Finding Cafe\u2026").assertIsDisplayed()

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

    @Test
    fun lockedRideControlsShowPassengerCardAndUnlockWithoutRunningTheTappedAction() {
        var locked by mutableStateOf(true)
        var passenger by mutableStateOf(false)
        var promptTick by mutableStateOf(0)
        var unlockedCalls = mutableListOf<Boolean>()
        var searched = 0
        var expectedTimeoutMs = PASSENGER_CARD_TIMEOUT_MS
        compose.setContent {
            val context = LocalContext.current
            val a11y = LocalAccessibilityManager.current
            val touchExploration = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
            expectedTimeoutMs = passengerCardTimeoutMs(touchExploration) { base ->
                a11y?.calculateRecommendedTimeoutMillis(base, containsIcons = true, containsText = true, containsControls = true) ?: base
            }
            ExploreScreen(
                riding(null).copy(isMotionLocked = locked, isPassengerUnlocked = passenger, lockedPromptTick = promptTick),
                actions(
                    onPassengerUnlock = {
                        unlockedCalls += it
                        passenger = it
                        locked = !it
                    },
                    onSearchOverlayVisibilityChanged = { if (it) searched += 1 },
                ),
                PaddingValues(),
            )
        }

        // Tapping Search while locked shows the passenger card instead of opening Search.
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNodeWithText("Locked while riding").assertIsDisplayed()
        compose.onNodeWithText("I'm a passenger").assertIsDisplayed()
        assertEquals(0, searched)

        // Locked ride menu rows (Add stop, Share trip, Map layers) also show the card instead of opening.
        compose.onNodeWithContentDescription("Ride options").performClick()
        compose.onNodeWithText("Share trip").performClick()
        compose.onNodeWithText("GPX file").assertDoesNotExist()
        compose.onNodeWithText("Locked while riding").assertIsDisplayed()

        compose.onNodeWithContentDescription("Ride options").performClick()
        compose.onNodeWithText("Map layers").performClick()
        compose.onNodeWithText("Show on map").assertDoesNotExist()
        compose.onNodeWithText("Locked while riding").assertIsDisplayed()

        // Confirming passenger unlocks only; it does not open the previously tapped control.
        compose.onNodeWithText("I'm a passenger").performClick()
        compose.onNodeWithText("Locked while riding").assertDoesNotExist()
        assertEquals(listOf(true), unlockedCalls)
        assertEquals(0, searched)

        // Ride menu now offers a row to turn passenger mode back off.
        compose.onNodeWithContentDescription("Ride options").performClick()
        compose.onNodeWithText("Lock while riding").assertIsDisplayed().performClick()
        assertEquals(listOf(true, false), unlockedCalls)

        // A map place tap prompt (lockedPromptTick) shows the card and dismisses automatically.
        compose.runOnIdle { promptTick += 1 }
        compose.onNodeWithText("Locked while riding").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(expectedTimeoutMs + 100L)
        compose.onNodeWithText("Locked while riding").assertDoesNotExist()
    }

    @Test
    fun passengerCardNeverAppearsOverDimViewAndOpenSheetsCloseWhenLockEngages() {
        var locked by mutableStateOf(false)
        var dim by mutableStateOf(false)
        var promptTick by mutableStateOf(0)
        var place by mutableStateOf<SelectedPlace?>(null)
        var enterDimCount = 0
        val cafe = SelectedPlace("Cafe", route.geometry[1])
        compose.setContent {
            ExploreScreen(
                riding(place).copy(
                    settings = RideHudSettings(batterySaverDelay = BatterySaverDelay.SECONDS_15),
                    isMotionLocked = locked,
                    batterySaverActive = dim,
                    lockedPromptTick = promptTick,
                ),
                actions(
                    onEnterDim = { enterDimCount += 1 },
                    withLocated = { use -> place?.let(use) },
                ),
                PaddingValues(),
            )
        }

        // Open Search while unlocked, then lock -> Search closes.
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNodeWithContentDescription("Close search").assertExists()
        compose.runOnIdle { locked = true }
        compose.onNodeWithContentDescription("Close search").assertDoesNotExist()

        // Open Save dialog from an open place while unlocked, then lock -> Save closes.
        compose.runOnIdle {
            locked = false
            place = cafe
        }
        compose.onNodeWithContentDescription("Save place").performClick()
        compose.onNodeWithText("Save Place").assertExists()
        compose.runOnIdle {
            locked = true
            place = null
        }
        compose.onNodeWithText("Save Place").assertDoesNotExist()

        // Open Share trip while unlocked, then lock -> Share sheet closes.
        compose.runOnIdle { locked = false }
        compose.onNodeWithContentDescription("Ride options").performClick()
        compose.onNodeWithText("Share trip").performClick()
        compose.onNodeWithText("GPX file").assertExists()
        compose.runOnIdle { locked = true }
        compose.onNodeWithText("GPX file").assertDoesNotExist()

        // Open Map layers while unlocked, then lock -> Map layers closes.
        compose.runOnIdle { locked = false }
        compose.onNodeWithContentDescription("Ride options").performClick()
        compose.onNodeWithText("Map layers").performClick()
        compose.onNodeWithText("Show on map").assertExists()
        compose.runOnIdle { locked = true }
        compose.onNodeWithText("Show on map").assertDoesNotExist()

        // Auto-dim pauses while the passenger card is visible.
        compose.runOnIdle { promptTick += 1 }
        compose.onNodeWithText("Locked while riding").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(1_000L)
        compose.runOnIdle { assertEquals(0, enterDimCount) }

        // Card never appears over dim view.
        compose.runOnIdle {
            dim = true
            promptTick += 1
        }
        compose.onNodeWithText("Locked while riding").assertDoesNotExist()
    }

    @Test
    fun waitingShareAndGpxOpenImmediatelyWhenPassengerUnlocks() {
        var locked by mutableStateOf(true)
        val shared = SharedLocation.Place(SharedPoint(route.geometry[1], "Cafe"))
        val gpx = GpxDocument(name = "Hill Loop", waypoints = listOf(GpxWaypoint("Hill", route.geometry[1])), track = emptyList())
        var openedShared = 0
        var plannedGpx = 0
        compose.setContent {
            val checks = ShareChecks(locked = locked, ready = true, usesTrial = false)
            IncomingLocationHandler(
                shared = shared,
                step = incomingStep(shared, checks.locked, navigating = true, checks.ready, checks.usesTrial),
                actions = IncomingLocationActions(onOpen = { openedShared += 1 }, onSave = {}, onNotify = {}, onDone = {}),
            )
            IncomingGpxHandler(
                document = gpx,
                checks = checks,
                navigating = true,
                onPlan = { plannedGpx += 1 },
                onSave = {},
                onNotify = {},
                onDone = {},
            )
        }

        // While locked during a ride, neither dialog opens and nothing alters the ride.
        compose.onNodeWithText("Go there").assertDoesNotExist()
        compose.onNodeWithText("Plan route").assertDoesNotExist()
        assertEquals(0, openedShared)
        assertEquals(0, plannedGpx)

        // Confirming passenger (locked = false) surfaces the confirmation dialogs right away without auto-ending the ride.
        compose.runOnIdle { locked = false }
        compose.onNodeWithText("Go there").assertIsDisplayed()
        compose.onNodeWithText("Plan route").assertIsDisplayed()
        assertEquals(0, openedShared)
        assertEquals(0, plannedGpx)
    }

    @Test
    fun neverLockedRideControlsStillWorkWhileLocked() {
        var voice = 0
        var dim = 0
        var skipped = 0
        var ended = 0
        compose.setContent {
            ExploreScreen(
                riding(null).copy(isMotionLocked = true, nextStop = "Cafe"),
                actions(onVoice = { voice += 1 }, onEnterDim = { dim += 1 }, onSkipStop = { skipped += 1 }, onEnd = { ended += 1 }),
                PaddingValues(),
            )
        }

        compose.onNodeWithContentDescription("Turn the map to north").performClick()
        compose.onNodeWithContentDescription("Turn the map to face your direction").assertIsDisplayed()
        compose.onNodeWithContentDescription("Turn voice on").performClick()
        compose.onNodeWithContentDescription("Show the whole route").performClick()
        compose.onNodeWithContentDescription("Ride options").performClick()
        compose.onNodeWithText("Skip next stop").performClick()
        compose.onNodeWithContentDescription("Ride options").performClick()
        compose.onNodeWithText("Dim view").performClick()
        compose.onNodeWithContentDescription("End ride or skip a stop").performClick()
        compose.onNodeWithText("End ride").performClick()

        compose.runOnIdle {
            assertEquals(1, voice)
            assertEquals(1, dim)
            assertEquals(1, skipped)
            assertEquals(1, ended)
        }
    }

    @Test
    fun downloadPromptStaysHiddenWhileMovingInFreeRoam() {
        val offer = MapDownloadPrompt.Offer(BundledRegionCatalog.downloadableRegions.take(1))
        val movingTick = NavTickPayload(sessionId = "free", routeRevision = 1, sequenceNumber = 1, timestampMs = 1, state = SessionState.FREE_ROAM, speedKmh = 40)
        compose.setContent {
            ExploreScreen(
                state(null).copy(plan = RoutePlanState(), isFreeRoamActive = true, isMotionLocked = false, tick = movingTick, mapPrompt = offer),
                actions(),
                PaddingValues(),
            )
        }
        compose.onNodeWithText("Download", substring = true).assertDoesNotExist()
    }

    @Test
    fun theRouteMapCardOpensFromTheTripAndLeavesStartInReach() {
        val offer = MapDownloadPrompt.RouteOffer(BundledRegionCatalog.downloadableRegions.take(1))
        val downloads = mutableListOf<List<RegionCatalogEntry>>()
        compose.setContent {
            ExploreScreen(
                state(null).copy(plan = plan.copy(route = route), mapPrompt = offer, mapPromptRouteId = route.routeId),
                actions().copy(mapPrompt = MapPromptActions(onDownload = { downloads += it })),
                PaddingValues(),
            )
        }
        compose.onNodeWithText("Start").assertExists()
        compose.onNodeWithText("Part of your route has no offline map").performClick()
        compose.onNodeWithText("Start").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Start").assertExists()
        compose.onNodeWithText("Part of your route has no offline map").performClick()
        compose.onNodeWithText("Download Tamil Nadu").performClick()
        compose.onNodeWithText("Start").assertExists()
        compose.runOnIdle { assertEquals(listOf(offer.needed), downloads) }
    }

    @Test
    fun theRouteMapCardClosesForAnotherRouteAndForASharedPlace() {
        val offer = MapDownloadPrompt.RouteOffer(BundledRegionCatalog.downloadableRegions.take(1))
        val other = route.copy(routeId = "other")
        val planned = state(null).copy(plan = plan.copy(route = route), mapPrompt = offer, mapPromptRouteId = route.routeId)
        var screen by mutableStateOf(planned)
        compose.setContent { ExploreScreen(screen, actions(), PaddingValues()) }
        compose.onNodeWithText("Part of your route has no offline map").performClick()
        compose.onNodeWithText("Download Tamil Nadu").assertExists()

        // Undo changes the plan first and the answer later.
        compose.runOnIdle { screen = planned.copy(plan = plan.copy(route = other)) }
        compose.onNodeWithText("Part of your route has no offline map").assertDoesNotExist()
        compose.onNodeWithText("Start").assertExists()
        compose.runOnIdle { screen = planned.copy(plan = plan.copy(route = other), mapPromptRouteId = "other") }
        compose.onNodeWithText("Start").assertExists()

        compose.onNodeWithText("Part of your route has no offline map").performClick()
        compose.onNodeWithText("Start").assertDoesNotExist()
        compose.runOnIdle { screen = screen.copy(sharedRequest = SharedRequest.PLAN) }
        compose.onNodeWithText("Start").assertExists()
    }

    @Test
    fun northUpIsKeptWhenThePhoneIsTurnedButNotForTheNextRide() {
        var screen by mutableStateOf(riding(null))
        val phone = StateRestorationTester(compose)
        phone.setContent { ExploreScreen(screen, actions(), PaddingValues()) }
        compose.onNodeWithContentDescription("Turn the map to north").performClick()
        compose.onNodeWithContentDescription("Turn the map to face your direction").assertIsDisplayed()

        phone.emulateSavedInstanceStateRestore()
        compose.onNodeWithContentDescription("Turn the map to face your direction").assertIsDisplayed()

        compose.runOnIdle { screen = state(null) }
        compose.waitForIdle()
        compose.runOnIdle { screen = riding(null) }
        compose.onNodeWithContentDescription("Turn the map to north").assertIsDisplayed()
    }

    @Test
    fun routeOptionsPlanOnceWhenTheyClose() {
        val planned = mutableListOf<RouteAvoid>()
        var open by mutableStateOf(true)
        compose.setContent { if (open) RouteOptionsSheet(RouteAvoid(), RiderProfile.MOTORCYCLE, planned::add, onDismiss = { open = false }) }
        for (road in listOf("highways", "tolls", "ferries")) {
            compose.onNode(hasText("Avoid $road") and isToggleable()).assertIsOff().performClick().assertIsOn()
        }
        compose.runOnIdle { assertEquals(emptyList<RouteAvoid>(), planned) }
        Espresso.pressBack()
        compose.waitUntil("the sheet to close", 5_000) { !open }
        assertEquals(listOf(RouteAvoid(highways = true, tolls = true, ferries = true)), planned)
    }

    @Test
    fun theShareWindowStaysOpenWhenThePhoneIsTurned() {
        val phone = StateRestorationTester(compose)
        phone.setContent { ExploreScreen(riding(null), actions(), PaddingValues()) }
        compose.onNodeWithContentDescription("Ride options").performClick()
        compose.onNodeWithText("Share trip").performClick()
        compose.onNodeWithText("GPX file").assertExists()
        phone.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("GPX file").assertExists()
    }

    @Test
    fun aSheetInTheSidePanelDoesNotLieOverTheSearchBar() {
        var nearby by mutableStateOf<NearbyState?>(null)
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(800.dp, 380.dp))) {
                ExploreScreen(state(null).copy(plan = RoutePlanState(), nearby = nearby), actions(), PaddingValues())
            }
        }
        compose.onNodeWithText("Search", substring = true).assertExists()
        compose.runOnIdle { nearby = NearbyState(NearbyPlace.FUEL, alongRoute = false, isSearching = false) }
        compose.onNodeWithText("Fuel stations near you").assertIsDisplayed()
        compose.onNodeWithText("Search", substring = true).assertDoesNotExist()
    }

    private fun MapBounds?.shows(point: GeoPoint) = this != null && point.latitude in south..north && point.longitude in west..east

    private fun riding(place: SelectedPlace?): ExploreUiState {
        val here = route.geometry[0]
        val tick = NavTickPayload(sessionId = "s", routeRevision = 1, sequenceNumber = 1, timestampMs = 1, state = SessionState.NAVIGATING, latitude = here.latitude, longitude = here.longitude)
        return state(place).copy(isNavigating = true, rideRoute = route, tick = tick)
    }

    private fun state(place: SelectedPlace?) = ExploreUiState(
        settings = RideHudSettings(),
        spec = MapRenderSpec(ThemeStudioState().phoneActiveTokens, emptySet(), MapBaseStyle.OLED_STEALTH, camera3d = false),
        studio = ThemeStudioState(),
        watch = WatchPresence.NEVER,
        entitlement = EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, true),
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

    private fun actions(
        onClosePlace: () -> Unit = {},
        onCloseNearby: () -> Unit = {},
        onViewport: (MapBounds) -> Unit = {},
        onEditorStopHandled: () -> Unit = {},
        onEdit: (List<RouteStop>) -> Unit = {},
        onVoice: () -> Unit = {},
        onEnterDim: () -> Unit = {},
        onSkipStop: () -> Unit = {},
        onEnd: () -> Unit = {},
        onPassengerUnlock: (Boolean) -> Unit = {},
        onSearchOverlayVisibilityChanged: (Boolean) -> Unit = {},
        withLocated: ((SelectedPlace) -> Unit) -> Unit = {},
    ) = ExploreActions(
        place = PlaceCommands({}, {}, {}, onClosePlace, withLocated, {}, {}, {}, { _, _, _, _ -> }, {}, {}, onCloseNearby),
        trip = TripCommands({}, {}, {}, {}, {}, null, {}, {}, {}, onEditorStopHandled, {}, onEdit, {}),
        ride = RideCommands(onEnd, onSkipStop, onVoice, onEnterDim, {}, onPassengerUnlock),
        share = ShareActions({}, {}, {}),
        layers = MapLayerActions({ _, _ -> }, {}, {}, {}, {}, {}, {}),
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
        onSearchOverlayVisibilityChanged = onSearchOverlayVisibilityChanged,
    )
}
