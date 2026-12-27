package net.techbuz.ridehud.ui.upgrade

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import net.techbuz.ridehud.data.entitlement.DistributionChannel
import net.techbuz.ridehud.data.entitlement.EntitlementState
import net.techbuz.ridehud.data.entitlement.RadrTier
import net.techbuz.ridehud.data.settings.RadrPreferencesRepository
import net.techbuz.ridehud.data.settings.RadrSettings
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

    private val free = EntitlementState(RadrTier.FREE, DistributionChannel.PLAY, billingAvailable = true)

    private fun asks(access: EntitlementState = free, settings: RadrSettings = RadrSettings(), loaded: Boolean = true, riding: Boolean = false, askedAlready: Boolean = false) =
        mayAskForSupport(access, settings, loaded, riding, askedAlready)

    @Test
    fun onlyAParkedFreeRiderOfTheStoreBuildIsAsked() {
        assertTrue(asks())
        assertFalse("during a ride", asks(riding = true))
        assertFalse("before the saved answer is known", asks(loaded = false))
        assertFalse("twice before the app is opened again", asks(askedAlready = true))
        assertFalse("without a store", asks(free.copy(channel = DistributionChannel.FOSS, billingAvailable = false)))
        assertFalse(asks(free.copy(tier = RadrTier.PRO_LIFETIME)))
        assertFalse(asks(free.copy(tier = RadrTier.PRO_SUBSCRIPTION)))
    }

    @Test
    fun continuingFreeHereOrInThemeStudioAnswersForGood() {
        assertFalse(asks(settings = RadrSettings(supportPromptAnswered = true)))
        assertFalse(asks(settings = RadrSettings(studioHonorUnlocked = true)))
    }

    @Test
    fun theAnswerIsKeptAndDoesNotOpenThemeStudio() = runTest {
        val repo = RadrPreferencesRepository(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "support.preferences_pb") })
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
