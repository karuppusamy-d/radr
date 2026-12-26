package com.radr.app.i18n

import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

object WatchLocales {
    private const val PREFS_NAME = "radr_wear_locale"
    private const val KEY_LANGUAGE_TAG = "language_tag"
    val SUPPORTED_TAGS: Set<String> = setOf("en", "de", "fr", "es", "it", "nl", "ja", "ko", "ta", "hi")

    @Volatile
    private var initialSystemLocale: Locale = Locale.getDefault()

    // Bumped only on API 30-32 when the phone pushes a new language override so MainActivity recreates.
    private val _recreateSignal = MutableStateFlow(0)
    val recreateSignal: StateFlow<Int> = _recreateSignal.asStateFlow()

    fun normalizeTag(tag: String?): String? {
        val trimmed = tag?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lang = Locale.forLanguageTag(trimmed).language.lowercase(Locale.ROOT)
        return if (lang in SUPPORTED_TAGS) lang else null
    }

    fun currentOverrideTag(context: Context): String? {
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales
            if (locales == null || locales.isEmpty) null else locales[0]?.toLanguageTag()
        } else {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LANGUAGE_TAG, null)
        }
        return normalizeTag(raw)
    }

    fun effectiveLocale(context: Context): Locale {
        val override = currentOverrideTag(context)
        if (override != null) return Locale.forLanguageTag(override)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val sys = context.getSystemService(LocaleManager::class.java)?.systemLocales
            if (sys != null && !sys.isEmpty) return sys[0]
        }
        return context.resources?.configuration?.locales?.takeIf { !it.isEmpty }?.get(0) ?: initialSystemLocale
    }

    fun syncFromSystem(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val override = currentOverrideTag(context)
            if (override == null) {
                context.resources?.configuration?.locales?.takeIf { !it.isEmpty }?.get(0)?.let {
                    initialSystemLocale = it
                }
            }
            Locale.setDefault(override?.let(Locale::forLanguageTag) ?: initialSystemLocale)
        }
    }

    fun wrapContext(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val target = currentOverrideTag(base)?.let(Locale::forLanguageTag) ?: initialSystemLocale
        Locale.setDefault(target)
        val resources = base.resources ?: return base
        val config = Configuration(resources.configuration)
        config.setLocale(target)
        config.setLayoutDirection(target)
        return base.createConfigurationContext(config)
    }

    fun localizedContext(context: Context): Context =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) context else wrapContext(context)

    // Returns true when the effective language override changed.
    fun applyFromPhone(context: Context, rawTag: String?): Boolean {
        val targetTag = normalizeTag(rawTag)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val currentTag = currentOverrideTag(context)
            if (currentTag == targetTag) return false
            val manager = context.getSystemService(LocaleManager::class.java) ?: return false
            manager.applicationLocales = if (targetTag == null) {
                LocaleList.getEmptyLocaleList()
            } else {
                LocaleList.forLanguageTags(targetTag)
            }
            return true
        }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val previousTag = normalizeTag(prefs.getString(KEY_LANGUAGE_TAG, null))
        if (previousTag == targetTag) return false
        prefs.edit().apply {
            if (targetTag == null) remove(KEY_LANGUAGE_TAG) else putString(KEY_LANGUAGE_TAG, targetTag)
        }.commit()
        Locale.setDefault(targetTag?.let(Locale::forLanguageTag) ?: initialSystemLocale)
        _recreateSignal.value += 1
        return true
    }
}
