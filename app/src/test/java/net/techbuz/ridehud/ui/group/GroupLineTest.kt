package net.techbuz.ridehud.ui.group

import net.techbuz.ridehud.data.group.GroupRegroup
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

    @Test
    fun `without a stop it says how many are in the ride`() {
        assertEquals(GroupLine.Riding(4), ride.copy(regroup = GroupRegroup(emptyList(), null)).line(placeBefore(0)))
        assertEquals(GroupLine.Riding(4), ride.copy(phase = RidePhase.LOBBY, regroup = null).line(null))
        val riders = ride.riders.map { if (it.number == 1) it.copy(state = RideMemberState.LEFT) else if (it.number == 0) it.copy(state = RideMemberState.ARRIVED) else it }
        assertEquals("who left does not count", GroupLine.Riding(3), ride.copy(riders = riders, regroup = null).line(null))
    }
}
