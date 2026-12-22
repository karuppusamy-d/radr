package com.radr.app.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.radr.core.protocol.SidecarJson
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.ThemeTokens
import com.radr.core.protocol.ThemeTokensPayload
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class ThemeTarget(val label: String) {
    PHONE("Phone Map"),
    WATCH("Watch HUD"),
}

// Holds independent Watch HUD and Phone Map theme selections sharing a single custom-theme library.
data class ThemeStudioState(
    val activeKey: String = ThemeCatalog.DEFAULT.id,
    val activeTokens: ThemeTokens = ThemeCatalog.DEFAULT,
    // Theme the unsaved watch edits started from, so Reset returns to it.
    val baseKey: String = ThemeCatalog.DEFAULT.id,
    val phoneActiveKey: String = ThemeCatalog.DEFAULT_PHONE_DARK.id,
    val phoneActiveTokens: ThemeTokens = ThemeCatalog.DEFAULT_PHONE_DARK,
    // Theme the unsaved phone edits started from, so Reset returns to it.
    val phoneBaseKey: String = ThemeCatalog.DEFAULT_PHONE_DARK.id,
    val customThemes: List<ThemeTokens> = emptyList(),
) {
    // Watch cycle catalog stays strictly the 10 OLED HUD themes plus saved customs.
    val allThemes: List<ThemeTokens> get() = ThemeCatalog.BUILT_IN + customThemes
    val allPhoneThemes: List<ThemeTokens> get() = ThemeCatalog.ALL_BUILT_IN + customThemes
    val isUnsavedEdit: Boolean get() = activeKey == ThemeTokens.UNSAVED_CUSTOM_ID
    val isPhoneUnsavedEdit: Boolean get() = phoneActiveKey == ThemeTokens.UNSAVED_CUSTOM_ID
    val themeId: ThemeId get() = ThemeCatalog.themeIdFor(activeKey)
    val phoneThemeId: ThemeId get() = ThemeCatalog.themeIdFor(phoneActiveKey)

    fun activeKeyFor(target: ThemeTarget): String = when (target) {
        ThemeTarget.PHONE -> phoneActiveKey
        ThemeTarget.WATCH -> activeKey
    }

    fun activeTokensFor(target: ThemeTarget): ThemeTokens = when (target) {
        ThemeTarget.PHONE -> phoneActiveTokens
        ThemeTarget.WATCH -> activeTokens
    }

    fun isUnsavedFor(target: ThemeTarget): Boolean = when (target) {
        ThemeTarget.PHONE -> isPhoneUnsavedEdit
        ThemeTarget.WATCH -> isUnsavedEdit
    }

    fun themesFor(target: ThemeTarget): List<ThemeTokens> = when (target) {
        ThemeTarget.PHONE -> allPhoneThemes
        ThemeTarget.WATCH -> allThemes
    }

    fun toWire(timestampMs: Long): ThemeTokensPayload = ThemeTokensPayload(
        activeThemeKey = activeKey,
        activeTokens = activeTokens,
        themes = allThemes,
        timestampMs = timestampMs,
    )
}

// Pure transitions for Theme Studio so the persistence layer stays a thin DataStore adapter.
object ThemeStudioReducer {
    const val MAX_CUSTOM_THEMES = 12

    fun find(state: ThemeStudioState, key: String): ThemeTokens? =
        ThemeCatalog.builtIn(key) ?: state.customThemes.firstOrNull { it.id == key }

    fun select(state: ThemeStudioState, key: String): ThemeStudioState? =
        select(state, ThemeTarget.WATCH, key)

    fun select(state: ThemeStudioState, target: ThemeTarget, key: String): ThemeStudioState? {
        val tokens = find(state, key) ?: return null
        return when (target) {
            ThemeTarget.WATCH -> state.copy(activeKey = key, activeTokens = tokens, baseKey = key)
            ThemeTarget.PHONE -> state.copy(phoneActiveKey = key, phoneActiveTokens = tokens, phoneBaseKey = key)
        }
    }

