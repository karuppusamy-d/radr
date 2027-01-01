package net.techbuz.ridehud.sidecar

import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RidersPayload
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.core.protocol.SidecarPaths
import net.techbuz.ridehud.core.protocol.WatchRider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class WatchRidersMessageTest {
    @Test
    fun aMessageWithRidersReachesTheRadarAndABadOneTellsNoPlace() {
        val app = RuntimeEnvironment.getApplication()
        val store = WatchSidecarRuntime.store
        fun receive(data: ByteArray) = WatchSidecarRuntime.handleMessage(app, SidecarPaths.RIDERS, data)
        store.onNavTick(NavTickPayload(sessionId = "s-riders", routeRevision = 1, sequenceNumber = 1, timestampMs = 1, state = SessionState.NAVIGATING), fromLiveMessage = true)
        receive(SidecarJson.encodeToBytes(RidersPayload(sessionId = "s-riders", sequenceNumber = 1, riders = listOf(WatchRider(3, 13.0, 80.0, "J")))))
        assertEquals(listOf("J"), store.uiState.value.riders.map { it.mark })

        receive("""{"sid":"s-riders","seq":2,"r":[{"n":3,"lat":13.123,"lon":}]}""".toByteArray())
        val logged = ShadowLog.getLogs().filter { it.msg == "Invalid riders" }
        assertTrue(logged.isNotEmpty())
        assertFalse(logged.any { it.throwable != null })
        store.onNavTick(NavTickPayload(sessionId = "s-riders", routeRevision = 1, sequenceNumber = 2, timestampMs = 2, state = SessionState.IDLE), fromLiveMessage = true)
    }
}
