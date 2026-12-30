package net.techbuz.ridehud.domain.group

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupRideRulesTest {
    @Test
    fun freshnessChangesRightAfterItsLimits() {
        fun at(ageMs: Long, isConnected: Boolean = true) = GroupRideRules.freshness(ageMs, isConnected)
        for (age in listOf(-60_000L, 0, 44_999, 45_000)) assertEquals("$age", Freshness.LIVE, at(age))
        for (age in listOf(45_001L, 179_999, 180_000)) assertEquals("$age", Freshness.NO_UPDATE, at(age))
        for (age in listOf(180_001L, 12 * 3_600_000)) {
            assertEquals("$age", Freshness.LOST_CONTACT, at(age))
            assertEquals("a phone without a connection cannot know", Freshness.NO_UPDATE, at(age, isConnected = false))
        }
        assertEquals("a position stays as young as it is", Freshness.LIVE, at(45_000, isConnected = false))
    }

    @Test
    fun distancesAreRoundedToWhatPhonesCanTell() {
        val rounded = mapOf(
            0.0 to 0, 24.0 to 0, 26.0 to 50, 274.0 to 250, 276.0 to 300, 974.0 to 950, 976.0 to 1_000, 1_049.0 to 1_000, 1_051.0 to 1_100, 12_340.0 to 12_300,
            -24.0 to 0, -274.0 to -250, -1_051.0 to -1_100,
        )
        for ((meters, expected) in rounded) assertEquals("$meters", expected, GroupRideRules.rounded(meters))
    }
}
