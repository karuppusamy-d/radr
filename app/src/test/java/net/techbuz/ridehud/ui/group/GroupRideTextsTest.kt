package net.techbuz.ridehud.ui.group

import android.content.Context
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.RideEnding
import net.techbuz.ridehud.data.group.RideFailure
import net.techbuz.ridehud.data.group.RideLink
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.i18n.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class GroupRideTextsTest {
    private val failures = listOf(
        RideFailure.NoSignal, RideFailure.SignInAgain, RideFailure.NotVerified, RideFailure.SwitchedOff, RideFailure.NotAvailable, RideFailure.TooManyRequests(90_000),
        RideFailure.Failed(true), RideFailure.Failed(false), RideFailure.SubscriptionRequired, RideFailure.BillingUnavailable, RideFailure.TooManyNewRides(90_000),
        RideFailure.NotAnInvite, RideFailure.InviteNeedsUpdate, RideFailure.Gone, RideFailure.Removed, RideFailure.Declined, RideFailure.OnOtherPhone(1, RideMemberState.JOINED),
        RideFailure.RideFull, RideFailure.RequestsFull, RideFailure.JoinLimit, RideFailure.NotLeader, RideFailure.NotAccepted, RideFailure.NotStarted,
        RideFailure.LeaderPresent(null), RideFailure.LeaderPresent(1_798_000_000_000), RideFailure.SweepPresent, RideFailure.HandOverFirst, RideFailure.WrongMemberState(null),
        RideFailure.OutOfDate, RideFailure.NoRide, RideFailure.InAnotherRide, RideFailure.InThisRide, RideFailure.NameNotAllowed, RideFailure.StorageFailed,
        RideFailure.StorageBusy, RideFailure.KeyMissing, RideFailure.UnreadableRequest, RideFailure.NotStored(RideFailure.NoSignal),
        RideFailure.HasBlocked, RideFailure.RiderBlocked, RideFailure.BlockLimit,
    )

    private fun inEveryLanguage(check: (Context) -> Unit) {
        for (language in AppLanguage.entries.mapNotNull { it.tag }) {
            RuntimeEnvironment.setQualifiers("+$language")
            check(RuntimeEnvironment.getApplication())
        }
    }

    @Test
    fun everyFailureHasASentenceOfItsOwn() {
        // A failure that is added later has to be added here as well.
        assertEquals(RideFailure::class.java.declaredClasses.filter { RideFailure::class.java.isAssignableFrom(it) }.toSet(), failures.map { it.javaClass }.toSet())
        inEveryLanguage { context -> assertEquals(failures.size, failures.map { it.text(context) }.filter { it.isNotBlank() && '%' !in it }.toSet().size) }
    }

    @Test
    fun everyEndingHasATitleAndASentenceOfItsOwn() = inEveryLanguage { context ->
        assertEquals(RideEnding.entries.size, RideEnding.entries.map { context.getString(it.sentence) }.toSet().size)
        assertTrue(RideEnding.entries.all { context.getString(it.title).isNotBlank() })
    }

    @Test
    fun waitingTimesAreRoundedUp() {
        val context = RuntimeEnvironment.getApplication()
        assertTrue("2 minutes" in RideFailure.TooManyRequests(60_001).text(context))
        assertTrue("1 minute." in RideFailure.TooManyRequests(60_000).text(context))
        assertTrue("1 minute." in RideFailure.TooManyNewRides(0).text(context))
    }

    @Test
    fun aWorkingConnectionSaysNothingAndEveryOtherOneDoes() {
        assertEquals(setOf(RideLink.IDLE, RideLink.CONNECTING, RideLink.ONLINE), RideLink.entries.filter { it.note == null }.toSet())
    }

    // The card can be read in traffic, and without the feature there is none.
    @Test
    fun theMapHasACardOnlyWhenThereIsSomethingToOpen() {
        assertNull(GroupRideState.NotAvailable.cardText)
        assertNull(GroupRideState.Loading.cardText)
        assertNull(GroupRideState.None().cardText)
        for (ending in RideEnding.entries) assertNotNull(GroupRideState.None(ending).cardText)
    }

    // The phone knows only who has tapped a button, so it judges nobody.
    @Test
    fun aRiderWithoutACheckInIsOnlyNotCheckedInYet() {
        val context = RuntimeEnvironment.getApplication()
        val names = R.string::class.java.fields.map { it.name }.filter { it.startsWith("group_checkin") || it.startsWith("group_regroup") || it.startsWith("group_line") }
        val texts = names.map { context.getString(R.string::class.java.getField(it).getInt(null)) }
        assertTrue(texts.size > 25)
        val words = Regex("missing|\\blate\\b|behind|lost|slow|waiting for", RegexOption.IGNORE_CASE)
        assertEquals(emptyList<String>(), texts.filter { words.containsMatchIn(it) })
        assertTrue("Not checked in yet" in texts)
    }

    private fun textsWith(words: String, among: (String) -> Boolean): List<Pair<String, String>> {
        val context = RuntimeEnvironment.getApplication()
        val texts = R.string::class.java.fields.filter { it.name.startsWith("group_") && among(it.name) }.map { it.name to context.getString(it.getInt(null)) }
        assertTrue(texts.size > 150)
        return texts.filter { Regex(words, RegexOption.IGNORE_CASE).containsMatchIn(it.second) }
    }

    // Decided in the plan: nobody watches the ride.
    @Test
    fun noTextPromisesHelp() = assertEquals(emptyList<Any>(), textsWith("safe |rescue|emergency|help|watch over|look after") { true })

    // The phone knows since when it has heard nothing, and never why.
    @Test
    fun noTextSaysWhyARiderIsSilent() = assertEquals(emptyList<Any>(), textsWith("is lost|has stopped$|broke|crash|fell|accident|behind us") { true })

    // Riders in a ride without live positions notice nothing of them.
    @Test
    fun onlyTheTextsForLivePositionsMentionThem() = assertEquals(emptyList<Any>(), textsWith("position|live|track|pin") { !it.startsWith("group_live_") })
}
