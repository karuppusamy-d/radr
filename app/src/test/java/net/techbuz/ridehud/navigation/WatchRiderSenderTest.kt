package net.techbuz.ridehud.navigation

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.techbuz.ridehud.core.protocol.RidersPayload
import net.techbuz.ridehud.core.protocol.WatchRider
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.map.RiderPin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchRiderSenderTest {
    private val joel = RiderPin(3, GeoPoint(13.05801234, 80.25403123), "J", heading = 359.7)
    private val asha = RiderPin(4, GeoPoint(13.0, 80.0), "A", isOld = true, age = "2 min")
    private val riders = MutableStateFlow(listOf(joel, asha))
    private val sent = mutableListOf<RidersPayload>()
    private var look = RiderLook.ON_ROAD
    private var mayLocate = true
    private val sender = WatchRiderSender(riders, { look }, { mayLocate }) { sent += it }

    private fun test(block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) {
        backgroundScope.launch { sender.follow() }
        block()
    }

    private fun send(): RidersPayload? {
        val before = sent.size
        sender.send("s-1")
        return sent.drop(before).singleOrNull()
    }

    @Test
    fun `the watch gets the riders again with each tick, without names or ages`() = test {
        assertEquals(RidersPayload(sessionId = "s-1", sequenceNumber = 1, riders = listOf(WatchRider(3, 13.058012, 80.254031, "J"), WatchRider(4, 13.0, 80.0, "A", isOld = true))), send())
        assertEquals("they stand still, but are still known", 2L, send()?.sequenceNumber)
        riders.value = listOf(joel.copy(point = GeoPoint(13.06, 80.25)))
        assertEquals(listOf(13.06), send()?.riders?.map { it.latitude })
    }

    @Test
    fun `the look of the map counts at once`() = test {
        for ((chosen, expected) in mapOf(
            RiderLook.PIN to WatchRider(3, 13.058012, 80.254031, "J"),
            RiderLook.DIRECTION to WatchRider(3, 13.058012, 80.254031, "J", headingDeg = 0),
            RiderLook.COLORS to WatchRider(3, 13.058012, 80.254031, "J"),
            RiderLook.DOT to WatchRider(3, 13.058012, 80.254031),
        )) {
            look = chosen
            val payload = send()!!
            assertEquals(expected, payload.riders.first())
            assertEquals(chosen == RiderLook.COLORS, payload.inColors)
        }
    }

    @Test
    fun `nobody is told once and not again`() = test {
        riders.value = emptyList()
        assertEquals("nothing was shown before", null, send())
        riders.value = listOf(joel)
        send()
        riders.value = emptyList()
        assertEquals(emptyList<WatchRider>(), send()?.riders)
        assertEquals(null, send())
    }

    @Test
    fun `without precise location and after leaving the watch shows nobody`() = test {
        send()
        mayLocate = false
        assertEquals(emptyList<WatchRider>(), send()?.riders)
        mayLocate = true
        assertEquals(2, send()?.riders?.size)
        sender.stop("s-1")
        assertTrue(sent.last().riders.isEmpty())
        val before = sent.size
        riders.value = listOf(asha)
        sender.stop("s-1")
        assertEquals(null, send())
        assertEquals(before, sent.size)
    }
}
