package net.techbuz.ridehud.core.protocol

import kotlin.math.roundToInt

// How far before a turn the screen gets the rider's attention, shared by the phone's dim view and the watch.
object TurnLead {
    // Once a turn is near, it stays near until the rider is this much farther away again.
    const val HYSTERESIS_METERS: Int = 50

    private const val MOTO_LEAD_SECONDS = 14.0
    private const val MOTO_MIN_LEAD_M = 180
    private const val MOTO_MAX_LEAD_M = 450
    private const val BIKE_LEAD_SECONDS = 12.0
    private const val BIKE_MIN_LEAD_M = 100
    private const val BIKE_MAX_LEAD_M = 220
    private const val ARRIVE_LEAD_M = 200

    fun meters(speedKmh: Int, profile: RiderProfile, maneuverType: ManeuverType): Int {
        if (maneuverType == ManeuverType.ARRIVE) return ARRIVE_LEAD_M
        val speedMps = speedKmh.coerceAtLeast(0) / 3.6
        return if (profile == RiderProfile.BICYCLE) {
            (speedMps * BIKE_LEAD_SECONDS).roundToInt().coerceIn(BIKE_MIN_LEAD_M, BIKE_MAX_LEAD_M)
        } else {
            (speedMps * MOTO_LEAD_SECONDS).roundToInt().coerceIn(MOTO_MIN_LEAD_M, MOTO_MAX_LEAD_M)
        }
    }
}
