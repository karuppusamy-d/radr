package com.radr.app.data.account

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

private val Context.accountDataStore: DataStore<Preferences> by preferencesDataStore(name = "radr_account")

private val NAME_SEPARATOR = Regex("\\s+")
private val EMAIL_PATTERN = Regex("^[A-Za-z0-9._%+-]{1,64}@(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.)+[A-Za-z]{2,63}$")
private const val MAX_EMAIL_CHARS = 254

enum class SyncScope(val title: String) {
    SAVED_PINS_ROUTES("Saved Pins & Routes"),
    THEMES_LAYERS("Custom Themes & Map Layers"),
    RIDER_WATCH_PREFS("Rider & Watch HUD Prefs"),
    RIDE_HISTORY("Ride History Log"),
}

enum class SignInMethod { PASSKEY, GOOGLE, EMAIL }

data class AccountState(
    val isSignedIn: Boolean = false,
    val displayName: String? = null,
    val email: String? = null,
    val autoSync: Boolean = true,
    val enabledScopes: Set<SyncScope> = SyncScope.entries.toSet(),
    val lastSyncEpochMs: Long? = null,
    val backendConfigured: Boolean = false,
) {
    val initials: String
        get() {
            val fromName = displayName.orEmpty().trim().split(NAME_SEPARATOR)
                .mapNotNull { firstLetterOrDigit(it) }
                .take(2)
                .joinToString("")
            if (fromName.isNotEmpty()) return fromName
            return firstLetterOrDigit(email.orEmpty()) ?: "R"
        }

    val syncBadge: String
        get() = if (isSignedIn && backendConfigured && lastSyncEpochMs != null) "Synced" else "Local Only"

    private fun firstLetterOrDigit(word: String): String? {
        var i = 0
        while (i < word.length) {
            val codePoint = word.codePointAt(i)
            if (Character.isLetterOrDigit(codePoint)) return String(Character.toChars(codePoint)).uppercase()
            i += Character.charCount(codePoint)
        }
        return null
    }
}

sealed interface AccountResult {
    data object Success : AccountResult
    data class NotConfigured(val message: String) : AccountResult
    data class Failed(val message: String) : AccountResult
}

interface CloudSyncBackend {
    val isConfigured: Boolean

    suspend fun signIn(method: SignInMethod, email: String?): AccountResult

    suspend fun push(scopes: Set<SyncScope>): AccountResult
}

object UnconfiguredCloudSyncBackend : CloudSyncBackend {
    private const val MESSAGE = "Cloud sync is not set up in this build. Radr keeps everything on this device."

    override val isConfigured: Boolean = false

    override suspend fun signIn(method: SignInMethod, email: String?): AccountResult = AccountResult.NotConfigured(MESSAGE)

    override suspend fun push(scopes: Set<SyncScope>): AccountResult = AccountResult.NotConfigured(MESSAGE)
}

interface AccountRepository {
    val state: Flow<AccountState>

    suspend fun signIn(method: SignInMethod, email: String? = null): AccountResult

    suspend fun signOut()

    suspend fun setAutoSync(enabled: Boolean)

    suspend fun setScopeEnabled(scope: SyncScope, enabled: Boolean)

    suspend fun syncNow(): AccountResult
}

