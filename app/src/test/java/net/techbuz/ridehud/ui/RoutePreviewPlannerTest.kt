package net.techbuz.ridehud.ui

import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.navigation.ReplayNavigationEngine
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.MAX_STOPS
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import net.techbuz.ridehud.domain.navigation.RouteAvoid
import net.techbuz.ridehud.domain.navigation.RouteStop
import net.techbuz.ridehud.domain.navigation.RoutingProvider
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.offline.valhalla.RideStyle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RoutePreviewPlannerTest {
    private val free = EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, true)
    private val access = MutableStateFlow(free)
    private val point = GeoPoint(13.0, 80.2)
    private val motorcycle = RiderProfile.MOTORCYCLE
    private val requests = mutableListOf<RideStyle>()
    private val origins = mutableListOf<GeoPoint>()
    private val requestedStops = mutableListOf<List<String>>()
    private val avoided = mutableListOf<RouteAvoid>()
    private var pausePaid: CompletableDeferred<Unit>? = null
    private var fallback = false
    private var fail = false
    private val routing = object : RoutingProvider {
        override suspend fun computeRoute(
            origin: GeoPoint,
            destination: GeoPoint,
            destinationLabel: String,
            profile: RiderProfile,
            originHeadingDegrees: Double?,
            rideStyle: RideStyle,
            stops: List<RouteStop>,
            avoid: RouteAvoid,
        ): Result<NavigationRoute> {
            requests += rideStyle
            origins += origin
            avoided += avoid
            requestedStops += stops.map { it.label }
            if (rideStyle == RideStyle.CURVY) pausePaid?.await()
            if (fail) return Result.failure(IllegalStateException("No map"))
            val applied = if (fallback) RideStyle.BALANCED else rideStyle
            return Result.success(ReplayNavigationEngine.sampleRoute(profile).copy(rideStyle = applied))
        }
    }

    @Test
    fun sharedStartIsKeptUntilTheRiderPlansFromHere() = runTest {
        val shared = SharedPoint(GeoPoint(12.9, 77.5), "Bengaluru")
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(GeoPoint(13.1, 80.3), "Beach", motorcycle, start = shared)
        runCurrent()
        planner.changeProfile(RiderProfile.BICYCLE)
        runCurrent()
        assertEquals(shared, planner.plan.value.start)
        planner.planFromHere()
        runCurrent()
        assertNull(planner.plan.value.start)
        assertEquals(listOf(shared.point, shared.point, point), origins)
    }

    @Test
    fun sharedStartSurvivesAReplanAtStart() = runTest {
        access.value = free.copy(tier = RideHudTier.PRO_LIFETIME)
        val shared = SharedPoint(GeoPoint(12.9, 77.5), "Bengaluru")
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(GeoPoint(13.1, 80.3), "Beach", motorcycle, RideStyle.SCENIC, shared)
        runCurrent()
        val route = planner.plan.value.route!!
        access.value = free
        assertTrue(planner.replanIfUnavailable(route) {})
        assertEquals(shared, planner.plan.value.start)
    }

    @Test
    fun reversingSwapsTheEndsAndPlansANewRoute() = runTest {
        access.value = free.copy(tier = RideHudTier.PRO_LIFETIME)
        val avoid = RouteAvoid(tolls = true)
        val beach = GeoPoint(13.1, 80.3)
        val stops = listOf(RouteStop(GeoPoint(13.02, 80.21), "Tea"), RouteStop(GeoPoint(13.05, 80.25), "Fuel"))
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(beach, "Beach", motorcycle, RideStyle.SCENIC, stops = stops, avoid = avoid)
        assertFalse("still finding the first route", planner.plan.value.canReverse)
        runCurrent()
        val before = planner.plan.value

        var reversed = 0
        planner.reverse("Starting point") { reversed += 1 }
        assertEquals("not before the new route is there", 0, reversed)
        runCurrent()

        val after = planner.plan.value
        assertEquals(1, reversed)
        assertEquals(point to "Starting point", after.destination to after.label)
        assertEquals(SharedPoint(beach, "Beach"), after.start)
        assertEquals(listOf("Fuel", "Tea"), after.stops.map { it.label })
        assertEquals(listOf(point, beach), origins)
        assertEquals(listOf(listOf("Tea", "Fuel"), listOf("Fuel", "Tea")), requestedStops)
        assertEquals(listOf(RideStyle.SCENIC, RideStyle.SCENIC), requests)
        assertEquals(listOf(avoid, avoid), avoided)

        planner.undo()
        assertEquals("undo needs no request", before, planner.plan.value)
        assertEquals(2, requests.size)
    }

    @Test
    fun reversingTwiceLeadsBackToTheSameTrip() = runTest {
        val gate = SharedPoint(GeoPoint(12.9, 77.5), "Gate")
        val beach = GeoPoint(13.1, 80.3)
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(beach, "Beach", motorcycle, start = gate)
        runCurrent()
        planner.reverse("Starting point")
        runCurrent()
        assertEquals("a named start keeps its name", "Gate", planner.plan.value.label)
        planner.reverse("Starting point")
        runCurrent()

        assertEquals(gate, planner.plan.value.start)
        assertEquals(beach to "Beach", planner.plan.value.destination to planner.plan.value.label)
    }

    @Test
    fun aTripWithoutAKnownStartIsNotReversed() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { null }
        planner.planRoute(GeoPoint(13.1, 80.3), "Beach", motorcycle)
        runCurrent()
        val before = planner.plan.value
        assertFalse(before.canReverse)

        planner.reverse("Starting point")
        runCurrent()
        assertEquals(before, planner.plan.value)
        assertEquals(emptyList<RideStyle>(), requests)
    }

    @Test
    fun aFailedReversalDoesNotCountAsAResult() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(GeoPoint(13.1, 80.3), "Beach", motorcycle)
        runCurrent()
        val before = planner.plan.value
        fail = true
        planner.reverse("Starting point") { throw AssertionError("no route was found") }
        runCurrent()
        assertNull(planner.plan.value.route)
        assertTrue(planner.canUndo)
        planner.undo()
        assertEquals(before, planner.plan.value)
    }

    @Test
    fun lockedPresetsLeavePreviewAloneAndLossOfAccessReplans() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(point, "Beach", motorcycle)
        runCurrent()
        for (channel in DistributionChannel.entries) {
            access.value = free.copy(channel = channel, billingAvailable = channel == DistributionChannel.PLAY)
            planner.changeStyle(RideStyle.CURVY)
            runCurrent()
        }
        assertEquals(listOf(RideStyle.BALANCED), requests)
        access.value = free.copy(tier = RideHudTier.PRO_LIFETIME)
        planner.changeStyle(RideStyle.CURVY)
        assertTrue(planner.plan.value.isRouting)
        assertNull(planner.plan.value.route)
        runCurrent()
        assertEquals(RideStyle.CURVY, planner.plan.value.route?.rideStyle)
        assertTrue(planner.plan.value.canStart(access.value))
        assertFalse(planner.plan.value.canStart(free))
        access.value = free
        runCurrent()
        assertEquals(RideStyle.BALANCED, planner.plan.value.route?.rideStyle)
        assertEquals("Beach", planner.plan.value.label)
        assertEquals(listOf(RideStyle.BALANCED, RideStyle.CURVY, RideStyle.BALANCED), requests)
    }

    @Test
    fun showsFallbackAndFailureWithoutStaleRoutesAndResetsOnBicycle() = runTest {
        access.value = free.copy(tier = RideHudTier.PRO_SUBSCRIPTION)
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        fallback = true
        planner.planRoute(point, null, motorcycle, RideStyle.SCENIC)
        runCurrent()
        assertTrue(planner.plan.value.usedFallback)
        assertTrue(planner.plan.value.canStart(access.value))
        assertEquals(RideStyle.SCENIC, planner.plan.value.requestedStyle)
        assertEquals(RideStyle.BALANCED, planner.plan.value.route?.rideStyle)
        fail = true
        planner.changeStyle(RideStyle.CURVY)
        runCurrent()
        assertNull(planner.plan.value.route)
        assertFalse(planner.plan.value.isRouting)
        assertFalse(planner.plan.value.canStart(access.value))
        assertTrue(planner.plan.value.error!!.contains("No map"))
        access.value = free.copy(tier = RideHudTier.PRO_LIFETIME)
        planner.changeStyle(RideStyle.SCENIC)
        runCurrent()
        assertTrue(planner.plan.value.error!!.contains("offline map coverage"))
        fail = false
        planner.planRoute(point, null, RiderProfile.BICYCLE, RideStyle.CURVY)
        runCurrent()
        assertFalse(planner.plan.value.usedFallback)
        assertEquals(RideStyle.BALANCED, requests.last())
        assertEquals(RiderProfile.BICYCLE, planner.plan.value.route?.riderProfile)
        planner.clear()
        assertEquals(RoutePlanState(), planner.plan.value)
    }

    @Test
    fun openingAnOnlineResultReplacesThePreviewUntilItIsLocated() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        suspend fun open(answer: CompletableDeferred<GeoPoint?>) {
            planner.planRoute(point, "Beach", motorcycle)
            runCurrent()
            planner.planRoute("Palace", motorcycle) { answer.await() }
            runCurrent()
            assertEquals("Palace", planner.plan.value.label)
            assertTrue(planner.plan.value.isLocating)
            assertFalse(planner.plan.value.canStart(access.value))
        }

        val palace = GeoPoint(12.3, 76.6)
        val found = CompletableDeferred<GeoPoint?>()
        open(found)
        planner.changeProfile(RiderProfile.BICYCLE)
        found.complete(palace)
        runCurrent()
        assertEquals(palace, planner.plan.value.destination)
        assertEquals(RiderProfile.BICYCLE, planner.plan.value.route?.riderProfile)

        val missing = CompletableDeferred<GeoPoint?>()
        open(missing)
        missing.complete(null)
        runCurrent()
        assertEquals(RoutePlanState(), planner.plan.value)

        // Starting a ride or closing the preview clears the plan, and a late answer must not bring it back.
        val late = CompletableDeferred<GeoPoint?>()
        open(late)
        planner.clear()
        late.complete(palace)
        runCurrent()
        assertEquals(RoutePlanState(), planner.plan.value)
    }

    @Test
    fun closingThePreviewCancelsTheRouteToAnInstalledPlace() = runTest(UnconfinedTestDispatcher()) {
        val origin = CompletableDeferred<GeoPoint?>()
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { origin.await() }
        planner.planRoute("Beach", motorcycle) { point }
        assertEquals(point, planner.plan.value.destination)
        planner.clear()
        origin.complete(point)
        assertEquals(RoutePlanState(), planner.plan.value)
        assertEquals(emptyList<RideStyle>(), requests)
    }

    @Test
    fun selectedSuccessfulOrLoadingStyleDoesNotSpendAnotherRequest() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(point, "Beach", motorcycle, RideStyle.FASTEST)
        runCurrent()
        planner.changeStyle(RideStyle.FASTEST)
        runCurrent()
        assertEquals(listOf(RideStyle.FASTEST), requests)
        planner.planRoute(GeoPoint(12.8, 80.1), "Park", motorcycle)
        runCurrent()
        assertEquals(RideStyle.BALANCED, planner.plan.value.requestedStyle)
        access.value = free.copy(tier = RideHudTier.PRO_SUBSCRIPTION)
        pausePaid = CompletableDeferred()
        planner.changeStyle(RideStyle.CURVY)
        runCurrent()
        planner.changeStyle(RideStyle.CURVY)
        runCurrent()
        assertEquals(1, requests.count { it == RideStyle.CURVY })
        pausePaid!!.complete(Unit)
        runCurrent()
        assertTrue(planner.plan.value.canStart(access.value))
    }

    @Test
    fun sameProfileRetriesFailedAndFallbackRequestsOnly() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        fail = true
        planner.planRoute(point, "Beach", motorcycle, RideStyle.FASTEST)
        runCurrent()
        fail = false
        fallback = true
        planner.changeProfile(motorcycle)
        runCurrent()
        assertTrue(planner.plan.value.usedFallback)
        fallback = false
        planner.changeProfile(motorcycle)
        runCurrent()
        assertEquals(RideStyle.FASTEST, planner.plan.value.route?.rideStyle)
        planner.changeProfile(motorcycle)
        runCurrent()
        assertEquals(List(3) { RideStyle.FASTEST }, requests)
        planner.changeProfile(RiderProfile.BICYCLE)
        runCurrent()
        assertEquals(RideStyle.BALANCED, requests.last())
    }

    @Test
    fun sameStyleRetriesBothFailureAndStandardFallback() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        fail = true
        planner.planRoute(point, "Beach", motorcycle, RideStyle.FASTEST)
        runCurrent()
        fail = false
        fallback = true
        planner.changeStyle(RideStyle.FASTEST)
        runCurrent()
        assertTrue(planner.plan.value.usedFallback)
        fallback = false
        planner.changeStyle(RideStyle.FASTEST)
        runCurrent()
        assertEquals(RideStyle.FASTEST, planner.plan.value.route?.rideStyle)
        assertEquals(List(3) { RideStyle.FASTEST }, requests)
    }

    @Test
    fun downgradeWhileRoutingCancelsPaidPreviewAndReplansBalanced() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        access.value = free.copy(tier = RideHudTier.PRO_SUBSCRIPTION)
        pausePaid = CompletableDeferred()
        planner.planRoute(point, "Beach", motorcycle, RideStyle.CURVY)
        runCurrent()
        assertTrue(planner.plan.value.isRouting)
        access.value = free
        runCurrent()
        pausePaid!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(RideStyle.CURVY, RideStyle.BALANCED), requests)
        assertEquals(RideStyle.BALANCED, planner.plan.value.route?.rideStyle)
        assertTrue(planner.plan.value.canStart(free))
    }

    @Test
    fun downgradedRecoveryClearsPromptAndPlansBalancedToSavedDestination() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        val saved = ReplayNavigationEngine.sampleRoute(motorcycle).copy(rideStyle = RideStyle.SCENIC)
        var prompt = true
        access.value = free.copy(tier = RideHudTier.PRO_LIFETIME)
        assertFalse(planner.replanIfUnavailable(saved) { prompt = false })
        assertTrue(prompt)
        access.value = free
        assertTrue(planner.replanIfUnavailable(saved) { prompt = false })
        runCurrent()
        assertFalse(prompt)
        assertEquals(saved.geometry.last(), planner.plan.value.destination)
        assertEquals(saved.destinationLabel, planner.plan.value.label)
        assertEquals(listOf(RideStyle.BALANCED), requests)
        assertTrue(planner.plan.value.canStart(free))
    }

    @Test
    fun canceledLocationFailureCannotReplaceANewerPreview() = runTest {
        var first = true
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) {
            if (first) {
                first = false
                runCatching {
                    delay(1000)
                    point
                }.getOrNull()
            } else point
        }
        planner.planRoute(point, "Old", motorcycle)
        runCurrent()
        planner.changeStyle(RideStyle.FASTEST)
        runCurrent()
        assertNull(planner.plan.value.error)
        assertEquals(RideStyle.FASTEST, planner.plan.value.route?.rideStyle)
        assertEquals(listOf(RideStyle.FASTEST), requests)
    }

    private fun north(steps: Int) = GeoPoint(13.0 + steps / 100.0, 80.2)

    @Test
    fun stopsAreVisitedInRidingOrderHoweverTheyWereAdded() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(north(90), "Hill", motorcycle, start = SharedPoint(north(0)))
        runCurrent()
        for ((steps, name) in listOf(60 to "Lunch", 20 to "Tea", 80 to "Fuel")) {
            planner.addStop(name) { north(steps) }
            runCurrent()
        }
        assertEquals(listOf("Tea", "Lunch", "Fuel"), requestedStops.last())
        planner.removeStop(1)
        runCurrent()
        assertEquals(listOf("Tea", "Fuel"), requestedStops.last())
        planner.changeStyle(RideStyle.FASTEST)
        runCurrent()
        planner.changeProfile(RiderProfile.BICYCLE)
        runCurrent()
        planner.planFromHere()
        runCurrent()
        assertEquals(List(3) { listOf("Tea", "Fuel") }, requestedStops.takeLast(3))
        assertEquals("Hill", planner.plan.value.label)
    }

    @Test
    fun aStopThatCannotBeFoundLeavesTheRouteAsItWas() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(point, "Hill", motorcycle)
        runCurrent()
        val before = planner.plan.value
        val answer = CompletableDeferred<GeoPoint?>()
        planner.addStop("Lost") { answer.await() }
        runCurrent()
        assertFalse(planner.plan.value.canStart(access.value))
        answer.complete(null)
        runCurrent()
        assertEquals(before, planner.plan.value)
        assertEquals(1, requests.size)
    }

    @Test
    fun changingTheVehicleOrStyleWhileAStopIsLookedUpKeepsTheStop() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(north(90), "Hill", motorcycle)
        runCurrent()
        fun lookUp(name: String): CompletableDeferred<GeoPoint?> {
            val answer = CompletableDeferred<GeoPoint?>()
            planner.addStop(name) { answer.await() }
            runCurrent()
            return answer
        }
        val tea = lookUp("Tea")
        planner.changeStyle(RideStyle.FASTEST)
        runCurrent()
        tea.complete(north(20))
        runCurrent()
        assertEquals(listOf("Tea") to RideStyle.FASTEST, requestedStops.last() to requests.last())
        val fuel = lookUp("Fuel")
        planner.changeProfile(RiderProfile.BICYCLE)
        runCurrent()
        fuel.complete(north(50))
        runCurrent()
        assertEquals(listOf("Tea", "Fuel"), requestedStops.last())
        assertEquals(RiderProfile.BICYCLE, planner.plan.value.route?.riderProfile)
        assertEquals(3, requests.size)
        val lost = lookUp("Lost")
        planner.changeProfile(motorcycle)
        lost.complete(null)
        runCurrent()
        assertEquals(listOf("Tea", "Fuel"), requestedStops.last())
        assertEquals(motorcycle, planner.plan.value.route?.riderProfile)
    }

    @Test
    fun changingWhatToAvoidWhileAStopIsLookedUpKeepsTheStop() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(north(90), "Hill", motorcycle)
        runCurrent()
        val tea = CompletableDeferred<GeoPoint?>()
        planner.addStop("Tea") { tea.await() }
        runCurrent()
        planner.changeAvoid(RouteAvoid(tolls = true))
        runCurrent()
        tea.complete(north(20))
        runCurrent()
        assertEquals(listOf("Tea") to RouteAvoid(tolls = true), requestedStops.last() to avoided.last())
        val lost = CompletableDeferred<GeoPoint?>()
        planner.addStop("Lost") { lost.await() }
        planner.changeAvoid(RouteAvoid())
        lost.complete(null)
        runCurrent()
        assertEquals(listOf("Tea") to RouteAvoid(), requestedStops.last() to avoided.last())
        assertEquals(3, requests.size)
    }

    @Test
    fun aFilesTripReplacesThePreviewAtOnceAndLeavesOutTheStartItIsAt() = runTest {
        var here: CompletableDeferred<GeoPoint?> = CompletableDeferred(point)
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { here.await() }
        planner.planRoute(north(10), "Old", motorcycle)
        runCurrent()
        here = CompletableDeferred()
        val stops = listOf(RouteStop(north(0), "Start"), RouteStop(north(20), "Tea"))
        planner.planRoute(north(90), "Hill", motorcycle, stops = stops, skipFirstStopIfNear = true)
        runCurrent()
        assertEquals("Hill", planner.plan.value.label)
        assertFalse(planner.plan.value.canStart(access.value))
        here.complete(north(0))
        runCurrent()
        assertEquals(listOf("Tea"), requestedStops.last())
        assertEquals(listOf("Tea"), planner.plan.value.stops.map { it.label })
        here = CompletableDeferred(north(5))
        planner.planRoute(north(90), "Hill", motorcycle, stops = stops, skipFirstStopIfNear = true)
        runCurrent()
        assertEquals(listOf("Start", "Tea"), requestedStops.last())
    }

    @Test
    fun onlyEightStopsFitAndAFailureSaysWhatTheTripNeeds() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        fail = true
        planner.planRoute(north(90), "Hill", motorcycle, stops = List(MAX_STOPS) { RouteStop(north(it), "Stop $it") })
        runCurrent()
        assertTrue(planner.plan.value.error!!.contains("more than 2 stops need downloaded maps"))
        planner.addStop("Ninth") { north(50) }
        runCurrent()
        assertEquals(1, requests.size)
    }

    @Test
    fun undoPutsTheOldTripBackWithoutAnotherRequest() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        val told = mutableListOf<String>()
        backgroundScope.launch { planner.tripChanges.collect(told::add) }
        planner.planRoute(north(90), "Hill", motorcycle)
        runCurrent()
        assertFalse(planner.canUndo)
        val before = planner.plan.value
        planner.addStop("Tea") { north(20) }
        runCurrent()
        assertEquals(listOf("Added as stop A, no extra time"), told)
        assertTrue(planner.canUndo)
        planner.undo()
        runCurrent()
        assertEquals(before, planner.plan.value)
        assertFalse(planner.canUndo)
        assertEquals(2, requests.size)
        planner.addStop("Tea") { north(20) }
        runCurrent()
        planner.changeStyle(RideStyle.FASTEST)
        runCurrent()
        assertFalse("a change of style is not a stop change", planner.canUndo)
    }

    @Test
    fun theTripCannotBeEditedWhileANewStopIsLookedUp() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(north(90), "Hill", motorcycle)
        runCurrent()
        for (found in listOf(north(20), null)) {
            val lookup = CompletableDeferred<GeoPoint?>()
            planner.addStop("Tea") { lookup.await() }
            runCurrent()
            assertTrue(planner.plan.value.isAddingStop)
            lookup.complete(found)
            runCurrent()
            assertFalse(planner.plan.value.isAddingStop)
        }
        assertEquals(listOf("Tea"), planner.plan.value.stops.map { it.label })
    }

    @Test
    fun aStopStillBeingLookedUpSurvivesOtherChangesToTheTrip() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(north(90), "Hill", motorcycle)
        runCurrent()
        planner.addStop("Fuel") { north(10) }
        runCurrent()
        assertTrue(planner.canUndo)
        val lookup = CompletableDeferred<GeoPoint?>()
        planner.addStop("Tea") { lookup.await() }
        runCurrent()
        assertFalse(planner.plan.value.canAddStop)
        assertFalse(planner.plan.value.isFull)

        planner.addStop("Lunch") { north(60) }
        planner.removeStop(0)
        planner.goInstead(north(95), "Lake")
        planner.planFromHere()
        planner.undo()
        runCurrent()
        lookup.complete(north(20))
        runCurrent()

        assertEquals(listOf("Fuel", "Tea"), planner.plan.value.stops.map { it.label })
        assertEquals("Hill", planner.plan.value.label)
        assertTrue(planner.plan.value.canAddStop)
    }

    @Test
    fun editingTheWholeTripCostsOneRequestAndNothingWhenUnchanged() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        val tea = RouteStop(north(20), "Tea")
        val lunch = RouteStop(north(60), "Lunch")
        val hill = RouteStop(north(90), "Hill")
        planner.planRoute(hill.point, hill.label, motorcycle, stops = listOf(tea, lunch))
        runCurrent()
        planner.editTrip(listOf(tea, lunch, hill))
        runCurrent()
        assertEquals(1, requests.size)
        planner.editTrip(listOf(hill, tea, lunch))
        runCurrent()
        assertEquals(2, requests.size)
        assertEquals(listOf("Hill", "Tea"), requestedStops.last())
        assertEquals(lunch.point to "Lunch", planner.plan.value.let { it.destination to it.label })
    }

    @Test
    fun goingSomewhereElseKeepsTheOtherStops() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        planner.planRoute(north(90), "Hill", motorcycle, stops = listOf(RouteStop(north(20), "Tea"), RouteStop(north(60), "Lunch")))
        runCurrent()
        planner.goInstead(north(60), "Lunch")
        runCurrent()
        assertEquals(listOf("Tea"), requestedStops.last())
        assertEquals("Lunch", planner.plan.value.label)
    }

    @Test
    fun roadsToAvoidAreSentWithEveryLaterRequest() = runTest {
        val always = RouteAvoid(tolls = true)
        val planner = RoutePreviewPlanner(backgroundScope, routing, access, { always }) { point }
        planner.planRoute(north(90), "Hill", motorcycle)
        runCurrent()
        val more = always.copy(ferries = true)
        planner.changeAvoid(more)
        runCurrent()
        planner.changeAvoid(more)
        runCurrent()
        planner.addStop("Tea") { north(20) }
        runCurrent()
        planner.changeStyle(RideStyle.FASTEST)
        runCurrent()
        planner.changeProfile(RiderProfile.BICYCLE)
        runCurrent()
        assertEquals(listOf(always, more, more, more, more), avoided)
    }

    @Test
    fun aRouteIsHandedBackOnceSoTheRideCanStart() = runTest {
        val planner = RoutePreviewPlanner(backgroundScope, routing, access) { point }
        val answers = mutableListOf<Result<NavigationRoute>>()
        planner.planRoute(north(90), "Hill", motorcycle, onResult = answers::add)
        planner.planRoute(north(80), "Lake", motorcycle, onResult = answers::add)
        runCurrent()
        assertEquals("the replaced request must not start a ride", 1, answers.size)
        planner.changeStyle(RideStyle.FASTEST)
        runCurrent()
        assertEquals(1, answers.size)
    }

    @Test
    fun addedTimeIsShownOnlyWhenBothRoutesAreKnown() {
        val before = 10_000
        val extra = RideHudFormat.previewMinutes(20_000, motorcycle) - RideHudFormat.previewMinutes(before, motorcycle)
        assertEquals("Added as stop B, +$extra min", addedStopMessage(1, before, 20_000, motorcycle))
        assertEquals("Added as stop A", addedStopMessage(0, null, 20_000, motorcycle))
    }
}
