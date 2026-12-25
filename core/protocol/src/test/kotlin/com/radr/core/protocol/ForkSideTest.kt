package com.radr.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class ForkSideTest {
    @Test
    fun forksTakeTheirSideFromTheModifierAndNeverGuessIt() {
        assertEquals(ManeuverType.SLIGHT_LEFT, ManeuverType.FORK.withForkSide(ManeuverModifier.SLIGHT_LEFT))
        assertEquals(ManeuverType.SLIGHT_RIGHT, ManeuverType.FORK.withForkSide(ManeuverModifier.RIGHT))
        assertEquals(ManeuverType.FORK, ManeuverType.FORK.withForkSide(ManeuverModifier.NONE))
        assertEquals(ManeuverType.TURN_RIGHT, ManeuverType.TURN_RIGHT.withForkSide(ManeuverModifier.SLIGHT_LEFT))
    }
}
