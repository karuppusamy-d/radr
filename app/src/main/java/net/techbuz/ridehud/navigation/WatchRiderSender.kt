package net.techbuz.ridehud.navigation

import kotlinx.coroutines.flow.Flow
import net.techbuz.ridehud.core.protocol.RidersPayload
import net.techbuz.ridehud.core.protocol.SidecarGeometry
import net.techbuz.ridehud.core.protocol.WatchRider
import net.techbuz.ridehud.data.settings.RiderLook
import net.techbuz.ridehud.map.RiderPin
import kotlin.math.roundToInt

// Shows the other riders on the watch while the directions of the group ride run. It has no rhythm of its own: [send] comes right after each tick, while the radio is awake anyway.
internal class WatchRiderSender(
    private val riders: Flow<List<RiderPin>>,
    private val look: () -> RiderLook,
    // Precise location. Who shares no place sees nobody.
    private val mayLocate: () -> Boolean,
    private val sendToWatch: (RidersPayload) -> Unit,
) {
    private var latest = emptyList<RiderPin>()
    private var sequenceNumber = 0L
    private var isShown = false
    private var isStopped = false

    suspend fun follow() = riders.collect { synchronized(this) { latest = it } }

    // The same riders go out again and again, because the watch takes them away when it hears nothing.
    @Synchronized
    fun send(sessionId: String) {
        if (isStopped) return
        tell(sessionId, if (mayLocate()) latest else emptyList())
    }

    // Nobody is sent after this has returned.
    @Synchronized
    fun stop(sessionId: String?) {
        if (isStopped) return
        isStopped = true
        latest = emptyList()
        sessionId?.let { tell(it, emptyList()) }
    }

    private fun tell(sessionId: String, pins: List<RiderPin>) {
        if (pins.isEmpty() && !isShown) return
        isShown = pins.isNotEmpty()
        val look = look()
        sequenceNumber += 1
        sendToWatch(RidersPayload(sessionId = sessionId, sequenceNumber = sequenceNumber, inColors = look == RiderLook.COLORS, riders = pins.map { it.onWatch(look) }))
    }

    // A small screen has no room beside the road, so a pin is a disc on the road there.
    private fun RiderPin.onWatch(look: RiderLook) = WatchRider(
        number = rider,
        latitude = SidecarGeometry.quantize(point.latitude),
        longitude = SidecarGeometry.quantize(point.longitude),
        mark = mark.takeIf { look != RiderLook.DOT },
        headingDeg = heading?.takeIf { look == RiderLook.DIRECTION }?.roundToInt()?.mod(360),
        isOld = isOld,
    )
}
