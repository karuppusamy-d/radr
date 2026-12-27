package net.techbuz.ridehud.core.protocol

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

    @Test
    fun anArrivalIsAStopOnlyWhileTheTripGoesOnAfterIt() {
        assertEquals(true, arrivesAtStop(ManeuverType.ARRIVE, 200, 5_000))
        assertEquals(false, arrivesAtStop(ManeuverType.ARRIVE, 200, 201))
        assertEquals(false, arrivesAtStop(ManeuverType.TURN_LEFT, 200, 5_000))
        assertEquals(false, arrivesAtStop(ManeuverType.ARRIVE, null, 5_000))
        val tick = NavTickPayload(sessionId = "s", routeRevision = 1, sequenceNumber = 1, timestampMs = 1, state = SessionState.ARRIVED, maneuverType = ManeuverType.ARRIVE, distanceToManeuverMeters = 0, remainingDistanceMeters = 900)
        assertEquals(false, tick.arrivesAtStop)
        assertEquals(true, tick.copy(state = SessionState.NAVIGATING).arrivesAtStop)
    }
}
