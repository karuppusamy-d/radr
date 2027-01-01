package net.techbuz.ridehud.ui.group

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasNoClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import net.techbuz.ridehud.data.group.GroupRegroup
import net.techbuz.ridehud.data.group.GroupRideState
import net.techbuz.ridehud.data.group.PlannedRide
import net.techbuz.ridehud.data.group.RideFailure
import net.techbuz.ridehud.data.group.RideLink
import net.techbuz.ridehud.data.group.RideMemberState
import net.techbuz.ridehud.data.group.RidePhase
import net.techbuz.ridehud.data.group.RidePlan
import net.techbuz.ridehud.data.group.RideRole
import net.techbuz.ridehud.data.group.SharedRoute
import net.techbuz.ridehud.data.settings.AppSeed
import net.techbuz.ridehud.domain.group.RiderGap
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.layout.GroupSamples
import net.techbuz.ridehud.map.MapTap
import net.techbuz.ridehud.navigation.LinePlace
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
    private val farAway = GeoPoint(14.0, 80.0)
    private var ui by mutableStateOf(GroupSamples.none)
    private var phone by mutableStateOf(GroupSamples.phone)
    private var seen by mutableStateOf(GroupSeen())
    private val looks = mutableListOf<MapUse?>()
    private val actions = GroupActions(
        onRiderLook = { calls += "look $it" },
        onPositionRate = { calls += "rate $it" },
        onBack = { calls += "back" },
        onClose = { calls += "close" },
        onShowRoute = { calls += "route $it" },
        onPickMeetingPoint = { calls += "choose from $it" },
        onSearch = { calls += "search '$it'" },
        onMeetingPlace = { calls += "check ${it.place.label}" },
        onMeetingTap = { calls += "tap ${it.roadName}" },
        onMeetHere = { calls += "meet" },
        onOpenPlans = { calls += "plans" },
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
        onOpenRegroup = { calls += "regroup from $it" },
        onChooseRegroup = { calls += "choose ${it.place.label}" },
        onPickRegroup = { calls += "pick $it" },
        onSetRegroup = { calls += "set" },
        onClearRegroup = { calls += "clear ${it.place.label}" },
        onShowCheckIn = { calls += "check-ins ${it.place.label}" },
        onCheckIn = { calls += "check in ${it.place.label}" },
        onAllowLocation = { calls += "allow" },
        onTerms = { calls += "terms $it" },
        onReport = { reference, name -> calls += "report $reference $name" },
        onBlock = { calls += "block $it" },
    )

    private fun show(ui: GroupUi, on: GroupPhone = GroupSamples.phone, dark: Boolean = true) {
        this.ui = ui
        phone = on
        compose.setContent { RideHudAppTheme(dark, AppSeed.EMERALD) { GroupRideScreens(this.ui, phone, actions, routeMap = { _, use, _ -> looks += use }, seen = { seen }) } }
    }

    private fun show(ride: GroupRideState, on: GroupPhone = GroupSamples.phone) = show(GroupSamples.none.copy(ride = ride), on)

    private fun press(text: String) = compose.onNodeWithText(text).performScrollTo().performClick()

    private fun isShown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun theMotionIsToldAgainWhenTheWindowIsBack() {
        val window = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        var motion by mutableStateOf(RiderMotion(0, hasDirections = true, isLocked = false, canLock = true))
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides window) { RiderMotionEffect(motion, { calls += "${it.speedKmh}" }, { calls += "hidden" }) }
        }
        fun move(to: Lifecycle.State) = compose.runOnIdle { window.lifecycle.currentState = to }.also { compose.waitForIdle() }
        move(Lifecycle.State.RESUMED)
        move(Lifecycle.State.CREATED)
        motion = motion.copy(speedKmh = 30)
        compose.waitForIdle()
        assertEquals("nothing while hidden", listOf("0", "hidden"), calls)
        move(Lifecycle.State.STARTED)
        move(Lifecycle.State.CREATED)
        move(Lifecycle.State.RESUMED)
        assertEquals("also with the same motion", listOf("0", "hidden", "30", "hidden", "30"), calls)
    }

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
    fun theTermsAreAcceptedOnceBeforeTheFirstRide() {
        val ready = GroupSamples.none.copy(create = GroupSamples.create.copy(terms = Terms.ASKED))
        show(ready)
        compose.onNodeWithText("Create ride").assertIsNotEnabled()
        press("I accept the terms of use")
        ui = ready.copy(create = ready.create?.copy(terms = Terms.TICKED))
        press("Create ride")
        val guest = GroupSamples.join.copy(terms = Terms.ASKED)
        ui = GroupSamples.none.copy(join = guest)
        compose.onNodeWithText("Ask to join").assertIsNotEnabled()
        press("I accept the terms of use")
        ui = GroupSamples.none.copy(join = guest.copy(terms = Terms.TICKED))
        press("Ask to join")
        assertEquals(listOf("terms true", "create", "terms true", "ask false"), calls)
        for (page in listOf(GroupSamples.none.copy(create = GroupSamples.create), GroupSamples.none.copy(join = GroupSamples.join))) {
            ui = page
            assertFalse(isShown("I accept the terms of use"))
            assertTrue("they can still be read", isShown("Terms of use"))
        }
    }

    // Google wants the agreement where the rider gives it, and not in a text further up.
    @Test
    fun theButtonThatSharesThePositionSaysSoRightAboveIt() {
        fun agrees(line: String, button: String) = assertTrue("$button below $line", top(line) < top(button) && top(line) > top("I am 18 or older"))
        val create = GroupSamples.create.copy(showsPositions = true)
        val joinLine = "By asking to join, you agree to share your live position"
        val join = GroupSamples.join.copy(step = JoinStep.Ready(GroupSamples.invitation(hasLivePositions = true), showsPositions = true))
        show(GroupSamples.none.copy(create = create))
        agrees("By creating this ride, you agree to share your live position", "Create ride")
        ui = GroupSamples.none.copy(join = join)
        agrees(joinLine, "Ask to join")
        ui = GroupSamples.none.copy(join = join.copy(failure = RideFailure.OnOtherPhone(null, null)))
        agrees(joinLine, "Use this phone instead")
        for (page in listOf(GroupSamples.none.copy(create = GroupSamples.create), GroupSamples.none.copy(join = GroupSamples.join))) {
            ui = page
            assertFalse("nothing is shared", isShown("you agree"))
        }
    }

    @Test
    fun sharingEndsOnlyAfterTheArrivalAndThePageSaysSo() {
        show(GroupSamples.screens.getValue("create: live positions").first)
        assertTrue(isShown("It ends shortly after you arrive, once you have stopped"))
    }

    private val withPositions = listOf(
        "Your name, position, speed and direction", "Only while you ride with the group", "Sharing starts when you tap Start riding", "RideHud cannot read your position", "when a phone sends its position",
    )
    private val withoutPositions = listOf("Your name, that you joined", "Only for this ride", "A ride ends 12 hours after its start", "Encrypted", "RideHud's server cannot read the names")

    // The pages have nothing but the draft, and the same value of it goes to the ride. GroupRideViewModelTest has the other half.
    @Test
    fun bothPagesSayWhatTheRiderAgreesTo() {
        show(GroupSamples.none)
        for (showsPositions in listOf(false, true)) {
            val pages = listOf(
                GroupSamples.none.copy(create = GroupSamples.create.copy(showsPositions = showsPositions)),
                GroupSamples.none.copy(join = GroupSamples.join.copy(step = JoinStep.Ready(GroupSamples.invitation(hasLivePositions = true), showsPositions))),
            )
            for (page in pages) {
                ui = page
                compose.waitForIdle()
                val shown = if (showsPositions) withPositions else withoutPositions
                assertEquals("${page.screen} $showsPositions", shown, (withPositions + withoutPositions).filter(::isShown))
                assertTrue(isShown("Nobody is watching the ride for you"))
                assertTrue(isShown("I am 18 or older"))
                assertTrue(isShown(if (page.create == null) "Riders in this ride see you" else "Riders you let in see you"))
            }
        }
    }

    // Live positions

    private fun showLive(name: String = "positions") {
        seen = GroupSamples.seen.getValue(name)
        GroupSamples.screens.getValue(name).let { (ui, on) -> show(ui, on) }
    }

    // In small steps, because a change that a timer makes is drawn only after the looper has run.
    private fun pass(ms: Int) {
        compose.mainClock.autoAdvance = false
        repeat(ms / 100) {
            compose.mainClock.advanceTimeBy(100)
            compose.waitForIdle()
        }
    }

    private fun top(text: String) = compose.onNodeWithText(text, substring = true).getUnclippedBoundsInRoot().top

    @Test
    fun theListSaysWhereEveryRiderIsInTheOrderOfTheRoad() {
        showLive()
        val rows = listOf(
            "Asha" to "300 m ahead", "Meera" to "100 m ahead", "Nila (you)" to "Sharing location with 10 riders", "Joel" to "150 m behind", "Kiran" to "300 m behind", "Ravi" to "No update for 2 min",
            "Anand" to "Off the route, 1.2 km away", "Divya" to "No GPS for 3 min", "Meenakshi" to "No position received yet", "Elan" to "In the ride, not started", "Farah" to "Arrived",
        )
        assertEquals("the order", rows.map { it.first }, rows.map { it.first }.sortedBy { top(it) })
        for ((name, text) in rows) {
            assertTrue("$name: $text", isShown(text))
            if (name != "Nila (you)") compose.onNode(hasText(name) and hasText(text)).assertHasClickAction()
        }
        seen = seen.copy(live = seen.live?.let { live -> live.copy(riders = live.riders.map { if (it.number == 5) GroupSamples.lost else it }) })
        assertTrue(isShown("Last heard at "))
        assertFalse("the gap of an old place only in the details", isShown("1.4 km behind"))
    }

    @Test
    fun howTheOthersLookIsChosenOnThePageOfTheRide() {
        showLive()
        press("Riders on the map")
        compose.waitForIdle()
        for (text in listOf("Direction", "5 s")) compose.onNodeWithText(text).performScrollTo().performClick()
        assertEquals(listOf("look DIRECTION", "rate EVERY_5_SECONDS"), calls)
    }

    @Test
    fun withoutLivePositionsThereIsNoLookToChoose() {
        show(GroupSamples.leading)
        assertFalse(isShown("Riders on the map"))
    }

    @Test
    fun theListSaysWhyItHasNoDistances() {
        showLive("positions: no directions")
        assertEquals(4, compose.onAllNodesWithText("Distance unknown, because this phone has no position on the route").fetchSemanticsNodes().size)
        assertTrue(isShown("You are not sharing your location"))
        assertTrue("and what Start riding does", isShown("From then on the riders in this ride see where you are."))
    }

    @Test
    fun withoutAConnectionTheListFirstSaysHowOldItIs() {
        showLive("positions: no signal")
        assertTrue(top("No signal. Riders as of 4") < top("Asha"))
        assertTrue(isShown("Location sharing is on, no connection"))
    }

    // The same marks as the pins on the map. Without live positions there are none to tell apart.
    @Test
    fun ridersWithTheSameInitialHaveANumberInTheListToo() {
        showLive()
        for (mark in listOf("A1", "A2", "M1", "M2", "J")) assertEquals(mark, 1, compose.onAllNodesWithText(mark, useUnmergedTree = true).fetchSemanticsNodes().size)
        ui = ui.copy(ride = GroupSamples.live.copy(hasPositions = false))
        assertEquals(0, compose.onAllNodesWithText("A1", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    // Off the line this rider is the one who has left it.
    @Test
    fun aDistanceInAStraightLineSaysWhoLeftTheRoute() {
        showLive()
        seen = GroupSeen(seen.live?.copy(riders = listOf(GroupSamples.away.copy(isOnRoute = true), GroupSamples.near[0].copy(gap = RiderGap.Along(0)))))
        assertTrue(isShown("1.2 km away in a straight line"))
        assertFalse(isShown("Off the route"))
        assertTrue(isShown("Next to you"))
    }

    @Test
    fun aRiderSeesWhereAnotherOneWasLastAndNothingOfTheLeaders() {
        showLive("positions: rider")
        seen = GroupSamples.together.copy(live = GroupSamples.together.live?.copy(riders = GroupSamples.near.map { if (it.number == 3) GroupSamples.quiet.copy(number = 3) else it }))
        compose.onNode(SemanticsMatcher("details of Joel") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Show the details of Joel" }).assertExists()
        press("Joel")
        assertTrue(isShown("Last known place"))
        assertTrue(isShown("1.4 km behind"))
        for (text in listOf("Make leader", "Make sweep", "Remove from ride")) assertFalse(isShown(text))
        compose.onNodeWithText("Show on the map").performClick()
        assertFalse(isShown("Meera"))
        val look = looks.last() as MapLook
        assertEquals(listOf(GroupSamples.quiet.place, GroupSamples.phone.position), look.at)
        // The rider goes on, and the map stays.
        seen = GroupSamples.together
        pass(2_000)
        assertTrue(isShown("150 m behind"))
        assertEquals(look, looks.last())
        compose.mainClock.autoAdvance = true
        compose.onNodeWithContentDescription("Back").performClick()
        assertTrue(isShown("Meera"))
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun theLeaderHasBothInOneSheet() {
        showLive()
        press("Farah")
        assertFalse("who has arrived is nowhere on the map", isShown("Show on the map"))
        assertTrue(isShown("Remove from ride"))
    }

    // Two riders change places while a finger is on the list.
    @Test
    fun nothingMovesUnderAFinger() {
        showLive("positions: rider")
        assertTrue(top("Asha") < top("Meera"))
        val list = compose.onNodeWithText("Riders (5)")
        list.performTouchInput { down(center) }
        seen = GroupSamples.together.copy(live = GroupSamples.together.live?.copy(order = listOf(2, 1, 0, 3, 4)))
        compose.waitForIdle()
        assertTrue(top("Asha") < top("Meera"))
        compose.mainClock.autoAdvance = false
        list.performTouchInput { up() }
        pass(1_000)
        assertTrue("and for a moment after", top("Asha") < top("Meera"))
        pass(1_000)
        assertTrue(top("Asha") > top("Meera"))
    }

    // The second tap is over before the page is drawn again, as on a busy phone.
    @Test
    fun aQuickSecondTapDoesNotHoldTheListForever() {
        showLive("positions: rider")
        val list = compose.onNodeWithText("Riders (5)")
        list.performTouchInput { down(center); up() }
        pass(2_000)
        list.performTouchInput { down(center); up() }
        seen = GroupSamples.together.copy(live = GroupSamples.together.live?.copy(order = listOf(2, 1, 0, 3, 4)))
        pass(3_000)
        assertTrue(top("Asha") > top("Meera"))
    }

    // A box around two riders at the same stop would show only a few metres.
    @Test
    fun theMapGoesToARiderWhoIsCloseByAlone() = theMapShows(degreesNorth = 0.0001, isThisRiderToo = false)

    // On its side a phone shows about 60 m around a single place, so from there on both must be in the picture.
    @Test
    fun theMapShowsBothRidersOnceTheyDoNotFitAroundOne() = theMapShows(degreesNorth = 0.0009, isThisRiderToo = true)

    private fun theMapShows(degreesNorth: Double, isThisRiderToo: Boolean) {
        showLive("positions: rider")
        val own = checkNotNull(GroupSamples.phone.position)
        val near = GroupSamples.near[0].copy(place = own.copy(latitude = own.latitude + degreesNorth))
        seen = GroupSamples.together.copy(live = GroupSamples.together.live?.copy(riders = listOf(near) + GroupSamples.near.drop(1)))
        press("Asha")
        compose.onNodeWithText("Show on the map").performClick()
        compose.waitForIdle()
        assertEquals(listOfNotNull(near.place, own.takeIf { isThisRiderToo }), (looks.last() as MapLook).at)
    }

    @Test
    fun aFingerThatStaysDoesNotHideTheNews() {
        showLive("positions: rider")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Riders (5)").performTouchInput { down(center) }
        seen = GroupSamples.together.copy(live = GroupSamples.together.live?.copy(order = listOf(2, 1, 0, 3, 4)))
        pass(9_000)
        assertTrue(top("Asha") < top("Meera"))
        pass(2_000)
        assertTrue(top("Asha") > top("Meera"))
    }

    @Test
    fun theLockHidesWhereTheOthersAre() {
        showLive()
        press("Asha")
        compose.onNodeWithText("Show on the map").performClick()
        val before = looks.size
        phone = phone.copy(isLocked = true, isMoving = true)
        compose.waitForIdle()
        for (text in listOf("Asha", "ahead", "behind", "Sharing", "Last")) assertFalse(text, isShown(text))
        assertEquals("nor a map", before, looks.size)
        phone = phone.copy(isLocked = false)
        assertTrue("the page begins again", isShown("Riders (11)"))
    }

    @Test
    fun withoutPreciseLocationThePageSaysSoAndTheRestGoesOn() {
        showLive()
        // The permission is withdrawn while the page is open.
        ui = ui.copy(ride = GroupSamples.live.copy(regroup = GroupSamples.regroup))
        phone = phone.copy(hasPreciseLocation = false)
        seen = GroupSeen()
        press("Allow precise location")
        assertEquals(listOf("allow"), calls)
        for (text in listOf("ahead", "Off the route", "No update", "Sharing location")) assertFalse(text, isShown(text))
        assertTrue(isShown("You are not sharing your location"))
        for (text in listOf("Meet at", "Regroup stop", "Leave", "Asha")) assertTrue(text, isShown(text))
        ui = ui.copy(ride = GroupSamples.riding)
        assertFalse("a ride without live positions", isShown("precise location"))
    }

    @Test
    fun aRideWithoutLivePositionsIsAsBefore() {
        show(GroupSamples.waiting)
        val words = listOf("ahead", "behind", "sharing", "location", "position", "see where", "Show on the map")
        for (text in words) assertFalse(text, isShown(text))
        assertTrue(isShown("Started riding"))
        press("Asha")
        assertTrue(isShown("Report rider"))
        for (text in words) assertFalse("the sheet: $text", isShown(text))
    }

    @Test
    fun leavingSaysThatTheSharingStops() {
        val (page, on) = GroupSamples.screens.getValue("leave: sharing")
        show(page, on)
        assertFalse(isShown("You stop sharing"))
        seen = GroupSamples.everything
        assertTrue(isShown("You stop sharing your location at once."))
    }

    // Regroup stops

    @Test
    fun theLeaderChoosesAStopSetsItAndClearsIt() {
        val (page, on) = GroupSamples.screens.getValue("regroup")
        show(page.copy(regroup = page.regroup?.copy(chosen = null)), on)
        assertTrue(isShown("2.7 km ahead, on the route"))
        assertTrue(isShown("The next regroup stop"))
        compose.onNodeWithText("Set", substring = true).assertDoesNotExist()
        press("Fuel station, Ridge Road")
        ui = page
        compose.onNode(isSelectable() and hasText("Fuel station, Ridge Road")).assertIsSelected()
        compose.onNode(isSelectable() and hasText("Hill Cafe")).assertIsNotSelected()
        press("Set Fuel station, Ridge Road")
        press("Clear the regroup stop")
        press("Pick on the map")
        assertEquals(listOf("choose Fuel station, Ridge Road", "set", "clear Hill Cafe", "pick true"), calls)
    }

    @Test
    fun aStopBehindTheLeaderIsNotOffered() {
        val (page, on) = GroupSamples.screens.getValue("regroup")
        val past = GroupSamples.fuel.alongMeters + 100
        show(page.copy(ride = GroupSamples.riding.copy(regroup = GroupRegroup(emptyList(), null))), on.copy(line = LinePlace(past, isOnLine = true)))
        assertFalse(isShown("Hill Cafe"))
        assertFalse(isShown("Clear the regroup stop"))
        phone = on.copy(line = null)
        assertTrue("without a place on the line everything is offered", isShown("270 m from the start of the route"))
    }

    // Beside the line the distance to a stop is unknown, but not that the leader has passed it.
    @Test
    fun aLeaderOnAWayBackIsNotOfferedWhatTheyHavePassed() {
        val (page, on) = GroupSamples.screens.getValue("regroup")
        val between = (GroupSamples.cafeStop.alongMeters + GroupSamples.fuel.alongMeters) / 2
        val wayBack = LinePlace(0.0, isOnLine = false, leftAtMeters = between)
        show(page.copy(ride = GroupSamples.riding.copy(regroup = GroupRegroup(emptyList(), null))), on.copy(line = wayBack))
        assertFalse(isShown("Hill Cafe"))
        assertTrue(isShown("Fuel station, Ridge Road"))
        phone = on.copy(line = LinePlace(0.0, isOnLine = false))
        assertTrue("nothing is known", isShown("Hill Cafe"))
        phone = on.copy(line = wayBack)
        ui = GroupSamples.none.copy(ride = GroupSamples.riding.copy(regroup = GroupSamples.regroup))
        press("Regroup stop")
        assertEquals("nor is it looked for", listOf("regroup from $between"), calls)
    }

    // The group can still wait where this rider has been.
    @Test
    fun aStopBehindTheRiderHasNoDistance() {
        val at = GroupSamples.cafeStop.alongMeters
        val (page, on) = GroupSamples.screens.getValue("check-in")
        show(page, on.copy(line = LinePlace(at + 8_000, isOnLine = true)))
        fun isQuiet() = listOf("on the route", "ahead", "from the start").none(::isShown)
        assertTrue("the check-in page", isShown("2 of 4 have checked in") && isQuiet())
        ui = GroupSamples.none.copy(ride = GroupSamples.waiting)
        assertTrue("the group page", isShown("Regroup at Hill Cafe") && isQuiet())
        for ((past, isHere) in listOf(-49 to true, 0 to true, 50 to true, 51 to false)) {
            phone = on.copy(line = LinePlace(at + past, isOnLine = true))
            assertEquals("$past m past it", isHere, isShown("Here, on the route"))
        }
        ui = GroupSamples.screens.getValue("regroup").first
        phone = on.copy(line = LinePlace(GroupSamples.fuel.alongMeters - 100, isOnLine = true))
        assertTrue("the active stop stays in the list of the leader", isShown("The next regroup stop"))
        assertFalse(isShown("Here, on the route"))
        assertTrue(isShown("100 m ahead, on the route"))
    }

    @Test
    fun theGroupPageSaysThatACheckInWaits() {
        val sent = GroupSamples.waiting.copy(regroup = GroupSamples.regroup)
        show(sent.copy(link = RideLink.WAITING))
        assertFalse(isShown("Will be sent later"))
        ui = GroupSamples.none.copy(ride = sent.copy(regroup = GroupSamples.regroup.copy(isCheckInWaiting = true), link = RideLink.WAITING))
        assertTrue(isShown("Will be sent later"))
        ui = GroupSamples.none.copy(ride = sent.copy(regroup = GroupSamples.regroup.copy(isCheckInWaiting = true)))
        assertFalse("with a connection it is only a moment", isShown("Will be sent later"))
    }

    // So that TalkBack counts the choices.
    @Test
    fun theChoicesAreOneGroup() {
        val choices = SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup) and hasAnyDescendant(isSelectable())
        val (page, on) = GroupSamples.screens.getValue("regroup")
        show(page, on)
        compose.onNode(choices).assertExists()
        compose.onNode(choices and hasAnyDescendant(hasText("Pick on the map"))).assertDoesNotExist()
        ui = GroupSamples.screens.getValue("regroup: twice").first
        compose.onNode(choices).assertExists()
    }

    @Test
    fun aStopNeedsALeaderWhoHasStopped() {
        val (page, on) = GroupSamples.screens.getValue("regroup")
        show(page, on.copy(isMoving = true))
        assertTrue(isShown("when you have stopped"))
        assertFalse(isShown("Hill Cafe"))
        phone = on
        assertTrue(isShown("Hill Cafe"))
        ui = page.copy(ride = GroupSamples.waiting)
        assertEquals("only for the leader", GroupScreen.RIDE, ui.screen)
        assertFalse(isShown("Pick on the map"))
        compose.onNodeWithText("Regroup stop").assertDoesNotExist()
    }

    @Test
    fun aTapOnTheMapChoosesAPlaceOfTheRoute() {
        ui = GroupSamples.screens.getValue("regroup: map").first
        phone = GroupSamples.phone.copy(line = LinePlace(100.0, isOnLine = true))
        var pick: MapPick? = null
        val taps = actions.copy(onMapTap = { _, name, from -> calls += "tap $name from $from" })
        compose.setContent { RideHudAppTheme(true, AppSeed.EMERALD) { GroupRideScreens(ui, phone, taps, routeMap = { _, given, _ -> pick = given as MapPick? }) } }
        assertTrue(isShown("Tap a place on the route."))
        compose.runOnIdle { checkNotNull(pick).onTap(GroupSamples.fuel.place.point, "Ridge Road") }
        phone = phone.copy(line = LinePlace(0.0, isOnLine = false, leftAtMeters = 200.0))
        compose.runOnIdle { checkNotNull(pick).onTap(GroupSamples.fuel.place.point, "Ridge Road") }
        ui = GroupSamples.screens.getValue("regroup: not on the route").first
        assertTrue(isShown("That place is not on the route."))
        ui = GroupSamples.screens.getValue("regroup: not ahead").first
        assertTrue(isShown("A regroup stop must be ahead of you"))
        assertFalse(isShown("not on the route"))
        compose.onNodeWithText("Set", substring = true).assertDoesNotExist()
        ui = GroupSamples.screens.getValue("regroup: on the map").first
        press("Set Fuel station, Ridge Road")
        assertEquals(GroupSamples.fuel.place.point, pick?.chosen)
        assertEquals(listOf("tap Ridge Road from 100.0", "tap Ridge Road from 200.0", "set"), calls)
    }

    @Test
    fun everyoneSeesWhoHasCheckedIn() {
        val (page, on) = GroupSamples.screens.getValue("check-in")
        show(page, on)
        assertTrue(isShown("2 of 4 have checked in"))
        assertEquals("the rider and Ravi", 2, compose.onAllNodesWithText("Not checked in yet").fetchSemanticsNodes().size)
        press("I am here")
        ui = GroupSamples.screens.getValue("check-in: not sent").first
        assertTrue(isShown("Will be sent later"))
        compose.onNodeWithText("I am here").assertDoesNotExist()
        assertEquals(listOf("check in Hill Cafe"), calls)
    }

    @Test
    fun aCheckInFromFarAwayIsAskedAboutOnce() {
        val (page, on) = GroupSamples.screens.getValue("check-in")
        show(page, on.copy(position = farAway))
        press("I am here")
        assertEquals(emptyList<String>(), calls)
        assertTrue(isShown("from you in a straight line. Check in only when you are there."))
        compose.onNodeWithText("Not now").performClick()
        assertEquals(emptyList<String>(), calls)
        phone = on.copy(position = null)
        press("I am here")
        assertEquals("a phone without a position asks nothing", listOf("check in Hill Cafe"), calls)
    }

    @Test
    fun theGroupPageLeadsToTheStopAndOffersTheCheckInOnlyThere() {
        show(GroupSamples.waiting)
        press("Regroup at Hill Cafe")
        press("I am here")
        phone = GroupSamples.phone.copy(position = farAway)
        compose.onNodeWithText("I am here").assertDoesNotExist()
        ui = GroupSamples.none.copy(ride = GroupSamples.riding.copy(regroup = GroupSamples.regroup))
        press("Regroup stop")
        assertEquals(listOf("check-ins Hill Cafe", "check in Hill Cafe", "regroup from null"), calls)
        ui = GroupSamples.none.copy(ride = GroupSamples.leading)
        compose.onNodeWithText("Regroup stop").assertDoesNotExist()
    }

    @Test
    fun theLockHidesTheStopsAndTheNames() {
        for (name in listOf("regroup", "check-in", "regroup: on the map")) assertTrue(GroupSamples.screens.getValue(name).first.screen in setOf(GroupScreen.REGROUP, GroupScreen.CHECK_IN))
        show(GroupSamples.screens.getValue("check-in").first, GroupSamples.phone.copy(isLocked = true, isMoving = true))
        for (page in listOf("check-in", "regroup", "regroup: on the map")) {
            ui = GroupSamples.screens.getValue(page).first
            for (text in listOf("Asha", "Hill Cafe", "Fuel", "I am here", "Set ")) assertFalse("$page: $text", isShown(text))
            assertTrue(isShown("Close"))
        }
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
        ui = ui.copy(join = GroupSamples.join.copy(failure = RideFailure.OnOtherPhone(null, null)))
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
        assertEquals("the same question as everywhere", listOf("leave? true"), calls)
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
        assertTrue(isShown("To report this rider, do that first."))
        compose.onNodeWithText("Remove from ride").performClick()
        assertEquals(listOf("sweep 2 true", "hand over 2", "sweep 1 false", "remove 2"), calls)
    }

    // Reporting and blocking

    @Test
    fun everyRiderCanReportAndBlockEveryOtherOne() {
        show(GroupSamples.joined)
        press("Kiran")
        for (text in listOf("Make leader", "Remove from ride")) assertFalse(text, isShown(text))
        compose.onNodeWithText("Report rider").performClick()
        assertEquals("a report blocks nobody", listOf("report ride/1 Kiran"), calls)
        press("Kiran")
        compose.onNodeWithText("Block rider").performClick()
        assertEquals("asked first", 1, calls.size)
        assertTrue(isShown("Block Kiran?"))
        assertTrue(isShown("You can no longer join each other's group rides."))
        assertTrue(isShown("In this ride you still see each other until one of you leaves."))
        assertFalse("the row stays", isShown("do that first"))
        compose.onNodeWithText("Block rider").performClick()
        assertEquals("a block reports nobody", listOf("report ride/1 Kiran", "block 1"), calls)
        compose.onNodeWithText("Joel (you)").assert(hasNoClickAction())
    }

    @Test
    fun aRiderWhoHasLeftCanBeReportedAndBlocked() {
        show(GroupSamples.joined.copy(riders = GroupSamples.joined.riders + GroupSamples.gone))
        press("Ravi")
        assertTrue(isShown("Report rider"))
        compose.onNodeWithText("Block rider").performClick()
        assertTrue(isShown("Block Ravi?"))
    }

    @Test
    fun theLeaderIsToldThatTheTwoAreParted() {
        show(GroupSamples.leading)
        press("Joel")
        compose.onNodeWithText("Block rider").performClick()
        assertTrue(isShown("This rider is also removed from this ride."))
        assertTrue("they are gone from the list then", isShown("To report this rider, do that first."))
        compose.onNodeWithText("Block rider").performClick()
        press("Meera")
        compose.onNodeWithText("Report rider").performClick()
        press("Meera")
        compose.onNodeWithText("Block rider").performClick()
        assertTrue(isShown("The request to join is also declined."))
        assertTrue(isShown("To report this rider, do that first."))
        compose.onNodeWithText("Block rider").performClick()
        assertEquals(listOf("block 2", "report ride/5 Meera", "block 5"), calls)
    }

    @Test
    fun whoIsBlockedIsNotOfferedAgainAndTheRiderCanLeave() {
        show(GroupSamples.screens.getValue("lobby: rider, blocked").first)
        assertTrue(isShown("You have blocked Kiran."))
        compose.onAllNodesWithText("Leave group")[0].performScrollTo().performClick()
        assertEquals(listOf("leave? true"), calls)
        press("Kiran")
        assertTrue(isShown("Report rider"))
        assertFalse(isShown("Block rider"))
        ui = GroupSamples.none.copy(ride = GroupSamples.joined.copy(riders = GroupSamples.joined.riders.map { if (it.number == 1) it.copy(state = RideMemberState.LEFT) else it }), blocked = setOf(1))
        assertFalse("nothing is left to do", isShown("You have blocked"))
    }

    @Test
    fun aRideWithSomebodyBlockedLeadsToTheList() {
        show(GroupSamples.none.copy(join = GroupSamples.join.copy(step = JoinStep.Failed(RideFailure.HasBlocked))))
        assertTrue(isShown("Somebody you have blocked is in this ride."))
        press("Blocked riders")
        assertEquals(listOf("sign in"), calls)
    }

    @Test
    fun aBlockIsTakenBackAfterAQuestion() {
        var list by mutableStateOf(GroupSamples.blockedLists.getValue("nobody"))
        compose.setContent { RideHudAppTheme(true, AppSeed.EMERALD) { BlockedRidersSheet(list, { calls += "unblock $it" }, { calls += "again" }) { calls += "close" } } }
        assertTrue(isShown("You have not blocked anybody."))
        list = GroupSamples.blockedLists.getValue("riders")
        assertFalse(isShown("You have not blocked anybody."))
        assertTrue(isShown("Rider without a name"))
        compose.onNode(hasText("Ravi")).performClick()
        assertTrue(isShown("Unblock Ravi?"))
        assertEquals(emptyList<String>(), calls)
        compose.onAllNodesWithText("Unblock").filterToOne(hasNoClickAction().not() and hasText("Ravi").not()).performClick()
        list = GroupSamples.blockedLists.getValue("not taken back")
        assertTrue("the list stays", isShown("Ravi"))
        compose.onNodeWithText("Try again").performClick()
        assertEquals(listOf("unblock a", "again"), calls)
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
        press("Close")
        assertEquals(listOf("leave? true", "passenger", "close"), calls)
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

    @Test
    fun theLeaderSeesTheRouteAndItsStartBeforeSharingIt() {
        var drawn: SharedRoute? = null
        ui = GroupSamples.none.copy(create = GroupSamples.create)
        compose.setContent { RideHudAppTheme(true, AppSeed.EMERALD) { GroupRideScreens(ui, phone, actions, routeMap = { shared, _, _ -> drawn = shared }) } }
        assertTrue("how far the meeting point is from the rider", isShown("from you in a straight line"))
        press("See the route")
        ui = ui.copy(create = GroupSamples.create.copy(showsRoute = true))
        compose.waitForIdle()
        assertEquals(GroupSamples.shared, drawn)
        assertTrue(isShown("Meet at Town Gate"))
        compose.onNodeWithText("Create ride").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("route true", "back"), calls)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xhdpi")
    fun theMapOfTheRouteGetsAllThatAShortListLeaves() {
        fun routeWith(stops: Int) = GroupSamples.shared.copy(route = GroupSamples.shared.route.copy(stops = List(stops) { GroupSamples.shared.meetingPoint }))
        fun page(stops: Int) = GroupSamples.none.copy(create = GroupSamples.create.copy(showsRoute = true, plan = RidePlan.Ready(PlannedRide(routeWith(stops), ByteArray(0), usesBasicRouter = false))))
        ui = page(stops = 1)
        compose.setContent { RideHudAppTheme(true, AppSeed.EMERALD) { GroupRideScreens(ui, phone, actions, routeMap = { _, _, modifier -> Box(modifier.testTag("map")) }) } }
        val map = compose.onNodeWithTag("map")
        assertTrue("more than half of the page", map.getUnclippedBoundsInRoot().height > 400.dp)
        assertTrue("nothing is left empty under the list", compose.onNodeWithText("24.3 km").getUnclippedBoundsInRoot().bottom > 760.dp)
        ui = page(stops = 20)
        compose.waitForIdle()
        assertEquals("a long list takes half and scrolls", 400f, map.getUnclippedBoundsInRoot().bottom.value, 1f)
        compose.onNodeWithText("24.3 km").performScrollTo().assertIsDisplayed()
    }

    private fun showMeeting(name: String, change: (MeetingDraft) -> MeetingDraft = { it }) {
        val (page, on) = GroupSamples.screens.getValue("create: $name")
        show(page.copy(create = page.create?.copy(meeting = page.create?.meeting?.let(change))), on)
    }

    @Test
    fun aMeetingPointIsCheckedFirstAndTakenWithTheButton() {
        showMeeting("meeting point, nothing chosen")
        compose.onNodeWithText("Choose meeting point").assertIsNotEnabled()
        assertTrue(isShown("Fuel, tea and food along your route"))
        assertTrue("the type, the area and the distance", isShown("Cafe, Temple Junction - "))
        press("Station Tea Stall")
        assertEquals(listOf("check Station Tea Stall"), calls)
        ui = GroupSamples.screens.getValue("create: meeting point").first
        compose.onNode(hasText("Station Tea Stall") and isSelectable()).assertIsSelected()
        compose.onNode(hasText("Hilltop Petrol") and isSelectable()).assertIsNotSelected()
        assertFalse(isShown("close to you or to your home"))
        compose.onNodeWithText("Meet at Station Tea Stall").assertIsEnabled().performClick()
        assertEquals("meet", calls.last())
    }

    @Test
    fun theMapToChooseOnShowsTheSuggestionsAndSaysWhatIsTapped() {
        showMeeting("meeting point")
        val choice = looks.last() as MapChoice
        assertEquals(GroupSamples.choosing.suggested?.map { it.point }, choice.pins)
        assertEquals(GroupSamples.tea.point, choice.chosen)
        assertEquals(GroupSamples.shared.route.geometry, choice.line)
        compose.runOnIdle { choice.onTap(MapTap(GroupSamples.gate.point, roadName = "Ridge Road")) }
        assertEquals(listOf("tap Ridge Road"), calls)
        ui = GroupSamples.screens.getValue("create: meeting point on the map").first
        assertTrue(isShown("Chosen place"))
        assertTrue(isShown("No offline map here"))
        assertTrue("it is where the leader is", isShown("close to you or to your home"))
        compose.onNodeWithText("Meet at Hill Cafe").assertIsEnabled()
    }

    @Test
    fun aPlaceNearHomeIsWarnedAboutAlsoWithoutALocation() {
        showMeeting("meeting point")
        ui = ui.copy(create = ui.create?.copy(home = GroupSamples.tea.point))
        phone = phone.copy(position = null)
        assertTrue(isShown("close to you or to your home"))
        assertFalse("no distance", isShown(" km"))
    }

    @Test
    fun theSearchOpensWithItsFieldAndCoversThePage() {
        showMeeting("meeting point")
        compose.onNodeWithText("Search your offline maps").performClick()
        assertEquals(listOf("search ''"), calls)
        ui = GroupSamples.screens.getValue("create: found").first
        compose.waitForIdle()
        compose.onNodeWithText("Highway Mess").assertDoesNotExist()
        compose.onNodeWithText("Meet at Station Tea Stall").assertDoesNotExist()
        assertEquals("both with the same name", 2, compose.onAllNodesWithText("Station Tea Stall").fetchSemanticsNodes().size)
        assertTrue(isShown("Cafe, North Gate"))
        compose.onAllNodesWithText("Station Tea Stall")[1].performClick()
        assertEquals("check Station Tea Stall", calls.last())
        ui = GroupSamples.screens.getValue("create: nothing found").first
        assertTrue(isShown("Nothing found in your offline maps"))
    }

    @Test
    fun withoutAMapThePageOffersOne() {
        showMeeting("meeting point without a map")
        assertTrue(isShown("Download the map of this area to see places here."))
        assertTrue(isShown("Manage maps"))
        assertFalse(isShown("Fuel, tea and food"))
        assertTrue("the saved places stay", isShown("Lake View"))
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun theMapToChooseOnKeepsItsHeight() {
        ui = GroupSamples.screens.getValue("create: meeting point, nothing chosen").first
        compose.setContent { RideHudAppTheme(true, AppSeed.EMERALD) { GroupRideScreens(ui, phone, actions, routeMap = { _, _, modifier -> Box(modifier.testTag("map")) }) } }
        fun height() = compose.onNodeWithTag("map").getUnclippedBoundsInRoot().height
        val before = height()
        assertTrue("$before", before > 200.dp)
        ui = GroupSamples.screens.getValue("create: meeting point on the map").first
        assertEquals("also with a warning", before, height())
        compose.onNodeWithText("Meet at Hill Cafe").assertIsDisplayed()
    }

    @Test
    fun theMapToChooseOnIsLeftOutWhenTheListNeedsTheRoom() {
        assertTrue(meetingMapHeight(740.dp, 1f) != null)
        assertTrue(meetingMapHeight(640.dp, 1f) != null)
        assertEquals("very large text on a small phone", null, meetingMapHeight(640.dp, 2f))
        assertEquals("sideways", null, meetingMapHeight(360.dp, 1f))
    }

    // The arrow itself has no text, but it moves the badge away from the edge.
    @Test
    fun theRowsOfTheLeaderAndTheSweepShowThatTheyOpen() {
        fun badgeEnd(role: String) = compose.onAllNodesWithText(role, useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot().right
        fun seenBy(number: Int) = GroupSamples.none.copy(ride = GroupSamples.joined.copy(riders = GroupSamples.joined.riders.map { it.copy(isSelf = it.number == number) }))
        show(GroupSamples.none)
        for ((role, number) in listOf("Leader" to 0, "Sweep" to 1)) {
            ui = seenBy(number)
            compose.waitForIdle()
            val withoutArrow = badgeEnd(role)
            ui = seenBy(2)
            compose.waitForIdle()
            assertTrue(role, badgeEnd(role) <= withoutArrow - 18.dp)
        }
    }

    @Test
    fun aRefusedFormOffersWhatHelps() {
        show(GroupSamples.none.copy(create = GroupSamples.create.copy(failure = RideFailure.SubscriptionRequired)))
        press("See plans")
        ui = ui.copy(create = GroupSamples.create.copy(failure = RideFailure.SignInAgain))
        press("Sign in")
        ui = GroupSamples.none.copy(join = GroupSamples.join.copy(failure = RideFailure.SignInAgain))
        press("Sign in")
        assertEquals(listOf("plans", "sign in", "sign in"), calls)
    }

    @Test
    fun aTripThatCannotBeSharedOffersNoLink() {
        show(GroupSamples.none.copy(create = GroupSamples.create, mayLead = false))
        compose.onNodeWithText("Share the trip as a link instead").assertExists()
        ui = ui.copy(create = GroupSamples.create.copy(trip = GroupSamples.trip.copy(ownPositions = setOf(GroupSamples.lake.point))))
        compose.onNodeWithText("Share the trip as a link instead").assertDoesNotExist()
    }

    @Test
    fun theLeadersButtonsAreOffWhileACommandRuns() {
        show(GroupSamples.leading)
        press("Joel")
        ui = ui.copy(isBusy = true)
        for (row in listOf("Make sweep", "Make leader", "Remove from ride")) compose.onNodeWithText(row).performClick()
        assertTrue(isShown("Sending"))
        ui = GroupSamples.none.copy(ride = GroupSamples.riding, isOpen = false, asksToLeave = true, isBusy = true)
        compose.onNodeWithText("End the ride for everyone").assertIsNotEnabled()
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun theQuestionAboutEndingForAllClosesWhenItNoLongerFits() {
        val asks = GroupSamples.none.copy(ride = GroupSamples.riding, isOpen = false, asksToLeave = true)
        val still = GroupSamples.phone
        val noLeader = GroupSamples.riding.copy(riders = listOf(GroupSamples.asha.copy(role = RideRole.RIDER), GroupSamples.kiran.copy(role = RideRole.LEADER)))
        val alone = GroupSamples.riding.copy(riders = listOf(GroupSamples.asha, GroupSamples.joel.copy(state = RideMemberState.LEFT)))
        show(asks)
        for ((later, on) in listOf(asks to still.copy(isMoving = true), asks.copy(ride = noLeader) to still, asks.copy(ride = alone) to still)) {
            compose.onNodeWithText("End the ride for everyone").performClick()
            assertTrue(isShown("This cannot be undone"))
            ui = later
            phone = on
            compose.waitForIdle()
            assertFalse(isShown("This cannot be undone"))
            ui = asks
            phone = still
            compose.waitForIdle()
            assertFalse("it does not come back by itself", isShown("This cannot be undone"))
        }
    }

    @Test
    fun questionsAboutARiderCloseWhenTheyNoLongerFit() {
        val lobby = GroupSamples.leading.copy(guests = emptyList())
        fun joelIs(state: RideMemberState) = lobby.copy(riders = lobby.riders.map { if (it.number == 2) it.copy(state = state, name = it.name.takeIf { state != RideMemberState.REMOVED }) else it })
        val notLeading = lobby.copy(riders = lobby.riders.map { if (it.isSelf) it.copy(role = RideRole.RIDER) else it })
        show(lobby)
        fun closes(question: String, vararg later: GroupRideState.InRide, open: () -> Unit) = later.forEach { ride ->
            open()
            assertTrue(question, isShown(question))
            ui = ui.copy(ride = ride)
            compose.waitForIdle()
            assertFalse(question, isShown(question))
            ui = ui.copy(ride = lobby)
            compose.waitForIdle()
            assertFalse("$question comes back", isShown(question))
        }
        closes("This is Kiran now", joelIs(RideMemberState.REMOVED)) { press("Joel") }
        closes("Make Joel the leader?", joelIs(RideMemberState.LEFT), joelIs(RideMemberState.REMOVED), notLeading) {
            press("Joel")
            compose.onNodeWithText("Make leader").performClick()
        }
        closes("cannot join this ride again", joelIs(RideMemberState.REMOVED), notLeading) {
            press("Joel")
            compose.onNodeWithText("Remove from ride").performClick()
        }
        closes("Block Joel?", joelIs(RideMemberState.REMOVED)) {
            press("Joel")
            compose.onNodeWithText("Block rider").performClick()
        }
        closes("Each rider then starts", lobby.copy(phase = RidePhase.RIDING), notLeading) { press("Start ride") }
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun whoLosesTheLeadKeepsOnlyWhatEveryRiderHas() {
        show(GroupSamples.leading)
        press("Joel")
        ui = ui.copy(ride = GroupSamples.leading.copy(riders = GroupSamples.leading.riders.map { if (it.isSelf) it.copy(role = RideRole.RIDER) else it }))
        for (text in listOf("Make sweep", "Make leader", "Remove from ride")) assertFalse(text, isShown(text))
        for (text in listOf("Report rider", "Block rider")) assertTrue(text, isShown(text))
    }

    @Test
    fun theLeadersButtonSaysThatItAlsoEndsTheRide() {
        show(GroupSamples.leading)
        press("Leave or end the ride")
        ui = ui.copy(ride = GroupSamples.leading.copy(riders = listOf(GroupSamples.asha)))
        press("Leave group")
        ui = ui.copy(ride = GroupSamples.leading, showsInvite = true)
        press("Open my ride")
        assertEquals(listOf("leave? true", "leave? true", "back"), calls)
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