// Identity fields live only in this DataStore and are never logged; nothing leaves the device without a configured backend.
class LocalFirstAccountRepository(
    private val dataStore: DataStore<Preferences>,
    private val backend: CloudSyncBackend = UnconfiguredCloudSyncBackend,
) : AccountRepository {
    constructor(context: Context) : this(context.applicationContext.accountDataStore)

    override val state: Flow<AccountState> = dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { prefs -> prefs.toAccountState() }

    override suspend fun signIn(method: SignInMethod, email: String?): AccountResult {
        val trimmed = email?.trim()?.takeIf { it.isNotEmpty() }
        val validEmail = trimmed?.takeIf { isValidEmail(it) }
        if (method == SignInMethod.EMAIL && validEmail == null) return AccountResult.Failed(INVALID_EMAIL_MESSAGE)
        val result = callBackend { backend.signIn(method, validEmail) }
        if (result is AccountResult.Success && backend.isConfigured) {
            dataStore.edit { prefs ->
                prefs[KEY_SIGNED_IN] = true
                if (validEmail != null) prefs[KEY_EMAIL] = validEmail else prefs.remove(KEY_EMAIL)
                prefs.remove(KEY_DISPLAY_NAME)
                prefs.remove(KEY_LAST_SYNC)
            }
        }
        return result
    }

    override suspend fun signOut() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_SIGNED_IN)
            prefs.remove(KEY_EMAIL)
            prefs.remove(KEY_DISPLAY_NAME)
            prefs.remove(KEY_LAST_SYNC)
        }
    }

    override suspend fun setAutoSync(enabled: Boolean) {
        dataStore.edit { it[KEY_AUTO_SYNC] = enabled }
    }

    override suspend fun setScopeEnabled(scope: SyncScope, enabled: Boolean) {
        dataStore.edit { prefs ->
            val current = decodeScopes(prefs[KEY_SCOPES])
            val next = if (enabled) current + scope else current - scope
            prefs[KEY_SCOPES] = next.mapTo(HashSet()) { it.name }
        }
    }

    override suspend fun syncNow(): AccountResult {
        val current = state.first()
        if (backend.isConfigured && !current.isSignedIn) return AccountResult.Failed(SIGN_IN_FIRST_MESSAGE)
        val result = callBackend { backend.push(current.enabledScopes) }
        if (result is AccountResult.Success && current.isSignedIn) {
            dataStore.edit { it[KEY_LAST_SYNC] = System.currentTimeMillis() }
        }
        return result
    }

    private fun Preferences.toAccountState(): AccountState {
        val configured = backend.isConfigured
        val signedIn = configured && this[KEY_SIGNED_IN] == true
        return AccountState(
            isSignedIn = signedIn,
            displayName = if (signedIn) this[KEY_DISPLAY_NAME] else null,
            email = if (signedIn) this[KEY_EMAIL] else null,
            autoSync = this[KEY_AUTO_SYNC] ?: true,
            enabledScopes = decodeScopes(this[KEY_SCOPES]),
            lastSyncEpochMs = if (signedIn) this[KEY_LAST_SYNC] else null,
            backendConfigured = configured,
        )
    }

    // A misbehaving backend must surface as a result, not crash the settings screen.
    private suspend fun callBackend(block: suspend () -> AccountResult): AccountResult = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        AccountResult.Failed(GENERIC_FAILURE_MESSAGE)
    }

    private fun decodeScopes(raw: Set<String>?): Set<SyncScope> =
        raw?.mapNotNullTo(LinkedHashSet()) { name -> SyncScope.entries.firstOrNull { it.name == name } }
            ?: SyncScope.entries.toSet()

    companion object {
        const val INVALID_EMAIL_MESSAGE = "Enter a valid email address"
        const val SIGN_IN_FIRST_MESSAGE = "Sign in to sync this device"
        const val GENERIC_FAILURE_MESSAGE = "Something went wrong. Your data is still on this device."

        private val KEY_SIGNED_IN = booleanPreferencesKey("signed_in")
        private val KEY_EMAIL = stringPreferencesKey("email")
        private val KEY_DISPLAY_NAME = stringPreferencesKey("display_name")
        private val KEY_AUTO_SYNC = booleanPreferencesKey("auto_sync")
        private val KEY_SCOPES = stringSetPreferencesKey("enabled_scopes")
        private val KEY_LAST_SYNC = longPreferencesKey("last_sync_epoch_ms")

        fun isValidEmail(email: String): Boolean = email.length <= MAX_EMAIL_CHARS && EMAIL_PATTERN.matches(email)
    }
}
