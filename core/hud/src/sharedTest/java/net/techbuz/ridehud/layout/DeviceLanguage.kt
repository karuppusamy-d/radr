package net.techbuz.ridehud.layout

import android.app.LocaleManager
import android.content.Context
import android.graphics.Bitmap
import android.os.LocaleList
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource
import java.io.File

// Runs the app in one language, the way the system's own language setting does.
internal class DeviceLanguage(private val tag: String) : ExternalResource() {
    private val locales get() = context.getSystemService(LocaleManager::class.java)

    override fun before() {
        locales.applicationLocales = LocaleList.forLanguageTags(tag)
    }

    override fun after() {
        locales.applicationLocales = LocaleList.getEmptyLocaleList()
    }
}

// Pictures for a person to look at, only when asked for with the runner argument "pictures true".
internal fun takePicture(language: String, name: String) {
    if (InstrumentationRegistry.getArguments().getString("pictures") != "true") return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val folder = File(context.getExternalFilesDir(null), "layouts/$language").apply { mkdirs() }
    // The screen shows a frame a moment after Compose has drawn it.
    SystemClock.sleep(150)
    val picture = instrumentation.uiAutomation.takeScreenshot() ?: return
    File(folder, name.replace(Regex("[^A-Za-z0-9]+"), "-") + ".webp").outputStream().use { picture.compress(Bitmap.CompressFormat.WEBP_LOSSY, 80, it) }
}

private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
