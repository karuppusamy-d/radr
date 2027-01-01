package net.techbuz.ridehud.ui.saved

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import net.techbuz.ridehud.data.ridelog.RideLogEntry
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.UnitSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h1500dp-xhdpi", application = android.app.Application::class)
class SavedScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val actions = SavedActions({}, {}, {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {})
    private val ride = RideLogEntry("r", 0L, 3_600_000L, 42_000, 3_600, RiderProfile.MOTORCYCLE, "Beach")

    @Test
    fun aRideAndItsNotesCannotBeDeletedWhileMoving() {
        var locked by mutableStateOf(false)
        compose.setContent {
            SavedScreen(SavedTab.RIDES, emptyList(), emptyList(), null, null, listOf(ride), UnitSystem.METRIC, "", actions, PaddingValues(), locked = locked)
        }
        compose.onNodeWithContentDescription("Delete ride").assertIsEnabled()
        locked = true
        compose.onNodeWithContentDescription("Delete ride").assertIsNotEnabled()
    }

    @Test
    fun deletingARideWithNotesOrTagsAsksFirst() {
        val rides = listOf(ride, ride.copy(id = "note", note = "Wet road"), ride.copy(id = "tag", tags = listOf("Rain")))
        val removed = mutableListOf<String>()
        var locked by mutableStateOf(false)
        compose.setContent {
            SavedScreen(SavedTab.RIDES, emptyList(), emptyList(), null, null, rides, UnitSystem.METRIC, "", actions.copy(onRemoveRide = { removed += it }), PaddingValues(), locked = locked)
        }
        fun pressDelete(index: Int) = compose.onAllNodesWithContentDescription("Delete ride")[index].performClick()

        pressDelete(0)
        assertEquals(listOf("r"), removed)

        for ((index, id) in listOf(1 to "note", 2 to "tag")) {
            removed.clear()
            pressDelete(index)
            assertEquals(emptyList<String>(), removed)
            compose.onNodeWithText("Cancel").performClick()
            assertEquals(emptyList<String>(), removed)
            pressDelete(index)
            compose.onNodeWithText("Delete").performClick()
            assertEquals(listOf(id), removed)
        }

        // The question closes when the rider sets off.
        pressDelete(1)
        compose.onNodeWithText("Delete").assertExists()
        locked = true
        compose.onNodeWithText("Delete").assertDoesNotExist()
    }

    @Test
    fun anUnsavedNoteSurvivesALookAtAnotherTab() {
        var onSavedTab by mutableStateOf(true)
        var draft by mutableStateOf<JournalDraft?>(null)
        compose.setContent {
            if (onSavedTab) SavedScreen(SavedTab.RIDES, emptyList(), emptyList(), null, null, listOf(ride), UnitSystem.METRIC, "", actions.copy(onJournalDraft = { draft = it }), PaddingValues(), journalDraft = draft)
        }
        compose.onNodeWithText("Beach").performClick()
        compose.onNodeWithText("Notes").performTextInput("Wet road")
        onSavedTab = false
        compose.waitForIdle()
        onSavedTab = true
        compose.onNodeWithText("Wet road").assertExists()

        // Going back still asks, because the note was never saved.
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Keep editing").performClick()
        assertEquals("Wet road", draft?.note)
    }

    @Test
    fun textTypedWhileANoteIsSavingStaysOpen() {
        var rides by mutableStateOf(listOf(ride))
        var draft by mutableStateOf<JournalDraft?>(null)
        var saving: JournalDraft? = null
        fun finishSaving() {
            val saved = checkNotNull(saving)
            rides = listOf(ride.copy(note = saved.note))
            draft = draft.afterSaving(saved)
        }
        compose.setContent {
            SavedScreen(SavedTab.RIDES, emptyList(), emptyList(), null, null, rides, UnitSystem.METRIC, "", actions.copy(onJournalDraft = { draft = it }, onSaveJournal = { saving = it }), PaddingValues(), journalDraft = draft)
        }
        compose.onNodeWithText("Beach").performClick()
        compose.onNodeWithText("Notes").performTextInput("Wet road")
        compose.onNodeWithText("Save journal").performScrollTo().performClick()
        compose.onNodeWithText("Wet road").performTextReplacement("Wet road, slow down")
        finishSaving()
        compose.onNodeWithText("Wet road, slow down").assertExists()

        compose.onNodeWithText("Save journal").performScrollTo().performClick()
        finishSaving()
        compose.onNodeWithText("Notes").assertDoesNotExist()
        assertEquals("Wet road, slow down", rides.single().note)
    }

    @Test
    fun aDraftSurvivesTheAppBeingClosedByAndroid() {
        val scope = SaverScope { true }
        for (draft in listOf(null, JournalDraft("r", "", emptyList()), JournalDraft("r", "Wet", listOf("Rain", "Hills"), "co"))) {
            assertEquals(draft, with(JournalDraft.Saver) { scope.save(draft) }?.let(JournalDraft.Saver::restore))
        }
        assertFalse(JournalDraft.of(ride).changes(ride))
        assertTrue(JournalDraft.of(ride).copy(typedTag = "rain").changes(ride))
    }
}
