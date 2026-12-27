package net.techbuz.ridehud.ui

import android.os.Looper
import net.techbuz.ridehud.navigation.TestRadrApplication
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = TestRadrApplication::class)
class SaveThemeTest {
    private val app get() = RuntimeEnvironment.getApplication() as TestRadrApplication
    private val themes get() = runBlocking { app.container.themeStudioRepository.state.first().customThemes }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out" }
            Thread.sleep(5)
        }
    }

    @Test
    fun theEditorHearsOnlyOfASaveThatWorked() {
        val screen = RadrAppViewModel(app)
        var closed = 0
        // This theme was deleted while its colours were being edited, so the save has nowhere to go.
        screen.saveThemeChanges(ThemeCatalog.DEFAULT.copy(id = "CUSTOM_GONE", label = "Gone")) { closed += 10 }
        screen.saveNewTheme(ThemeCatalog.DEFAULT, "Night rain", null) { closed += 1 }
        await { closed > 0 && themes.isNotEmpty() }
        assertEquals(1, closed)
        runBlocking { themes.forEach { app.container.themeStudioRepository.deleteCustom(it.id) } }
    }
}
