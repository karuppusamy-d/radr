package com.radr.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class ManeuverSideTest {
    @Test
    fun forksAndMergesTakeTheirSideFromTheModifierAndNeverGuessIt() {
        assertEquals(ManeuverType.SLIGHT_LEFT, ManeuverType.FORK.withSide(ManeuverModifier.SLIGHT_LEFT))
        assertEquals(ManeuverType.SLIGHT_RIGHT, ManeuverType.FORK.withSide(ManeuverModifier.RIGHT))
        assertEquals(ManeuverType.FORK, ManeuverType.FORK.withSide(ManeuverModifier.NONE))
        assertEquals(ManeuverType.SLIGHT_LEFT, ManeuverType.MERGE.withSide(ManeuverModifier.SLIGHT_LEFT))
        assertEquals(ManeuverType.MERGE, ManeuverType.MERGE.withSide(ManeuverModifier.STRAIGHT))
        assertEquals(ManeuverType.TURN_RIGHT, ManeuverType.TURN_RIGHT.withSide(ManeuverModifier.SLIGHT_LEFT))
    }
}
