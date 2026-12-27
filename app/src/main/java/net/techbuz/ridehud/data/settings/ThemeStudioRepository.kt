package net.techbuz.ridehud.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import net.techbuz.ridehud.core.protocol.SidecarJson
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.ThemeTokens
import net.techbuz.ridehud.core.protocol.ThemeTokensPayload
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class ThemeTarget(val label: String) {
    PHONE("Phone map"),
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
    // The watch theme the watch last received, or null when no watch has been connected yet.
    val shownOnWatch: ThemeTokens? = null,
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

    // Edits an older version left unsaved come first, or the rider could not see what is in use.
    fun themesFor(target: ThemeTarget): List<ThemeTokens> =
        listOf(activeTokensFor(target)).filter { isUnsavedFor(target) } + when (target) {
            ThemeTarget.PHONE -> allPhoneThemes
            ThemeTarget.WATCH -> allThemes
        }

    fun themeFor(target: ThemeTarget, key: String): ThemeTokens? = themesFor(target).firstOrNull { it.id == key }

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

    // Null for the phone-only street map themes, which the watch cannot show.
    fun selectBoth(state: ThemeStudioState, key: String): ThemeStudioState? {
        if (state.allThemes.none { it.id == key }) return null
        return select(state, ThemeTarget.PHONE, key)?.let { select(it, ThemeTarget.WATCH, key) }
    }

    fun sameName(state: ThemeStudioState, name: String): ThemeTokens? =
        state.customThemes.firstOrNull { it.label.equals(cleanName(name), ignoreCase = true) }

    fun canSaveAs(state: ThemeStudioState, name: String): Boolean =
        cleanName(name).isNotEmpty() && (state.customThemes.size < MAX_CUSTOM_THEMES || sameName(state, name) != null)

    // Names in other alphabets all shorten to the same key, so a taken key gets a number instead of replacing that theme.
    fun keyFor(state: ThemeStudioState, name: String): String {
        sameName(state, name)?.let { return it.id }
        val key = ThemeCatalog.customKeyFor(cleanName(name))
        val taken = state.customThemes.mapTo(mutableSetOf()) { it.id }
        return generateSequence(1) { it + 1 }.map { if (it == 1) key else "${key}_$it" }.first { it !in taken }
    }

    // Saves under a name and replaces the theme that already has it. Null when the name is empty or the list is full.
    fun saveNew(state: ThemeStudioState, tokens: ThemeTokens, name: String, useOn: ThemeTarget?): ThemeStudioState? {
        if (!canSaveAs(state, name)) return null
        val saved = tokens.copy(id = keyFor(state, name), label = cleanName(name), inspiration = CUSTOM_INSPIRATION).sanitized()
        val kept = if (state.customThemes.any { it.id == saved.id }) {
            state.customThemes.map { if (it.id == saved.id) saved else it }
        } else {
            state.customThemes + saved
        }
        val next = withCustoms(state, kept)
        return if (useOn == null) next else select(next, useOn, saved.id)
    }

    // Updates a saved theme where it is, and with it every device that uses it. Null when it has been deleted meanwhile.
    fun saveChanges(state: ThemeStudioState, tokens: ThemeTokens): ThemeStudioState? {
        if (state.customThemes.none { it.id == tokens.id }) return null
        return withCustoms(state, state.customThemes.map { if (it.id == tokens.id) tokens.sanitized() else it })
    }

    private fun withCustoms(state: ThemeStudioState, customs: List<ThemeTokens>): ThemeStudioState = state.copy(
        customThemes = customs,
        activeTokens = customs.firstOrNull { it.id == state.activeKey } ?: state.activeTokens,
        phoneActiveTokens = customs.firstOrNull { it.id == state.phoneActiveKey } ?: state.phoneActiveTokens,
    )

    private fun cleanName(name: String): String = name.trim().take(ThemeTokens.MAX_LABEL_CHARS).trim()

    private const val CUSTOM_INSPIRATION = "Saved by you"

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
}

class ThemeStudioRepository(
    private val dataStore: DataStore<Preferences>,
) {
    constructor(context: Context) : this(context.applicationContext.rideHudDataStore)

    val state: Flow<ThemeStudioState> = dataStore.data.map { prefs -> read(prefs) }

    suspend fun select(target: ThemeTarget, key: String): Boolean = update { ThemeStudioReducer.select(it, target, key) }

    // The watch asked for this theme, so it is there to receive it.
    suspend fun selectFromWatch(key: String): Boolean =
        update { state -> ThemeStudioReducer.select(state, ThemeTarget.WATCH, key)?.let { it.copy(shownOnWatch = it.activeTokens) } }

    suspend fun selectBoth(key: String): Boolean = update { ThemeStudioReducer.selectBoth(it, key) }

    suspend fun saveNew(tokens: ThemeTokens, name: String, useOn: ThemeTarget?): Boolean = update { ThemeStudioReducer.saveNew(it, tokens, name, useOn) }

    suspend fun saveChanges(tokens: ThemeTokens): Boolean = update { ThemeStudioReducer.saveChanges(it, tokens) }

    suspend fun deleteCustom(key: String) {
        update { ThemeStudioReducer.deleteCustom(it, key) }
    }

    suspend fun markShownOnWatch(tokens: ThemeTokens) {
        update { state -> if (state.shownOnWatch == tokens) null else state.copy(shownOnWatch = tokens) }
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

        val shownOnWatch = prefs[KEY_WATCH_SHOWN]?.let { json ->
            runCatching { SidecarJson.decodeFromString<ThemeTokens>(json) }.getOrNull()
        }?.sanitized()

        var resolved = ThemeStudioState(customThemes = customs, shownOnWatch = shownOnWatch)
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
        state.shownOnWatch?.let { prefs[KEY_WATCH_SHOWN] = SidecarJson.encodeToString(it) }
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
        val KEY_WATCH_SHOWN = stringPreferencesKey("watch_shown_tokens")
        val KEY_LEGACY_THEME_ID = stringPreferencesKey("theme_id")
        val KEY_APP_DARK = androidx.datastore.preferences.core.booleanPreferencesKey("app_dark_theme")
    }
}
