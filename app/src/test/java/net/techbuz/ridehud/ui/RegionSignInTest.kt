package net.techbuz.ridehud.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class RegionSignInTest {
    @get:Rule
    val compose = createComposeRule()

    private var signedIn by mutableStateOf(false)
    private var onSignInScreen by mutableStateOf(false)
    private val started = mutableListOf<Pair<List<String>, String?>>()
    private lateinit var signIn: RegionSignIn
    private val asked = listOf("in-karnataka", "in-goa")

    private fun open(): StateRestorationTester = StateRestorationTester(compose).also { phone ->
        phone.setContent { signIn = rememberRegionSignIn(signedIn, onSignInScreen) { ids, routeId -> started += ids to routeId } }
        compose.runOnIdle { signIn.ask(asked, "north") }
        compose.runOnIdle { assertTrue(signIn.isAsking) }
    }

    private fun goToSignIn() = compose.runOnIdle {
        onSignInScreen = true
        signIn.isAsking = false
    }

    @Test
    fun everyRegionStartsOnceAfterSigningIn() {
        val phone = open()
        goToSignIn()
        phone.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertEquals(asked, signIn.regionIds) }
        assertEquals(emptyList<Pair<List<String>, String?>>(), started)
        compose.runOnIdle { signedIn = true }
        compose.runOnIdle { assertEquals(listOf(asked to "north"), started) }
        compose.runOnIdle { assertFalse(signIn.isAsking) }
    }

    @Test
    fun leavingTheSignInScreenDropsThemAll() {
        open()
        goToSignIn()
        compose.runOnIdle { onSignInScreen = false }
        compose.runOnIdle { assertEquals(emptyList<String>(), signIn.regionIds) }
        compose.runOnIdle { signedIn = true }
        compose.runOnIdle { assertEquals(emptyList<Pair<List<String>, String?>>(), started) }
    }

    @Test
    fun closingTheQuestionDropsThemAll() {
        open()
        compose.runOnIdle { signIn.isAsking = false }
        compose.runOnIdle { assertEquals(emptyList<String>(), signIn.regionIds) }
    }
}