    fun edit(state: ThemeStudioState, tokens: ThemeTokens): ThemeStudioState =
        edit(state, ThemeTarget.WATCH, tokens)

    fun edit(state: ThemeStudioState, target: ThemeTarget, tokens: ThemeTokens): ThemeStudioState = when (target) {
        ThemeTarget.WATCH -> {
            val base = if (state.isUnsavedEdit) state.baseKey else state.activeKey
            val label = find(state, base)?.label ?: state.activeTokens.label
            state.copy(
                activeKey = ThemeTokens.UNSAVED_CUSTOM_ID,
                activeTokens = tokens.copy(id = ThemeTokens.UNSAVED_CUSTOM_ID, label = "Custom", inspiration = "Edited from $label").sanitized(),
                baseKey = base,
            )
        }
        ThemeTarget.PHONE -> {
            val base = if (state.isPhoneUnsavedEdit) state.phoneBaseKey else state.phoneActiveKey
            val label = find(state, base)?.label ?: state.phoneActiveTokens.label
            state.copy(
                phoneActiveKey = ThemeTokens.UNSAVED_CUSTOM_ID,
                phoneActiveTokens = tokens.copy(id = ThemeTokens.UNSAVED_CUSTOM_ID, label = "Custom", inspiration = "Edited from $label").sanitized(),
                phoneBaseKey = base,
            )
        }
    }

    fun saveCustom(state: ThemeStudioState, name: String): ThemeStudioState? =
        saveCustom(state, ThemeTarget.WATCH, name)

    fun saveCustom(state: ThemeStudioState, target: ThemeTarget, name: String): ThemeStudioState? {
        val trimmed = name.trim().take(ThemeTokens.MAX_LABEL_CHARS)
        if (trimmed.isEmpty()) return null
        val key = ThemeCatalog.customKeyFor(trimmed)
        val sourceTokens = state.activeTokensFor(target)
        val saved = sourceTokens.copy(id = key, label = trimmed, inspiration = "Custom theme").sanitized()
        val others = state.customThemes.filterNot { it.id == key }
        val customs = (others + saved).takeLast(MAX_CUSTOM_THEMES)
        return when (target) {
            ThemeTarget.WATCH -> state.copy(activeKey = key, activeTokens = saved, baseKey = key, customThemes = customs)
            ThemeTarget.PHONE -> state.copy(phoneActiveKey = key, phoneActiveTokens = saved, phoneBaseKey = key, customThemes = customs)
        }
    }

    fun deleteCustom(state: ThemeStudioState, key: String): ThemeStudioState {
        val customs = state.customThemes.filterNot { it.id == key }
        var next = state.copy(customThemes = customs)
        if (state.activeKey == key || (state.isUnsavedEdit && state.baseKey == key)) {
            next = select(next, ThemeTarget.WATCH, ThemeCatalog.DEFAULT.id) ?: next
        }
        if (state.phoneActiveKey == key || (state.isPhoneUnsavedEdit && state.phoneBaseKey == key)) {
            next = select(next, ThemeTarget.PHONE, ThemeCatalog.DEFAULT_PHONE_DARK.id) ?: next
        }
        return next
    }

    fun reset(state: ThemeStudioState, target: ThemeTarget = ThemeTarget.WATCH): ThemeStudioState = when (target) {
        ThemeTarget.WATCH -> {
            val fallback = if (state.isUnsavedEdit) state.baseKey else state.activeKey
            select(state, ThemeTarget.WATCH, fallback) ?: select(state, ThemeTarget.WATCH, ThemeCatalog.DEFAULT.id) ?: state
        }
        ThemeTarget.PHONE -> {
            val fallback = if (state.isPhoneUnsavedEdit) state.phoneBaseKey else state.phoneActiveKey
            select(state, ThemeTarget.PHONE, fallback) ?: select(state, ThemeTarget.PHONE, ThemeCatalog.DEFAULT_PHONE_DARK.id) ?: state
        }
    }

