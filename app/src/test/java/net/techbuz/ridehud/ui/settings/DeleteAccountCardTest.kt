package net.techbuz.ridehud.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import net.techbuz.ridehud.data.account.AccountState
import net.techbuz.ridehud.data.settings.AppSeed
import net.techbuz.ridehud.ui.PasswordResetUiState
import net.techbuz.ridehud.ui.theme.RideHudAppTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h2600dp-xhdpi", application = android.app.Application::class)
class DeleteAccountCardTest {
    @get:Rule
    val compose = createComposeRule()

    private val signedIn = AccountState(
        uid = "uid-1", email = "asha@example.com", isSignedIn = true, firebaseConfigured = true, googleSignInConfigured = true,
    )
    private val calls = mutableListOf<String>()
    private var account by mutableStateOf(signedIn)
    private var busy by mutableStateOf(false)
    private val actions = AccountActions(
        {}, { _, _ -> }, { _, _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {},
        onDeleteAccount = { calls += "delete $it" },
        onDeleteAccountWithGoogle = { calls += "google" },
        onClearStatus = { calls += "clear" },
        {}, {}, { _, _ -> },
    )

    private fun open() {
        compose.setContent {
            RideHudAppTheme(dark = true, seed = AppSeed.EMERALD) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AccountScreen(account, null, PasswordResetUiState(), emptyMap(), null, true, busy, actions)
                }
            }
        }
        delete().performClick()
        calls.clear()
    }

    private fun delete() = compose.onNodeWithText("Delete account")
    private fun password() = compose.onNode(hasSetTextAction())

    @Test
    fun onlyTheButtonDeletesAndOnlyWithAPassword() {
        open()
        delete().assertIsNotEnabled()
        password().performTextInput("secret1")
        password().performImeAction()
        assertEquals(emptyList<String>(), calls)
        delete().assertIsEnabled().performClick()
        assertEquals(listOf("delete secret1"), calls)
    }

    @Test
    fun nothingCanBeTappedTwice() {
        open()
        password().performTextInput("secret1")
        busy = true
        compose.waitForIdle()
        delete().assertIsNotEnabled()
        compose.onNodeWithText("Cancel").assertIsNotEnabled()
    }

    @Test
    fun aLaterSignInDoesNotOpenItAgain() {
        open()
        account = AccountState(isGuest = true, firebaseConfigured = true, googleSignInConfigured = true)
        compose.waitForIdle()
        account = signedIn
        compose.waitForIdle()
        // The list item, which opens the card, and no password field.
        delete().assertExists()
        password().assertDoesNotExist()
    }

    @Test
    fun cancelGoesBack() {
        open()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("clear"), calls)
        password().assertDoesNotExist()
    }
}
