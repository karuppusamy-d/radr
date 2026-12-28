package net.techbuz.ridehud.ui

import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.data.map.InstalledRegion
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.NavigationRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RouteMapCheckTest {
    private val north = route("north", 1.0)
    private val south = route("south", -1.0)
    private val tamilNadu = InstalledRegion("tn", File("tn.pmtiles"), sizeBytes = 1, regionId = "in-tamil-nadu")

    private fun route(id: String, latitude: Double) =
        NavigationRoute(id, id, RiderProfile.MOTORCYCLE, 400_000, listOf(GeoPoint(latitude, 0.0), GeoPoint(latitude, 4.0)), emptyList())

    private suspend fun ReceiveChannel<RouteMapCheck>.next() = withTimeout(5_000) { receive() }

    private fun checking(route: MutableStateFlow<NavigationRoute?>, installed: MutableStateFlow<List<InstalledRegion>?>, body: suspend CoroutineScope.(ReceiveChannel<RouteMapCheck>) -> Unit) =
        runBlocking {
            val answers = routeMapCheck(route, installed) { installed.value.orEmpty().isNotEmpty() }.produceIn(this)
            body(answers)
            answers.cancel()
        }

    @Test
    fun waitsForARouteAndForTheInstalledRegions() {
        val route = MutableStateFlow<NavigationRoute?>(null)
        val installed = MutableStateFlow<List<InstalledRegion>?>(null)
        checking(route, installed) { answers ->
            assertEquals(RouteMapCheck(null), answers.next())
            route.value = north
            assertEquals(RouteMapCheck("north"), answers.next())
            installed.value = emptyList()
            val checked = answers.next()
            assertEquals("north", checked.routeId)
            assertEquals(1, checked.gaps?.gaps?.size)
        }
    }

    @Test
    fun aNewRouteTakesDownTheOldAnswerBeforeItsOwnIsReady() {
        val route = MutableStateFlow<NavigationRoute?>(north)
        checking(route, MutableStateFlow(emptyList())) { answers ->
            assertEquals(RouteMapCheck("north"), answers.next())
            assertNotNull(answers.next().gaps)
            route.value = south
            assertEquals(RouteMapCheck("south"), answers.next())
            assertEquals("south", answers.next().routeId)
            route.value = null
            assertEquals(RouteMapCheck(null), answers.next())
        }
    }

    @Test
    fun aNewRegionChecksTheSameRouteAgainWithoutAnEmptyAnswer() {
        val installed = MutableStateFlow<List<InstalledRegion>?>(emptyList())
        checking(MutableStateFlow(north), installed) { answers ->
            answers.next()
            val before = answers.next()
            assertEquals(emptySet<String>(), before.checkedIds)
            assertEquals(1, before.gaps?.gaps?.size)
            installed.value = listOf(tamilNadu)
            val after = answers.next()
            assertEquals(setOf("in-tamil-nadu"), after.checkedIds)
            assertEquals(0, after.gaps?.gaps?.size)
        }
    }

    @Test
    fun aNewRouteStopsTheCheckOfTheOldOne() = stopsTheRunningCheck { route, _ -> route.value = south }

    @Test
    fun aNewRegionStopsTheRunningCheck() = stopsTheRunningCheck { _, installed -> installed.value = listOf(tamilNadu) }

    private fun stopsTheRunningCheck(change: (MutableStateFlow<NavigationRoute?>, MutableStateFlow<List<InstalledRegion>?>) -> Unit) = runBlocking {
        val route = MutableStateFlow<NavigationRoute?>(north)
        val installed = MutableStateFlow<List<InstalledRegion>?>(emptyList())
        val started = CountDownLatch(1)
        val changed = CountDownLatch(1)
        val checksBefore = AtomicInteger()
        val seen = Collections.synchronizedList(ArrayList<RouteMapCheck>())
        val done = launch(Dispatchers.Default) {
            routeMapCheck(route, installed) {
                if (changed.count > 0 || checksBefore.get() == 0) {
                    checksBefore.incrementAndGet()
                    started.countDown()
                    changed.await(5, TimeUnit.SECONDS)
                    // Gives the change time to reach the flow, as a slow tile read would.
                    Thread.sleep(200)
                }
                false
            }.onEach { seen += it }.first { it.gaps != null }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        change(route, installed)
        changed.countDown()
        withTimeout(10_000) { done.join() }
        val answer = seen.last()
        assertEquals(route.value?.routeId, answer.routeId)
        assertEquals(installed.value.orEmpty().mapNotNull { it.regionId }.toSet(), answer.checkedIds)
        // Never an answer from the check that was stopped.
        seen.dropLast(1).forEach { assertNull(it.gaps) }
    }

    @Test
    fun readsTheMapsOnTheGivenThreadsAndNotOnTheReaders() {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "maps") }
        val threads = Collections.synchronizedSet(HashSet<String>())
        try {
            runBlocking {
                withTimeout(5_000) {
                    routeMapCheck(MutableStateFlow(north), MutableStateFlow(emptyList()), executor.asCoroutineDispatcher()) {
                        threads += Thread.currentThread().name.substringBefore(" @")
                        false
                    }.first { it.gaps != null }
                }
            }
            assertEquals(setOf("maps"), threads)
        } finally {
            executor.shutdown()
        }
    }
}
