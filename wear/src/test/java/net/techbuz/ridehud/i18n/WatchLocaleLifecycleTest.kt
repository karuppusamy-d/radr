package net.techbuz.ridehud.i18n

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class, qualifiers = "en-rUS")
class WatchLocaleLifecycleTest {
    @Test
    fun offlineWatchFollowsSystemAcrossRecreation() {
        val app = RuntimeEnvironment.getApplication()
        val previous = WatchLocales.wrapContext(app)
        WatchLocales.syncFromSystem(previous)
        RuntimeEnvironment.setQualifiers("de-rDE")
        WatchLocales.syncFromSystem(previous)
        val recreated = WatchLocales.wrapContext(app)
        assertEquals("de", recreated.resources.configuration.locales[0].language)
        assertEquals("de", WatchLocales.effectiveLocale(previous).language)
    }

    @Test
    fun clearingPhoneOverrideRestoresCurrentWatchLanguage() {
        val app = RuntimeEnvironment.getApplication()
        WatchLocales.syncFromSystem(app)
        WatchLocales.applyFromPhone(app, "ja")
        val service = WatchLocales.wrapContext(app)
        RuntimeEnvironment.setQualifiers("fr-rFR")
        assertEquals("ja", WatchLocales.effectiveLocale(service).language)
        WatchLocales.applyFromPhone(app, null)
        assertEquals("fr", WatchLocales.localizedContext(service).resources.configuration.locales[0].language)
    }
}
