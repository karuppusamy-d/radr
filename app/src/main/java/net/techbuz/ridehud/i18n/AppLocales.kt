package net.techbuz.ridehud.i18n

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.StringRes
import androidx.core.content.edit
import androidx.core.os.LocaleListCompat
import net.techbuz.ridehud.R
import net.techbuz.ridehud.navigation.RideNotifications
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

// Supported in-app launch languages; nativeName stays unlocalized so riders can always recognize their language.
enum class AppLanguage(val tag: String?, val nativeName: String) {
    SYSTEM(null, ""),
    ENGLISH("en", "English"),
    GERMAN("de", "Deutsch"),
    FRENCH("fr", "Fran\u00e7ais"),
    SPANISH("es", "Espa\u00f1ol"),
    ITALIAN("it", "Italiano"),
    DUTCH("nl", "Nederlands"),
    JAPANESE("ja", "\u65e5\u672c\u8a9e"),
    KOREAN("ko", "\ud55c\uad6d\uc5b4"),
    TAMIL("ta", "\u0ba4\u0bae\u0bbf\u0bb4\u0bcd"),
    HINDI("hi", "\u0939\u093f\u0928\u094d\u0926\u0940"),
    ;

    fun displayLabel(context: Context): String =
        if (this == SYSTEM) context.getString(R.string.language_system_default) else nativeName

    @StringRes
    fun systemLabelRes(): Int? = if (this == SYSTEM) R.string.language_system_default else null

    companion object {
        val SUPPORTED_TAGS: Set<String> = setOf("en", "de", "fr", "es", "it", "nl", "ja", "ko", "ta", "hi")

        fun normalizeTag(tag: String?): String? {
            val trimmed = tag?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val lang = Locale.forLanguageTag(trimmed).language.lowercase(Locale.ROOT)
            return if (lang in SUPPORTED_TAGS) lang else null
        }

        fun fromTag(tag: String?): AppLanguage {
            val normalized = normalizeTag(tag) ?: return SYSTEM
            return entries.firstOrNull { it.tag == normalized } ?: SYSTEM
        }
    }
}

object AppLocales {
    private const val PREFS_NAME = "ridehud_locale"
    private const val KEY_LANGUAGE_TAG = "language_tag"

    private val _overrideTag = MutableStateFlow<String?>(null)
    val overrideTag: StateFlow<String?> = _overrideTag.asStateFlow()

    fun currentOverrideTag(context: Context): String? {
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales
            if (locales == null || locales.isEmpty) null else locales[0]?.toLanguageTag()
        } else {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LANGUAGE_TAG, null)
        }
        return AppLanguage.normalizeTag(raw)
    }

    fun currentLanguage(context: Context): AppLanguage = AppLanguage.fromTag(currentOverrideTag(context))

    private fun systemLocales(context: Context): LocaleList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.getSystemService(LocaleManager::class.java)?.systemLocales?.let { return it }
        }
        // An Activity or Service may still have the locale it was wrapped with before the last switch.
        return Resources.getSystem().configuration.locales
    }

    fun systemLocale(context: Context): Locale = systemLocales(context)[0] ?: Locale.US

    // Tile data and service providers may have translations beyond the app's resource languages.
    fun preferredLanguageCode(context: Context): String =
        currentOverrideTag(context) ?: systemLocale(context).language.ifEmpty { "en" }

    fun effectiveLocale(context: Context): Locale {
        currentOverrideTag(context)?.let { return Locale.forLanguageTag(it) }
        // A voice installed for an unsupported language would otherwise read English fallback strings.
        val locales = systemLocales(context)
        for (index in 0 until locales.size()) {
            val locale = locales[index]
            if (locale.language !in AppLanguage.SUPPORTED_TAGS) continue
            if (locale.script.isEmpty() || LocaleListCompat.matchesLanguageAndScript(Locale.forLanguageTag(locale.language), locale)) {
                return locale
            }
        }
        return Locale.US
    }

    fun syncFromSystem(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.contains(KEY_LANGUAGE_TAG)) {
                val manager = context.getSystemService(LocaleManager::class.java) ?: return
                val legacy = AppLanguage.normalizeTag(prefs.getString(KEY_LANGUAGE_TAG, null))
                if (legacy != null && manager.applicationLocales.isEmpty) {
                    manager.applicationLocales = LocaleList.forLanguageTags(legacy)
                }
                // Consume even a superseded choice so clearing App Language later stays cleared.
                prefs.edit { remove(KEY_LANGUAGE_TAG) }
            }
        } else {
            Locale.setDefault(effectiveLocale(context))
        }
        _overrideTag.value = currentOverrideTag(context)
    }

    // Wraps Activity/Service base contexts on API 25-32; API 33+ already receives per-app locale from the OS.
    fun wrapContext(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val target = effectiveLocale(base)
        val resources = base.resources ?: return base
        val config = Configuration(resources.configuration)
        config.setLocale(target)
        config.setLayoutDirection(target)
        return base.createConfigurationContext(config)
    }

    fun localizedContext(context: Context): Context =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) context else wrapContext(context)

    fun apply(context: Context, language: AppLanguage, activity: Activity? = null) {
        val targetTag = language.tag
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val currentTag = currentOverrideTag(context)
            _overrideTag.value = targetTag
            if (currentTag == targetTag) return
            val manager = context.getSystemService(LocaleManager::class.java) ?: return
            manager.applicationLocales = if (targetTag == null) {
                LocaleList.getEmptyLocaleList()
            } else {
                LocaleList.forLanguageTags(targetTag)
            }
            return
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val previousTag = AppLanguage.normalizeTag(prefs.getString(KEY_LANGUAGE_TAG, null))
        if (previousTag == targetTag) {
            _overrideTag.value = targetTag
            return
        }
        prefs.edit().apply {
            if (targetTag == null) remove(KEY_LANGUAGE_TAG) else putString(KEY_LANGUAGE_TAG, targetTag)
        }.commit()
        _overrideTag.value = targetTag
        Locale.setDefault(effectiveLocale(context))
        RideNotifications(localizedContext(context.applicationContext)).ensureChannels()
        activity?.recreate()
    }
}

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
