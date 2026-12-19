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

data class ThemeStudioState(
    val activeKey: String = ThemeCatalog.DEFAULT.id,
    val activeTokens: ThemeTokens = ThemeCatalog.DEFAULT,
    // Theme the unsaved edits started from, so Reset returns to it.
    val baseKey: String = ThemeCatalog.DEFAULT.id,
    val customThemes: List<ThemeTokens> = emptyList(),
) {
    val allThemes: List<ThemeTokens> get() = ThemeCatalog.BUILT_IN + customThemes
    val isUnsavedEdit: Boolean get() = activeKey == ThemeTokens.UNSAVED_CUSTOM_ID
    val themeId: ThemeId get() = ThemeCatalog.themeIdFor(activeKey)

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

    fun select(state: ThemeStudioState, key: String): ThemeStudioState? {
        val tokens = find(state, key) ?: return null
        return state.copy(activeKey = key, activeTokens = tokens, baseKey = key)
    }

    fun edit(state: ThemeStudioState, tokens: ThemeTokens): ThemeStudioState {
        val base = if (state.isUnsavedEdit) state.baseKey else state.activeKey
        val label = find(state, base)?.label ?: state.activeTokens.label
        return state.copy(
            activeKey = ThemeTokens.UNSAVED_CUSTOM_ID,
            activeTokens = tokens.copy(id = ThemeTokens.UNSAVED_CUSTOM_ID, label = "Custom", inspiration = "Edited from $label").sanitized(),
            baseKey = base,
        )
    }

    fun saveCustom(state: ThemeStudioState, name: String): ThemeStudioState? {
        val trimmed = name.trim().take(ThemeTokens.MAX_LABEL_CHARS)
        if (trimmed.isEmpty()) return null
        val key = ThemeCatalog.customKeyFor(trimmed)
        val saved = state.activeTokens.copy(id = key, label = trimmed, inspiration = "Custom theme").sanitized()
        val others = state.customThemes.filterNot { it.id == key }
        val customs = (others + saved).takeLast(MAX_CUSTOM_THEMES)
        return state.copy(activeKey = key, activeTokens = saved, baseKey = key, customThemes = customs)
    }

    fun deleteCustom(state: ThemeStudioState, key: String): ThemeStudioState {
        val customs = state.customThemes.filterNot { it.id == key }
        val next = state.copy(customThemes = customs)
        return if (state.activeKey == key || (state.isUnsavedEdit && state.baseKey == key)) {
            select(next, ThemeCatalog.DEFAULT.id) ?: next
        } else {
            next
        }
    }

    fun reset(state: ThemeStudioState): ThemeStudioState {
        val target = if (state.isUnsavedEdit) state.baseKey else state.activeKey
        return select(state, target) ?: select(state, ThemeCatalog.DEFAULT.id) ?: state
    }
}

class ThemeStudioRepository(
    private val dataStore: DataStore<Preferences>,
) {
    constructor(context: Context) : this(context.applicationContext.radrDataStore)

    val state: Flow<ThemeStudioState> = dataStore.data.map { prefs -> read(prefs) }

    suspend fun select(key: String): Boolean = update { ThemeStudioReducer.select(it, key) }

    suspend fun edit(tokens: ThemeTokens) {
        update { ThemeStudioReducer.edit(it, tokens) }
    }

    suspend fun saveCustom(name: String): Boolean = update { ThemeStudioReducer.saveCustom(it, name) }

    suspend fun deleteCustom(key: String) {
        update { ThemeStudioReducer.deleteCustom(it, key) }
    }

    suspend fun reset() {
        update { ThemeStudioReducer.reset(it) }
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
        // Legacy installs only stored the enum theme id, which doubles as the built-in key.
        val key = prefs[KEY_ACTIVE] ?: prefs[KEY_LEGACY_THEME_ID] ?: ThemeCatalog.DEFAULT.id
        val base = prefs[KEY_BASE] ?: key
        val partial = ThemeStudioState(customThemes = customs)
        if (key == ThemeTokens.UNSAVED_CUSTOM_ID) {
            val edited = prefs[KEY_EDITED]?.let { json ->
                runCatching { SidecarJson.decodeFromString<ThemeTokens>(json) }.getOrNull()
            }?.sanitized()
            if (edited != null) return partial.copy(activeKey = key, activeTokens = edited, baseKey = base)
        }
        return ThemeStudioReducer.select(partial, key) ?: ThemeStudioReducer.select(partial, ThemeCatalog.DEFAULT.id) ?: partial
    }

    private fun write(prefs: MutablePreferences, state: ThemeStudioState) {
        prefs[KEY_ACTIVE] = state.activeKey
        prefs[KEY_BASE] = state.baseKey
        prefs[KEY_CUSTOMS] = SidecarJson.encodeToString(state.customThemes)
        if (state.isUnsavedEdit) prefs[KEY_EDITED] = SidecarJson.encodeToString(state.activeTokens) else prefs.remove(KEY_EDITED)
        val themeId = state.themeId
        if (themeId != ThemeId.UNKNOWN) prefs[KEY_LEGACY_THEME_ID] = themeId.name
    }

    private companion object {
        val KEY_ACTIVE = stringPreferencesKey("theme_active_key")
        val KEY_BASE = stringPreferencesKey("theme_base_key")
        val KEY_EDITED = stringPreferencesKey("theme_edited_tokens")
        val KEY_CUSTOMS = stringPreferencesKey("theme_custom_list")
        val KEY_LEGACY_THEME_ID = stringPreferencesKey("theme_id")
    }
}
