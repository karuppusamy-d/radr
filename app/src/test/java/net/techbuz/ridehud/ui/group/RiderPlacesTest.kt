package net.techbuz.ridehud.ui.group

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import net.techbuz.ridehud.data.group.GroupLive
import net.techbuz.ridehud.data.group.GroupRider
import net.techbuz.ridehud.data.group.LiveRider
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RideRole
import net.techbuz.ridehud.domain.group.NoGap
import net.techbuz.ridehud.domain.group.RiderGap
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.layout.GroupSamples
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Which rider gets a pin on the map, and what it says.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class RiderPlacesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val everything = checkNotNull(GroupSamples.everything.live)

    private fun pins(live: GroupLive?) = GroupSamples.live.pins(live, context)

    private fun pinOf(rider: LiveRider) = pins(everything.copy(riders = listOf(rider))).singleOrNull()?.let { Triple(it.mark, it.isOld, it.age) }

    @Test
    fun aPinSaysWhatThePhoneKnows() {
        assertEquals("live", Triple("A1", false, null), pinOf(GroupSamples.near[0]))
        assertEquals("off the route, where they are", Triple("A2", false, null), pinOf(GroupSamples.away))
        assertEquals("no update", Triple("R", true, "2 min"), pinOf(GroupSamples.quiet))
        assertEquals("after 45 seconds", Triple("R", true, "1 min"), pinOf(GroupSamples.quiet.copy(heardMinutesAgo = 0, placeMinutesAgo = 0)))
        val lost = checkNotNull(pinOf(GroupSamples.lost))
        assertEquals("lost contact, with the time", "R" to true, lost.first to lost.second)
        assertEquals(net.techbuz.ridehud.ui.RideHudFormat.clock(context, checkNotNull(GroupSamples.lost.placeAtMs)), lost.third)
        assertEquals("heard, without GPS", Triple("D", false, "3 min"), pinOf(GroupSamples.underARoof))
    }

    @Test
    fun whoIsNotRidingHasNoPin() {
        val marks = pins(everything).map { it.mark }
        // Not Elan, who has not started, Farah, who has arrived, or Meenakshi, who was not heard.
        assertEquals(listOf("A1", "M1", "J", "K", "R", "A2", "D"), marks)
        assertEquals("not this rider", false, "N" in marks)
        // Their last place may still be known.
        for (why in listOf(NoGap.NOT_STARTED, NoGap.ARRIVED)) assertEquals(null, pinOf(GroupSamples.near[0].copy(freshness = null, gap = RiderGap.None(why))))
        assertEquals("a rider who has left", listOf("A1", "M1", "K"), pins(everything.copy(riders = GroupSamples.near.filter { it.number != 3 })).map { it.mark })
        assertEquals("a ride without live positions, or no precise location", emptyList<Any>(), pins(null))
    }

    @Test
    fun aPinIsWhereItsRiderShouldBeByNow() {
        val rider = GroupSamples.near[0]
        val ahead = GeoPoint(12.5, 77.5)
        fun place(of: LiveRider) = pins(everything.copy(riders = listOf(of))).singleOrNull()?.point
        assertEquals(ahead, place(rider.copy(ahead = ahead)))
        assertEquals("nothing to guess", rider.place, place(rider.copy(ahead = null)))
        assertEquals("not riding", null, place(rider.copy(ahead = ahead, freshness = null)))
    }

    private fun riders(vararg names: String?) = names.mapIndexed { i, name -> GroupRider(i, name, RideRole.RIDER, RideMemberState.STARTED, isSelf = i == 0) }

    @Test
    fun ridersWithTheSameInitialAreToldApart() {
        val riders = riders("Nila", "Ravi", " rahul", "Asha", null, "\u0BB0\u0BB5\u0BBF", "\uD83D\uDE0A Joy")
        val marks = riders.marks()
        assertEquals(listOf("N", "R1", "R2", "A", "5", "\u0BB0", "\uD83D\uDE0A"), riders.map { marks[it.number] })
        val left = riders.map { if (it.number == 1) it.copy(state = RideMemberState.LEFT) else it }
        assertEquals("and stay the same when one leaves", "R2", left.marks()[2])
        assertEquals("in any order of the list", marks, riders.reversed().marks())
    }

    // Names have at most a mark of an initial and a number on the map.
    @Test
    fun noPinHasAName() {
        for (pin in pins(everything)) assertEquals(pin.mark, true, pin.mark.length <= 2)
    }
}
