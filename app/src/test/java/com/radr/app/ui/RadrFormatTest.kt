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

    @Test
    fun gentleTurnsForksAndRoundaboutsUsePlainWords() {
        assertEquals("Slight left", RadrFormat.instruction(ManeuverType.SLIGHT_LEFT, ManeuverModifier.SLIGHT_LEFT, null))
        assertEquals("Slight right onto Anna Salai", RadrFormat.instruction(ManeuverType.SLIGHT_RIGHT, ManeuverModifier.SLIGHT_RIGHT, "Anna Salai"))
        assertEquals("Keep right onto Anna Salai", RadrFormat.instruction(ManeuverType.FORK, ManeuverModifier.RIGHT, "Anna Salai"))
        assertEquals("Merge left", RadrFormat.instruction(ManeuverType.MERGE, ManeuverModifier.SLIGHT_LEFT, null))
        assertEquals("Merge", RadrFormat.instruction(ManeuverType.MERGE, ManeuverModifier.STRAIGHT, null))
        // Without a side, naming one would be a guess.
        assertEquals("Fork", RadrFormat.instruction(ManeuverType.FORK, ManeuverModifier.NONE, null))
        assertEquals("Enter roundabout", RadrFormat.instruction(ManeuverType.ROUNDABOUT, ManeuverModifier.RIGHT, "Anna Salai"))
        assertEquals("Start on Anna Salai", RadrFormat.instruction(ManeuverType.DEPART, ManeuverModifier.NONE, "Anna Salai"))
    }
}
