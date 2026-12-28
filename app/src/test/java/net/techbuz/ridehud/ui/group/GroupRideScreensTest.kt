package net.techbuz.ridehud.ui.group

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.RideFailure
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RidePhase
import net.techbuz.ridehud.data.settings.AppSeed
import net.techbuz.ridehud.layout.GroupSamples
import net.techbuz.ridehud.ui.theme.RideHudAppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h2600dp-xhdpi", application = android.app.Application::class)
class GroupRideScreensTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private var ui by mutableStateOf(GroupSamples.none)
    private var phone by mutableStateOf(GroupSamples.phone)
    private val actions = GroupActions(
        onCreate = { calls += "create" },
        onAskToJoin = { calls += "ask $it" },
        onSignIn = { calls += "sign in" },
        onOpenRide = { calls += "open" },
        onLetIn = { calls += "let in $it" },
        onDecline = { calls += "decline $it" },
        onRemove = { calls += "remove $it" },
        onSweep = { number, isSweep -> calls += "sweep $number $isSweep" },
        onHandOver = { calls += "hand over $it" },
        onTakeOver = { calls += "take over" },
        onStartForAll = { calls += "start" },
        onStartRiding = { calls += "ride" },
        onDirectionsTo = { calls += "to ${it.label}" },
        onNewLink = { calls += "new link" },
        onAskToLeave = { calls += "leave? $it" },
        onLeave = { calls += "leave" },
        onLeaveAndEndRide = { calls += "leave and end" },
        onEndForEveryone = { calls += "end" },
        onPassenger = { calls += "passenger" },
    )

    private fun show(ui: GroupUi, on: GroupPhone = GroupSamples.phone, dark: Boolean = true) {
        this.ui = ui
        phone = on
        compose.setContent { RideHudAppTheme(dark, AppSeed.EMERALD) { GroupRideScreens(this.ui, phone, actions) } }
    }

    private fun show(ride: GroupRideState, on: GroupPhone = GroupSamples.phone) = show(GroupSamples.none.copy(ride = ride), on)

    private fun press(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()

    private fun isShown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun nothingIsShownWithoutTheFeature() {
        show(GroupUi(isOpen = true, create = GroupSamples.create, join = GroupSamples.join, showsInvite = true))
        assertEquals(GroupScreen.NONE, ui.screen)
        assertFalse(isShown("Sunday hills"))
        assertFalse(isShown("Ride together"))
    }

    @Test
    fun aRideIsCreatedOnlyAfterTheConsent() {
        show(GroupSamples.none.copy(create = GroupSamples.create.copy(isAdult = false)))
        assertTrue(isShown("Meet at Town Gate"))
        assertTrue(isShown("Hill Cafe"))
        assertTrue(isShown("24.3 km"))
        assertTrue(isShown("This is not a safety service"))
        compose.onNodeWithText("Create ride").assertIsNotEnabled()
        ui = ui.copy(create = GroupSamples.create)
        press("Create ride")
        assertEquals(listOf("create"), calls)
    }

    @Test
    fun aRideNeedsAPlannedRouteAndBothNames() {
        val create = GroupSamples.create
        assertTrue(create.canCreate)
        assertFalse(create.copy(plan = null).canCreate)
        assertFalse(create.copy(rideName = " ").canCreate)
        assertFalse(create.copy(riderName = "").canCreate)
        assertFalse(create.copy(isCreating = true).canCreate)
    }

    @Test
    fun aGuestAsksToJoinAndHearsWhyNot() {
        show(GroupSamples.none.copy(join = GroupSamples.join))
        assertTrue(isShown("Led by Asha"))
        press("Ask to join")
        ui = ui.copy(join = GroupSamples.join.copy(failure = RideFailure.OnOtherPhone(null)))
        compose.onNodeWithText("Ask to join").assertDoesNotExist()
        press("Use this phone instead")
        ui = ui.copy(join = GroupSamples.join.copy(step = JoinStep.Failed(RideFailure.SignInAgain)))
        press("Sign in")
        ui = ui.copy(join = GroupSamples.join.copy(step = JoinStep.Failed(RideFailure.InAnotherRide)))
        press("Open my ride")
        assertEquals(listOf("ask false", "ask true", "sign in", "open"), calls)
    }

    @Test
    fun aWaitingGuestCanCancel() {
        show(GroupSamples.asked)
        assertTrue(isShown("Waiting for Asha to let you in"))
        press("Cancel request")
        assertEquals(listOf("leave"), calls)
    }

    @Test
    fun theLeaderAnswersEachRequestByName() {
        show(GroupSamples.leading)
        assertTrue(isShown("Let in only riders you expect"))
        compose.onNodeWithContentDescription("Let in Meera").assertHasClickAction().performClick()
        compose.onNodeWithContentDescription("Decline Meera").performClick()
        // A request that does not open can only be declined.
        compose.onNodeWithContentDescription("Decline A request that cannot be read").performClick()
        compose.onNodeWithContentDescription("Let in A request that cannot be read").assertDoesNotExist()
        assertEquals(listOf("let in 5", "decline 5", "decline 6"), calls)
    }

    @Test
    fun theLeaderManagesRidersAndConfirmsWhatCannotBeUndone() {
        show(GroupSamples.leading)
        press("Joel")
        assertTrue(isShown("This is Kiran now"))
        compose.onNodeWithText("Make sweep").performClick()
        press("Joel")
        compose.onNodeWithText("Make leader").performClick()
        assertTrue(isShown("Make Joel the leader?"))
        compose.onNodeWithText("Make leader").performClick()
        press("Kiran")
        compose.onNodeWithText("Take back the sweep role").performClick()
        press("Joel")
        compose.onNodeWithText("Remove from ride").performClick()
        assertTrue(isShown("cannot join this ride again"))
        compose.onNodeWithText("Remove from ride").performClick()
        assertEquals(listOf("sweep 2 true", "hand over 2", "sweep 1 false", "remove 2"), calls)
    }

    // A removed rider has no name any more, and someone who left can still be removed for good.
    @Test
    fun ridersWhoAreGoneAreKeptApart() {
        show(GroupSamples.leading)
        assertTrue(isShown("Riders (3)"))
        assertTrue(isShown("Left the ride"))
        assertFalse(isShown("Rider 5"))
        press("Ravi")
        compose.onNodeWithText("Make leader").assertDoesNotExist()
        compose.onNodeWithText("Remove from ride").assertExists()
    }

    @Test
    fun theLeaderStartsTheRideAfterAQuestion() {
        show(GroupSamples.leading.copy(guests = emptyList()))
        press("Start ride")
        assertEquals(emptyList<String>(), calls)
        compose.onAllNodesWithText("Start ride")[1].performClick()
        assertEquals(listOf("start"), calls)
    }

    @Test
    fun aRiderSeesTheLobbyWithoutTheLeadersButtons() {
        show(GroupSamples.joined)
        for (text in listOf("Invite", "Start ride", "Start riding", "Wants to join")) compose.onNodeWithText(text).assertDoesNotExist()
        press("Directions to the meeting point")
        press("Leave group")
        assertEquals(listOf("to Town Gate", "leave? true"), calls)
    }

    @Test
    fun aStartedRideOffersTheDirectionsUntilTheyRun() {
        val ride = GroupSamples.joined.copy(phase = RidePhase.RIDING)
        show(ride)
        compose.onNodeWithText("Directions to the meeting point").assertDoesNotExist()
        press("Start riding")
        assertEquals(listOf("ride"), calls)
        phone = phone.copy(directionsRouteId = "group-1-ab")
        compose.onNodeWithText("Start riding").assertDoesNotExist()
        // Arrived is final.
        phone = GroupSamples.phone
        ui = ui.copy(ride = ride.copy(riders = listOf(GroupSamples.joel.copy(isSelf = true))))
        compose.onNodeWithText("Start riding").assertDoesNotExist()
    }

    @Test
    fun takingOverNeedsTheTimeAndAStoppedRider() {
        show(GroupSamples.leaderAway)
        press("Lead the ride")
        assertEquals(listOf("take over"), calls)
        phone = phone.copy(isMoving = true)
        compose.onNodeWithText("Lead the ride").assertDoesNotExist()
        phone = GroupSamples.phone
        ui = ui.copy(ride = GroupSamples.leaderAway.copy(isKeyMissing = true))
        compose.onNodeWithText("Lead the ride").assertDoesNotExist()
        assertFalse("not offered to a phone that cannot lead", isShown("You can take the lead"))
        ui = ui.copy(ride = GroupSamples.leaderAway.copy(takeOverAtMs = GroupSamples.NOW + 60_000))
        compose.onNodeWithText("Lead the ride").assertDoesNotExist()
        assertTrue(isShown("a rider can take the lead from"))
    }

    @Test
    fun leavingSaysWhatHappensToTheDirectionsAndTheGroup() {
        show(GroupSamples.none.copy(ride = GroupSamples.riding, isOpen = false, asksToLeave = true), GroupSamples.phone.copy(directionsRouteId = "group-1-ab"))
        assertTrue(isShown("the sweep takes the lead"))
        compose.onNodeWithText("Leave group, keep directions").performClick()
        compose.onNodeWithText("Leave group and end directions").performClick()
        compose.onNodeWithText("End the ride for everyone").performClick()
        assertTrue(isShown("This cannot be undone"))
        compose.onAllNodesWithText("End the ride for everyone")[1].performClick()
        assertEquals(listOf("leave", "leave and end", "end"), calls)
    }

    @Test
    fun leavingNamesOnlyALeaderWhoIsStillThere() {
        val left = GroupSamples.riding.copy(riders = listOf(GroupSamples.asha, GroupSamples.kiran.copy(state = RideMemberState.LEFT), GroupSamples.joel))
        show(GroupSamples.none.copy(ride = left, isOpen = false, asksToLeave = true))
        assertTrue(isShown("the rider who has been in it longest takes the lead"))
        ui = ui.copy(ride = left.copy(riders = left.riders.dropLast(1)))
        assertTrue(isShown("Nobody else is in this ride"))
        ui = ui.copy(ride = GroupSamples.asked)
        assertTrue(isShown("Keep waiting"))
    }

    @Test
    fun aMovingLeaderCanLeaveButNotEndTheRideForEveryone() {
        show(GroupSamples.none.copy(ride = GroupSamples.riding, isOpen = false, asksToLeave = true), GroupSamples.phone.copy(isMoving = true))
        compose.onNodeWithText("Stop to end the ride for everyone").assertIsNotEnabled()
        compose.onNodeWithText("Leave group").assertIsEnabled()
        for (name in listOf("Kiran", "Joel", "Sunday hills")) assertFalse(isShown(name))
    }

    @Test
    fun aMovingRiderSeesNoNameListOrField() {
        val moving = GroupSamples.phone.copy(isLocked = true, isMoving = true)
        show(GroupSamples.leading, moving)
        for (open in listOf(GroupSamples.none.copy(ride = GroupSamples.leading), GroupSamples.none.copy(ride = GroupSamples.leading, showsInvite = true), GroupSamples.none.copy(ride = GroupSamples.asked), GroupSamples.none.copy(create = GroupSamples.create), GroupSamples.none.copy(join = GroupSamples.join))) {
            ui = open
            compose.waitForIdle()
            for (text in listOf("Asha", "Joel", "Sunday hills", "Town Gate")) assertFalse("$text in ${open.screen}", isShown(text))
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.onNodeWithContentDescription("QR code with the invite link to this ride").assertDoesNotExist()
        }
        ui = GroupSamples.none.copy(ride = GroupSamples.leading)
        press("Leave group")
        press("I'm a passenger")
        assertEquals(listOf("leave? true", "passenger"), calls)
    }

    @Test
    fun aDecoderReadsTheCodeInBothThemes() {
        var dark by mutableStateOf(true)
        compose.setContent { RideHudAppTheme(dark, AppSeed.EMERALD) { GroupRideScreens(GroupSamples.none.copy(ride = GroupSamples.leading, showsInvite = true), GroupSamples.phone, actions) } }
        for (theme in listOf(true, false)) {
            dark = theme
            val image = compose.onNodeWithContentDescription("QR code with the invite link to this ride").captureToImage().asAndroidBitmap()
            val pixels = IntArray(image.width * image.height).also { image.getPixels(it, 0, image.width, 0, 0, image.width, image.height) }
            assertEquals(android.graphics.Color.WHITE, pixels.first())
            // Without this hint the decoder looks for a code in a photo, and misses about one random link in 200.
            val hints = mapOf(DecodeHintType.PURE_BARCODE to true)
            assertEquals(GroupSamples.link, QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(image.width, image.height, pixels))), hints).text)
        }
    }

    @Test
    fun aNewLinkIsMadeOnlyAfterAQuestion() {
        show(GroupSamples.none.copy(ride = GroupSamples.leading, showsInvite = true))
        press("Make a new link")
        assertTrue(isShown("requests that are waiting are cancelled"))
        compose.onAllNodesWithText("Make a new link")[1].performClick()
        assertEquals(listOf("new link"), calls)
    }

    // Android writes saved state to disk, so no name, place or link may get there. Nor may a log line that prints the state.
    @Test
    fun noPageSavesOrPrintsAnythingPersonal() {
        val registry = SaveableStateRegistry(emptyMap()) { true }
        compose.setContent { CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { RideHudAppTheme(true, AppSeed.EMERALD) { GroupRideScreens(ui, phone, actions) } } }
        val secret = GroupSamples.link.substringAfter('#')
        for ((name, sample) in GroupSamples.screens) {
            ui = sample.first
            compose.waitForIdle()
            val kept = registry.performSave().toString() + sample.first + sample.first.create + sample.first.join
            for (text in listOf("Asha", "Kiran", "Joel", "Meera", "Sunday hills", "Town Gate", "Hill Cafe", "Lake View", secret)) assertFalse("$text in $name: $kept", text in kept)
        }
    }
}