    fun copyToOther(state: ThemeStudioState, from: ThemeTarget): ThemeStudioState = when (from) {
        ThemeTarget.PHONE -> {
            val validWatchKey = !state.isPhoneUnsavedEdit && (
                ThemeCatalog.BUILT_IN.any { it.id == state.phoneActiveKey } ||
                    state.customThemes.any { it.id == state.phoneActiveKey }
                )
            if (validWatchKey) {
                select(state, ThemeTarget.WATCH, state.phoneActiveKey) ?: edit(state, ThemeTarget.WATCH, state.phoneActiveTokens)
            } else {
                edit(state, ThemeTarget.WATCH, state.phoneActiveTokens)
            }
        }
        ThemeTarget.WATCH -> {
            if (state.isUnsavedEdit) {
                edit(state, ThemeTarget.PHONE, state.activeTokens)
            } else {
                select(state, ThemeTarget.PHONE, state.activeKey) ?: edit(state, ThemeTarget.PHONE, state.activeTokens)
            }
        }
    }
}

class ThemeStudioRepository(
    private val dataStore: DataStore<Preferences>,
) {
    constructor(context: Context) : this(context.applicationContext.radrDataStore)

    val state: Flow<ThemeStudioState> = dataStore.data.map { prefs -> read(prefs) }

    suspend fun select(key: String): Boolean = select(ThemeTarget.WATCH, key)

    suspend fun select(target: ThemeTarget, key: String): Boolean = update { ThemeStudioReducer.select(it, target, key) }

    suspend fun edit(tokens: ThemeTokens) = edit(ThemeTarget.WATCH, tokens)

    suspend fun edit(target: ThemeTarget, tokens: ThemeTokens) {
        update { ThemeStudioReducer.edit(it, target, tokens) }
    }

    suspend fun saveCustom(name: String): Boolean = saveCustom(ThemeTarget.WATCH, name)

    suspend fun saveCustom(target: ThemeTarget, name: String): Boolean = update { ThemeStudioReducer.saveCustom(it, target, name) }

    suspend fun deleteCustom(key: String) {
        update { ThemeStudioReducer.deleteCustom(it, key) }
    }

    suspend fun reset(target: ThemeTarget = ThemeTarget.WATCH) {
        update { ThemeStudioReducer.reset(it, target) }
    }

    suspend fun copyToOther(from: ThemeTarget) {
        update { ThemeStudioReducer.copyToOther(it, from) }
    }

    // Automatically swaps Atlas Day and Atlas Night when the rider toggles light/dark app mode.
    suspend fun syncPhoneAtlasWithDarkMode(dark: Boolean) {
        update { current ->
            val atlasIds = setOf(ThemeId.ATLAS_DAY.name, ThemeId.ATLAS_NIGHT.name)
            if (current.phoneActiveKey !in atlasIds) return@update null
            val targetKey = if (dark) ThemeId.ATLAS_NIGHT.name else ThemeId.ATLAS_DAY.name
            if (current.phoneActiveKey == targetKey) null else ThemeStudioReducer.select(current, ThemeTarget.PHONE, targetKey)
        }
    }

    fun isKnownKey(state: ThemeStudioState, key: String): Boolean = ThemeStudioReducer.find(state, key) != null

    private suspend fun update(transform: (ThemeStudioState) -> ThemeStudioState?): Boolean {
        var applied = false
        dataStore.edit { prefs ->
            val next = transform(read(prefs)) ?: return@edit
            write(prefs, next)
            applied = true
        }
        return applied
    }

    private fun read(prefs: Preferences): ThemeStudioState {
        val customs = prefs[KEY_CUSTOMS]?.let { json ->
            runCatching { SidecarJson.decodeFromString<List<ThemeTokens>>(json) }.getOrNull()
        }.orEmpty().map { it.sanitized() }.filter { it.id.startsWith(ThemeTokens.CUSTOM_PREFIX) }

        val watchKey = prefs[KEY_ACTIVE] ?: prefs[KEY_LEGACY_THEME_ID] ?: ThemeCatalog.DEFAULT.id
        val watchBase = prefs[KEY_BASE] ?: watchKey
        val defaultPhoneKey = if (prefs[KEY_APP_DARK] == false) ThemeCatalog.DEFAULT_PHONE_LIGHT.id else ThemeCatalog.DEFAULT_PHONE_DARK.id
        val phoneKey = prefs[KEY_PHONE_ACTIVE] ?: defaultPhoneKey
        val phoneBase = prefs[KEY_PHONE_BASE] ?: phoneKey

        var resolved = ThemeStudioState(customThemes = customs)
        resolved = if (watchKey == ThemeTokens.UNSAVED_CUSTOM_ID) {
            val edited = prefs[KEY_EDITED]?.let { json ->
                runCatching { SidecarJson.decodeFromString<ThemeTokens>(json) }.getOrNull()
            }?.sanitized()
            if (edited != null) {
                resolved.copy(activeKey = watchKey, activeTokens = edited, baseKey = watchBase)
            } else {
                ThemeStudioReducer.select(resolved, ThemeTarget.WATCH, ThemeCatalog.DEFAULT.id) ?: resolved
            }
        } else {
            ThemeStudioReducer.select(resolved, ThemeTarget.WATCH, watchKey)
                ?: ThemeStudioReducer.select(resolved, ThemeTarget.WATCH, ThemeCatalog.DEFAULT.id)
                ?: resolved
        }

        resolved = if (phoneKey == ThemeTokens.UNSAVED_CUSTOM_ID) {
            val edited = prefs[KEY_PHONE_EDITED]?.let { json ->
                runCatching { SidecarJson.decodeFromString<ThemeTokens>(json) }.getOrNull()
            }?.sanitized()
            if (edited != null) {
                resolved.copy(phoneActiveKey = phoneKey, phoneActiveTokens = edited, phoneBaseKey = phoneBase)
            } else {
                ThemeStudioReducer.select(resolved, ThemeTarget.PHONE, defaultPhoneKey) ?: resolved
            }
        } else {
            ThemeStudioReducer.select(resolved, ThemeTarget.PHONE, phoneKey)
                ?: ThemeStudioReducer.select(resolved, ThemeTarget.PHONE, defaultPhoneKey)
                ?: resolved
        }

        return resolved
    }

    private fun write(prefs: MutablePreferences, state: ThemeStudioState) {
        prefs[KEY_ACTIVE] = state.activeKey
        prefs[KEY_BASE] = state.baseKey
        prefs[KEY_PHONE_ACTIVE] = state.phoneActiveKey
        prefs[KEY_PHONE_BASE] = state.phoneBaseKey
        prefs[KEY_CUSTOMS] = SidecarJson.encodeToString(state.customThemes)
        if (state.isUnsavedEdit) prefs[KEY_EDITED] = SidecarJson.encodeToString(state.activeTokens) else prefs.remove(KEY_EDITED)
        if (state.isPhoneUnsavedEdit) prefs[KEY_PHONE_EDITED] = SidecarJson.encodeToString(state.phoneActiveTokens) else prefs.remove(KEY_PHONE_EDITED)
        val themeId = state.themeId
        if (themeId != ThemeId.UNKNOWN) prefs[KEY_LEGACY_THEME_ID] = themeId.name
    }

    private companion object {
        val KEY_ACTIVE = stringPreferencesKey("theme_active_key")
        val KEY_BASE = stringPreferencesKey("theme_base_key")
        val KEY_EDITED = stringPreferencesKey("theme_edited_tokens")
        val KEY_PHONE_ACTIVE = stringPreferencesKey("phone_theme_active_key")
        val KEY_PHONE_BASE = stringPreferencesKey("phone_theme_base_key")
        val KEY_PHONE_EDITED = stringPreferencesKey("phone_theme_edited_tokens")
        val KEY_CUSTOMS = stringPreferencesKey("theme_custom_list")
        val KEY_LEGACY_THEME_ID = stringPreferencesKey("theme_id")
        val KEY_APP_DARK = androidx.datastore.preferences.core.booleanPreferencesKey("app_dark_theme")
    }
}
