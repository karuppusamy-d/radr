package com.radr.app.ui

import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Test

class RadrFormatTest {

    @Test
    fun instructionNamesTheRoadAfterOnto() {
        assertEquals("Turn left onto Anna Salai", RadrFormat.instruction(ManeuverType.TURN_LEFT, ManeuverModifier.LEFT, "Anna Salai"))
    }

    @Test
    fun offlinePreviewLegsReadAsTowardsNotOntoTowards() {
        val text = RadrFormat.instruction(ManeuverType.TURN_RIGHT, ManeuverModifier.RIGHT, "Towards 13.0683, 80.2756")
        assertEquals("Turn right towards 13.0683, 80.2756", text)
    }

    @Test
    fun arrivalAndMissingRoadNames() {
        assertEquals("Arrive at Marina Beach", RadrFormat.instruction(ManeuverType.ARRIVE, ManeuverModifier.NONE, "Marina Beach"))
        assertEquals("Keep left", RadrFormat.instruction(ManeuverType.FORK, ManeuverModifier.SLIGHT_LEFT, "  "))
        assertEquals("Continue", RadrFormat.instruction(ManeuverType.UNKNOWN, ManeuverModifier.NONE, null))
    }
}
