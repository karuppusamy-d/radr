package net.techbuz.ridehud.i18n

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.res.Resources
import android.os.LocaleList
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.navigation.SqliteGeocoder
import net.techbuz.ridehud.data.settings.RideHudPreferencesRepository
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.offline.valhalla.LatLon
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = Application::class, qualifiers = "en-rUS")
class LocaleLifecycleTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test
    fun clearingOverrideUsesLanguageChangedDuringOverride() {
        AppLocales.syncFromSystem(app)
        AppLocales.apply(app, AppLanguage.GERMAN)
        RuntimeEnvironment.setQualifiers("fr-rFR")
        AppLocales.syncFromSystem(app)
        assertEquals("de", AppLocales.effectiveLocale(app).language)
        AppLocales.apply(app, AppLanguage.SYSTEM)
        assertEquals("fr", AppLocales.effectiveLocale(app).language)
        assertEquals("Retour", AppLocales.wrapContext(app).getString(R.string.common_back))
    }

    @Test
    fun oldServiceCannotRestoreItsPreviousLanguage() {
        AppLocales.syncFromSystem(app)
        AppLocales.apply(app, AppLanguage.GERMAN)
        val service = AppLocales.wrapContext(app)
        AppLocales.apply(app, AppLanguage.SYSTEM)
        AppLocales.syncFromSystem(service)
        assertEquals("en", AppLocales.effectiveLocale(service).language)
        assertEquals("Back", AppLocales.localizedContext(service).getString(R.string.common_back))
    }

    @Test
    fun changingLanguageKeepsRegionBasedDistanceUnits() = runBlocking {
        AppLocales.syncFromSystem(app)
        val settings = RideHudPreferencesRepository(app)
        assertEquals(UnitSystem.IMPERIAL, settings.settings.first().unitSystem)
        AppLocales.apply(app, AppLanguage.GERMAN)
        assertEquals(UnitSystem.IMPERIAL, settings.settings.first().unitSystem)
        settings.setUnitSystem(UnitSystem.METRIC)
        assertEquals(UnitSystem.METRIC, settings.settings.first().unitSystem)
    }

    @Test
    @Config(sdk = [36], qualifiers = "pt-rBR")
    fun unsupportedSystemLanguageUsesEnglishForSpeechAndText() {
        assertEquals("Back", app.getString(R.string.common_back))
        assertEquals(Locale.US, AppLocales.effectiveLocale(app))
    }

    @Test
    @Config(sdk = [36], qualifiers = "pl-rPL")
    fun englishSpeechFallbackPreservesLocalPlaceNames() {
        val place = PlaceSearchResult(
            id = 1L,
            name = "Warszawa",
            nameEn = "Warsaw",
            category = "place",
            kind = "city",
            location = LatLon(52.23, 21.01),
            context = null,
            isGenericName = false,
            importance = 1.0,
            distanceMeters = null,
            score = 1.0,
        )
        assertEquals(Locale.US, AppLocales.effectiveLocale(app))
        assertEquals("Warszawa", SqliteGeocoder.toSearchResult(app, place).title)
        AppLocales.apply(app, AppLanguage.ENGLISH)
        assertEquals("Warsaw", SqliteGeocoder.toSearchResult(app, place).title)
    }

    @Test
    @Config(sdk = [36], qualifiers = "b+hi+Latn+IN")
    fun unsupportedHindiScriptMatchesEnglishFallbackText() {
        assertEquals("Back", app.getString(R.string.common_back))
        assertEquals(Locale.US, AppLocales.effectiveLocale(app))
    }

    @Test
    fun speechUsesSupportedSecondLanguage() {
        val config = Resources.getSystem().configuration
        val original = config.locales
        try {
            config.setLocales(LocaleList.forLanguageTags("pt-BR,de-DE"))
            assertEquals(Locale.GERMANY, AppLocales.effectiveLocale(app))
        } finally {
            config.setLocales(original)
        }
    }

    @Test
    @Config(sdk = [36])
    fun platformInheritsLegacyLanguageOnlyOnce() {
        val manager = app.getSystemService(LocaleManager::class.java)!!
        val prefs = app.getSharedPreferences("ridehud_locale", Context.MODE_PRIVATE)
        prefs.edit().putString("language_tag", "ta").commit()
        AppLocales.syncFromSystem(app)
        assertEquals("ta", manager.applicationLocales.toLanguageTags())
        assertEquals("ta", AppLocales.overrideTag.value)
        manager.applicationLocales = LocaleList.getEmptyLocaleList()
        AppLocales.syncFromSystem(app)
        assertNull(AppLocales.overrideTag.value)
    }

    @Test
    @Config(sdk = [36])
    fun platformChoiceWinsOverStaleLegacyLanguage() {
        val manager = app.getSystemService(LocaleManager::class.java)!!
        manager.applicationLocales = LocaleList.forLanguageTags("ja")
        val prefs = app.getSharedPreferences("ridehud_locale", Context.MODE_PRIVATE)
        prefs.edit().putString("language_tag", "de").commit()
        AppLocales.syncFromSystem(app)
        assertEquals("ja", AppLocales.overrideTag.value)
        assertNull(prefs.getString("language_tag", null))
    }
}
