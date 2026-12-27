package net.techbuz.ridehud.navigation

import android.app.Application
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import net.techbuz.ridehud.core.protocol.UnitSystem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowTextToSpeech
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HelmetAudioTestTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val engine get() = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())

    @Before
    fun noVoicesYet() = ShadowTextToSpeech.reset()

    private fun TestScope.start(): HelmetAudioTest = HelmetAudioTest(backgroundScope).also {
        it.play(app, UnitSystem.METRIC)
        runCurrent()
    }

    private fun TestScope.finishSpeaking() {
        ShadowLooper.idleMainLooper()
        runCurrent()
    }

    @Test
    fun speaksOneDirectionInRiderUnitsAndLetsGoOfTheEngine() = runTest {
        ShadowTextToSpeech.addLanguageAvailability(Locale.US)
        val test = start()
        assertEquals(AudioTestState.PLAYING, test.state.value)

        val used = engine
        used.onInitListener.onInit(TextToSpeech.SUCCESS)
        runCurrent()
        assertEquals("In 300 meters, turn right.", used.lastSpokenText)
        finishSpeaking()

        assertEquals(AudioTestState.PLAYED, test.state.value)
        assertTrue(used.isShutdown)
    }

    @Test
    fun tellsTheRiderWhenTheEngineFailsToStart() = runTest {
        val test = start()
        engine.onInitListener.onInit(TextToSpeech.ERROR)
        runCurrent()

        assertEquals(AudioTestState.UNAVAILABLE, test.state.value)
        assertTrue(engine.isShutdown)
    }

    @Test
    fun anEngineThatNeverAnswersCountsAsUnavailable() = runTest {
        val test = start()
        advanceTimeBy(HelmetAudioTest.ENGINE_TIMEOUT_MS + 1)
        runCurrent()

        assertEquals(AudioTestState.UNAVAILABLE, test.state.value)
        assertTrue(engine.isShutdown)
    }

    @Test
    fun anEngineWithoutAnyUsableVoiceIsUnavailable() = runTest {
        val test = start()
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        runCurrent()

        assertEquals(AudioTestState.UNAVAILABLE, test.state.value)
        assertNull(engine.lastSpokenText)
    }

    @Test
    @Config(qualifiers = "de")
    fun saysWhenItFellBackToEnglish() = runTest {
        ShadowTextToSpeech.addLanguageAvailability(Locale.US)
        val test = start()
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        runCurrent()
        finishSpeaking()

        assertEquals(AudioTestState.PLAYED_IN_ENGLISH, test.state.value)
    }

    @Test
    fun stoppingSilencesTheSampleAndAllowsAnother() = runTest {
        ShadowTextToSpeech.addLanguageAvailability(Locale.US)
        val test = start()
        val first = engine
        test.stop()
        runCurrent()
        assertEquals(AudioTestState.IDLE, test.state.value)
        assertTrue(first.isShutdown)

        test.play(app, UnitSystem.IMPERIAL)
        runCurrent()
        assertFalse(engine.isShutdown)
        engine.onInitListener.onInit(TextToSpeech.SUCCESS)
        runCurrent()
        assertEquals("In 950 feet, turn right.", engine.lastSpokenText)
    }
}
