package net.techbuz.ridehud.ui

import net.techbuz.ridehud.data.map.InstalledRegion
import net.techbuz.ridehud.domain.navigation.GeoPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RouteMapCheckTest {
    private val north = listOf(GeoPoint(1.0, 0.0), GeoPoint(1.0, 4.0))
    private val south = listOf(GeoPoint(-1.0, 0.0), GeoPoint(-1.0, 4.0))

    @Test
    fun waitsForARouteAndForTheInstalledRegions() = runBlocking {
        val route = MutableStateFlow<List<GeoPoint>?>(null)
        val installed = MutableStateFlow<List<InstalledRegion>?>(null)
        val check = routeMapCheck(route, installed) { false }
        assertEquals(RouteMapCheck(shown = false), check.first())
        route.value = north
        assertEquals(RouteMapCheck(shown = true), check.first())
        installed.value = emptyList()
        assertEquals(1, withTimeout(5_000) { check.first { it.gaps != null } }.gaps?.gaps?.size)
    }

    @Test
    fun aNewRouteTakesDownTheOldAnswerBeforeItsOwnIsReady() = runBlocking {
        val route = MutableStateFlow<List<GeoPoint>?>(north)
        val answers = routeMapCheck(route, MutableStateFlow(emptyList())) { false }.produceIn(this)
        withTimeout(5_000) {
            while (answers.receive().gaps == null) Unit
            route.value = south
            assertEquals(RouteMapCheck(shown = true), answers.receive())
            route.value = null
            while (answers.receive().shown) Unit
        }
        answers.cancel()
    }

    @Test
    fun aNewRouteStopsTheCheckOfTheOldOne() = runBlocking {
        val route = MutableStateFlow<List<GeoPoint>?>(north)
        val started = CountDownLatch(1)
        val changed = CountDownLatch(1)
        val northChecks = AtomicInteger()
        val threads = Collections.synchronizedSet(HashSet<Thread>())
        val seen = Collections.synchronizedList(ArrayList<RouteMapCheck>())
        val done = launch(Dispatchers.Default) {
            routeMapCheck(route, MutableStateFlow(emptyList())) { point ->
                threads += Thread.currentThread()
                if (point.latitude > 0) {
                    northChecks.incrementAndGet()
                    started.countDown()
                    changed.await(5, TimeUnit.SECONDS)
                    // Gives the new route time to reach the flow, as a slow tile read would.
                    Thread.sleep(200)
                }
                false
            }.onEach { seen += it }.first { check -> check.gaps?.gaps?.any { gap -> gap.samples.all { it.latitude < 0 } } == true }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        route.value = south
        changed.countDown()
        withTimeout(10_000) { done.join() }
        assertTrue("${northChecks.get()} checks", northChecks.get() <= 2)
        assertNotEquals(setOf(Thread.currentThread()), threads)
        // Never an answer about the old route.
        seen.dropLast(1).forEach { assertNull(it.gaps) }
    }
}
