package net.techbuz.ridehud.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class TurnLeadTest {

    @Test
    fun leadGrowsWithSpeedWithinEachRidersLimits() {
        assertEquals(180, TurnLead.meters(0, RiderProfile.MOTORCYCLE, ManeuverType.TURN_LEFT))
        assertEquals(210, TurnLead.meters(54, RiderProfile.MOTORCYCLE, ManeuverType.TURN_LEFT))
        assertEquals(450, TurnLead.meters(160, RiderProfile.MOTORCYCLE, ManeuverType.TURN_LEFT))
        assertEquals(100, TurnLead.meters(10, RiderProfile.BICYCLE, ManeuverType.TURN_LEFT))
        assertEquals(220, TurnLead.meters(90, RiderProfile.BICYCLE, ManeuverType.TURN_LEFT))
        assertEquals(200, TurnLead.meters(100, RiderProfile.MOTORCYCLE, ManeuverType.ARRIVE))
    }
}
