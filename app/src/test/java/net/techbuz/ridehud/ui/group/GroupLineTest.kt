package net.techbuz.ridehud.ui.group

import net.techbuz.ridehud.data.group.GroupLive
import net.techbuz.ridehud.data.group.GroupRegroup
import net.techbuz.ridehud.data.group.RideLink
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RidePhase
import net.techbuz.ridehud.layout.GroupSamples
import net.techbuz.ridehud.navigation.LinePlace
import androidx.compose.ui.test.junit4.v2.createComposeRule
import net.techbuz.ridehud.core.protocol.UnitSystem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class GroupLineTest {
    @get:Rule
    val compose = createComposeRule()

    private val cafe = GroupSamples.cafeStop
    private val fuel = GroupSamples.fuel
    private val ride = GroupSamples.waiting.copy(regroup = GroupRegroup(listOf(cafe, fuel), everyoneAt = null))

    private fun placeBefore(meters: Int) = LinePlace(cafe.alongMeters - meters, isOnLine = true)

    private fun texts(vararg lines: GroupLine): List<String> {
        var texts = emptyList<String>()
        compose.setContent { texts = lines.map { it.text(UnitSystem.METRIC).replace('\u00A0', ' ') } }
        compose.waitForIdle()
        return texts
    }

    @Test
    fun `it speaks to the rider within 2 km, and of everyone further away`() = assertEquals(
        listOf("Everyone regroups at Hill Cafe, 4.0 km", "Regroup at Hill Cafe, 2.0 km", "Regroup at Hill Cafe", "Regroup at Hill Cafe", "Regroup at Hill Cafe"),
        texts(ride.line(placeBefore(4_000)), ride.line(placeBefore(2_000)), ride.line(placeBefore(20)), ride.line(placeBefore(-20)), ride.line(null)),
    )

    @Test
    fun `whoever has checked in or ridden past hears of the next stop`() {
        assertEquals(fuel.place, (ride.line(placeBefore(-100)) as GroupLine.Regroup).place)
        val checkedIn = ride.copy(regroup = ride.regroup?.copy(checkedIn = mapOf(2 to null)))
        assertEquals(fuel.place, (checkedIn.line(placeBefore(0)) as GroupLine.Regroup).place)
        val otherOnly = ride.copy(regroup = ride.regroup?.copy(checkedIn = mapOf(0 to null)))
        assertEquals(cafe.place, (otherOnly.line(placeBefore(0)) as GroupLine.Regroup).place)
    }

    // Live positions

    private fun live(staleMinutes: Int? = null, isAllTogether: Boolean = false, riding: Int = 6) =
        GroupLive(isConnected = staleMinutes == null, riders = emptyList(), order = emptyList(), together = riding, riding = riding, isAllTogether = isAllTogether, staleMinutes = staleMinutes)

    @Test
    fun `without a signal it says first of all how old everything is`() {
        val stop = placeBefore(500)
        assertEquals(GroupLine.Old(4, isTrying = true), ride.copy(link = RideLink.WAITING).line(stop, live(staleMinutes = 4)))
        // There the phone does not go on by itself, and it is not the signal.
        for (link in listOf(RideLink.SIGN_IN_AGAIN, RideLink.OTHER_PHONE, RideLink.SWITCHED_OFF)) assertEquals("$link", GroupLine.Old(4, isTrying = false), ride.copy(link = link).line(stop, live(staleMinutes = 4)))
        assertEquals(
            listOf("No signal. Riders as of 4 min ago", "No signal. Riders as of 1 hr 10 min ago", "Not connected. Riders as of 4 min ago"),
            texts(GroupLine.Old(4, isTrying = true), GroupLine.Old(70, isTrying = true), GroupLine.Old(4, isTrying = false)),
        )
    }

    @Test
    fun `it says that all are together only when that is true, and after a stop that is close`() {
        val together = live(isAllTogether = true)
        assertEquals(cafe.place, (ride.line(placeBefore(2_000), together) as GroupLine.Regroup).place)
        assertEquals(cafe.place, (ride.line(null, together) as GroupLine.Regroup).place)
        assertEquals(GroupLine.Together(6), ride.line(placeBefore(2_001), together))
        assertEquals(GroupLine.Together(6), ride.copy(regroup = null).line(placeBefore(0), together))
        assertEquals(GroupLine.Regroup(cafe.place, 2_001), ride.line(placeBefore(2_001), live()))
        assertEquals("nobody hears that they are behind", GroupLine.Riding(4), ride.copy(regroup = null).line(placeBefore(0), live()))
        assertEquals("a ride without live positions", GroupLine.Riding(4), ride.copy(regroup = null).line(placeBefore(0), null))
        assertEquals(listOf("All 6 together", "Both together"), texts(GroupLine.Together(6), GroupLine.Together(2)))
    }

    @Test
    fun `the dim view speaks only when something is off or a stop is close`() {
        val near = GroupLine.Regroup(cafe.place, 2_000)
        val old = GroupLine.Old(4, isTrying = true)
        for (line in listOf(near, GroupLine.Regroup(cafe.place, 20), old, old.copy(isTrying = false))) assertEquals(line, line.inDimView())
        for (line in listOf(GroupLine.Regroup(cafe.place, 2_001), GroupLine.Regroup(cafe.place, null), GroupLine.Together(6), GroupLine.Riding(6))) assertEquals(null, line.inDimView())
    }

    @Test
    fun `without a stop it says how many are in the ride`() {
        assertEquals(GroupLine.Riding(4), ride.copy(regroup = GroupRegroup(emptyList(), null)).line(placeBefore(0)))
        assertEquals(GroupLine.Riding(4), ride.copy(phase = RidePhase.LOBBY, regroup = null).line(null))
        val riders = ride.riders.map { if (it.number == 1) it.copy(state = RideMemberState.LEFT) else if (it.number == 0) it.copy(state = RideMemberState.ARRIVED) else it }
        assertEquals("who left does not count", GroupLine.Riding(3), ride.copy(riders = riders, regroup = null).line(null))
    }
}
