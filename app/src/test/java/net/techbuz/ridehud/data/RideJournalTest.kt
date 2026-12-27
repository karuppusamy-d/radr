package net.techbuz.ridehud.data

import net.techbuz.ridehud.data.ridelog.RideJournal
import net.techbuz.ridehud.data.ridelog.RideLogEntry
import net.techbuz.ridehud.core.protocol.RiderProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RideJournalTest {
    private fun ride(id: String, vararg tags: String) = RideLogEntry(id, 0L, 0L, 0, 0, RiderProfile.MOTORCYCLE, "x", tags = tags.toList())

    @Test
    fun limitsWhatOneRideCanHold() {
        assertEquals(RideJournal.MAX_TAGS, RideJournal.cleanTags(List(20) { "tag $it" }).size)
        assertEquals(RideJournal.MAX_TAG_CHARS, RideJournal.cleanTag("x".repeat(99)).length)
        assertEquals(RideJournal.MAX_NOTE_CHARS, RideJournal.cleanNote("x".repeat(9_999)).length)
    }

    @Test
    fun cuttingNeverLeavesHalfAnEmoji() {
        val tag = RideJournal.cleanTag("x".repeat(RideJournal.MAX_TAG_CHARS - 1) + "\uD83C\uDFCD")

        assertEquals("x".repeat(RideJournal.MAX_TAG_CHARS - 1), tag)
    }

    @Test
    fun theSameTagInAnotherCaseIsOneTagAndTheMostUsedComesFirst() {
        val rides = listOf(ride("a", "Rain", "Coast"), ride("b", "rain"), ride("c", "Alps"))

        assertEquals(listOf("Rain", "Alps", "Coast"), RideJournal.tagsOf(rides))
        assertTrue(RideJournal.sameTag("RAIN", "rain"))
    }
}
