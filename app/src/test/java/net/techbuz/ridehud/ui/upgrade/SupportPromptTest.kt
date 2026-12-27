package net.techbuz.ridehud.ui.upgrade

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RideHudTier
import net.techbuz.ridehud.data.settings.RideHudPreferencesRepository
import net.techbuz.ridehud.data.settings.RideHudSettings
import net.techbuz.ridehud.ui.isBlockingUiOpen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SupportPromptTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val free = EntitlementState(RideHudTier.FREE, DistributionChannel.PLAY, billingAvailable = true)

    private fun asks(access: EntitlementState = free, settings: RideHudSettings = RideHudSettings(), loaded: Boolean = true, riding: Boolean = false, askedAlready: Boolean = false) =
        mayAskForSupport(access, settings, loaded, riding, askedAlready)

    @Test
    fun onlyAParkedFreeRiderOfTheStoreBuildIsAsked() {
        assertTrue(asks())
        assertFalse("during a ride", asks(riding = true))
        assertFalse("before the saved answer is known", asks(loaded = false))
        assertFalse("twice before the app is opened again", asks(askedAlready = true))
        assertFalse("without a store", asks(free.copy(channel = DistributionChannel.FOSS, billingAvailable = false)))
        assertFalse(asks(free.copy(tier = RideHudTier.PRO_LIFETIME)))
        assertFalse(asks(free.copy(tier = RideHudTier.PRO_SUBSCRIPTION)))
    }

    @Test
    fun continuingFreeHereOrInThemeStudioAnswersForGood() {
        assertFalse(asks(settings = RideHudSettings(supportPromptAnswered = true)))
        assertFalse(asks(settings = RideHudSettings(studioHonorUnlocked = true)))
    }

    @Test
    fun theAnswerIsKeptAndDoesNotOpenThemeStudio() = runTest {
        val repo = RideHudPreferencesRepository(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "support.preferences_pb") })
        assertFalse(repo.settings.first().supportPromptAnswered)
        repo.setSupportPromptAnswered()

        val after = repo.settings.first()
        assertTrue(after.supportPromptAnswered)
        assertFalse(after.studioHonorUnlocked)
        assertFalse(free.canEnterStudio(after.studioHonorUnlocked))
    }

    @Test
    fun theOpenPopupCountsAsBlockingUi() = assertTrue(isBlockingUiOpen(showSupportPrompt = true))
}
