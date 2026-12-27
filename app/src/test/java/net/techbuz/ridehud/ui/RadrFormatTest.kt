package net.techbuz.ridehud.ui

import android.app.Application
import android.content.Context
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class RadrFormatTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun instructionNamesTheRoadAfterOnto() {
        assertEquals("Turn left onto Anna Salai", RadrFormat.instruction(context, ManeuverType.TURN_LEFT, ManeuverModifier.LEFT, "Anna Salai"))
    }

    @Test
    fun offlinePreviewLegsReadAsTowardsNotOntoTowards() {
        val text = RadrFormat.instruction(context, ManeuverType.TURN_RIGHT, ManeuverModifier.RIGHT, "Towards 13.0683, 80.2756")
        assertEquals("Turn right towards 13.0683, 80.2756", text)
    }

    @Test
    fun arrivalAndMissingRoadNames() {
        assertEquals("Arrive at Marina Beach", RadrFormat.instruction(context, ManeuverType.ARRIVE, ManeuverModifier.NONE, "Marina Beach"))
        assertEquals("Keep left", RadrFormat.instruction(context, ManeuverType.FORK, ManeuverModifier.SLIGHT_LEFT, "  "))
        assertEquals("Continue", RadrFormat.instruction(context, ManeuverType.UNKNOWN, ManeuverModifier.NONE, null))
    }

    @Test
    fun gentleTurnsForksAndRoundaboutsUsePlainWords() {
        assertEquals("Slight left", RadrFormat.instruction(context, ManeuverType.SLIGHT_LEFT, ManeuverModifier.SLIGHT_LEFT, null))
        assertEquals("Slight right onto Anna Salai", RadrFormat.instruction(context, ManeuverType.SLIGHT_RIGHT, ManeuverModifier.SLIGHT_RIGHT, "Anna Salai"))
        assertEquals("Keep right onto Anna Salai", RadrFormat.instruction(context, ManeuverType.FORK, ManeuverModifier.RIGHT, "Anna Salai"))
        assertEquals("Merge left", RadrFormat.instruction(context, ManeuverType.MERGE, ManeuverModifier.SLIGHT_LEFT, null))
        assertEquals("Merge", RadrFormat.instruction(context, ManeuverType.MERGE, ManeuverModifier.STRAIGHT, null))
        // Without a side, naming one would be a guess.
        assertEquals("Fork", RadrFormat.instruction(context, ManeuverType.FORK, ManeuverModifier.NONE, null))
        assertEquals("Enter roundabout", RadrFormat.instruction(context, ManeuverType.ROUNDABOUT, ManeuverModifier.RIGHT, "Anna Salai"))
        assertEquals("Start on Anna Salai", RadrFormat.instruction(context, ManeuverType.DEPART, ManeuverModifier.NONE, "Anna Salai"))
    }
}
