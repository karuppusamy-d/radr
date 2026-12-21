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
import kotlinx.coroutines.flow.onEach
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

private val Context.accountDataStore: DataStore<Preferences> by preferencesDataStore(name = "radr_account")

private val NAME_SEPARATOR = Regex("\\s+")
private val EMAIL_PATTERN = Regex("^[A-Za-z0-9._%+-]{1,64}@(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.)+[A-Za-z]{2,63}$")
private const val MAX_EMAIL_CHARS = 254
private const val MIN_PASSWORD_CHARS = 6

enum class SyncScope(val title: String) {
    SAVED_PINS_ROUTES("Saved Pins & Routes"),
    THEMES_LAYERS("Custom Themes & Map Layers"),
    RIDER_WATCH_PREFS("Rider & Watch HUD Prefs"),
    RIDE_HISTORY("Ride History Log"),
}

enum class SignInMethod { PASSKEY, GOOGLE, EMAIL }

data class AccountState(
    val isSignedIn: Boolean = false,
    val uid: String? = null,
    val displayName: String? = null,
    val email: String? = null,
    val isGuest: Boolean = false,
    val authGateCompleted: Boolean = false,
    val autoSync: Boolean = true,
    val enabledScopes: Set<SyncScope> = SyncScope.entries.toSet(),
    val lastSyncEpochMs: Long? = null,
    val backendConfigured: Boolean = false,
    val firebaseConfigured: Boolean = false,
    val googleSignInConfigured: Boolean = false,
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
        get() = when {
            isSignedIn && backendConfigured && lastSyncEpochMs != null -> "Synced"
            isSignedIn -> "Signed In"
            isGuest -> "Guest"
            else -> "Local Only"
        }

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
    data class Info(val message: String) : AccountResult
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

    suspend fun signInWithEmailPassword(email: String, password: String): AccountResult

    suspend fun signUpWithEmailPassword(email: String, password: String, displayName: String? = null): AccountResult

    suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String? = null,
        fallbackEmail: String? = null,
        fallbackDisplayName: String? = null,
    ): AccountResult

    suspend fun sendPasswordReset(email: String): AccountResult

    suspend fun continueAsGuest()

    suspend fun signOut()

    suspend fun setAutoSync(enabled: Boolean)

    suspend fun setScopeEnabled(scope: SyncScope, enabled: Boolean)

    suspend fun syncNow(): AccountResult
}

// Identity fields live only in this DataStore and are never logged; Guest Mode keeps everything local-first.
class LocalFirstAccountRepository(
    private val dataStore: DataStore<Preferences>,
    private val backend: CloudSyncBackend = UnconfiguredCloudSyncBackend,
    private val firebaseAuth: FirebaseAuthClient = FirebaseAuthRestClient(apiKey = ""),
) : AccountRepository {
    constructor(
        context: Context,
        firebaseAuth: FirebaseAuthClient = FirebaseAuthRestClient(apiKey = ""),
    ) : this(context.applicationContext.accountDataStore, UnconfiguredCloudSyncBackend, firebaseAuth)

    override val state: Flow<AccountState> = dataStore.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .onEach { prefs ->
            // Scrub any plaintext tokens written by an earlier dev build as soon as the store is read.
            if (prefs[KEY_ID_TOKEN] != null || prefs[KEY_REFRESH_TOKEN] != null) {
                runCatching {
                    dataStore.edit {
                        it.remove(KEY_ID_TOKEN)
                        it.remove(KEY_REFRESH_TOKEN)
                    }
                }
            }
        }
        .map { prefs -> prefs.toAccountState() }

    override suspend fun signIn(method: SignInMethod, email: String?): AccountResult {
        val trimmed = email?.trim()?.takeIf { it.isNotEmpty() }
        val validEmail = trimmed?.takeIf { isValidEmail(it) }
        if (method == SignInMethod.EMAIL && validEmail == null) return AccountResult.Failed(INVALID_EMAIL_MESSAGE)
        val result = callBackend { backend.signIn(method, validEmail) }
        if (result is AccountResult.Success && backend.isConfigured) {
            dataStore.edit { prefs ->
                prefs[KEY_SIGNED_IN] = true
                prefs[KEY_IS_GUEST] = false
                prefs[KEY_AUTH_GATE_DONE] = true
                if (validEmail != null) prefs[KEY_EMAIL] = validEmail else prefs.remove(KEY_EMAIL)
                prefs.remove(KEY_DISPLAY_NAME)
                prefs.remove(KEY_LAST_SYNC)
            }
        }
        return result
    }

    override suspend fun signInWithEmailPassword(email: String, password: String): AccountResult {
        val trimmed = email.trim()
        if (!isValidEmail(trimmed)) return AccountResult.Failed(INVALID_EMAIL_MESSAGE)
        if (password.length < MIN_PASSWORD_CHARS) return AccountResult.Failed(WEAK_PASSWORD_MESSAGE)
        val response = try {
            firebaseAuth.signInWithPassword(trimmed, password)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(GENERIC_FAILURE_MESSAGE)
        }
        return handleFirebaseAuthResponse(response)
    }

    override suspend fun signUpWithEmailPassword(email: String, password: String, displayName: String?): AccountResult {
        val trimmed = email.trim()
        if (!isValidEmail(trimmed)) return AccountResult.Failed(INVALID_EMAIL_MESSAGE)
        if (password.length < MIN_PASSWORD_CHARS) return AccountResult.Failed(WEAK_PASSWORD_MESSAGE)
        val response = try {
            firebaseAuth.signUpWithPassword(trimmed, password, displayName?.trim()?.takeIf { it.isNotEmpty() })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(GENERIC_FAILURE_MESSAGE)
        }
        return handleFirebaseAuthResponse(response)
    }

    override suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String?,
        fallbackEmail: String?,
        fallbackDisplayName: String?,
    ): AccountResult {
        if (idToken.isBlank()) return AccountResult.Failed(GENERIC_FAILURE_MESSAGE)
        val response = try {
            firebaseAuth.signInWithGoogleIdToken(
                idToken = idToken,
                rawNonce = rawNonce,
                fallbackEmail = fallbackEmail,
                fallbackDisplayName = fallbackDisplayName,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(GENERIC_FAILURE_MESSAGE)
        }
        return handleFirebaseAuthResponse(response)
    }

    override suspend fun sendPasswordReset(email: String): AccountResult {
        val trimmed = email.trim()
        if (!isValidEmail(trimmed)) return AccountResult.Failed(INVALID_EMAIL_MESSAGE)
        val response = try {
            firebaseAuth.sendPasswordReset(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(GENERIC_FAILURE_MESSAGE)
        }
        return when (response) {
            FirebaseAuthResponse.ResetEmailSent -> AccountResult.Info("Password reset link sent to $trimmed.")
            is FirebaseAuthResponse.NotConfigured -> AccountResult.NotConfigured(response.message)
            is FirebaseAuthResponse.Error -> AccountResult.Failed(response.message)
            is FirebaseAuthResponse.Authenticated -> AccountResult.Success
        }
    }

    override suspend fun continueAsGuest() {
        dataStore.edit { prefs ->
            prefs[KEY_SIGNED_IN] = false
            prefs[KEY_IS_GUEST] = true
            prefs[KEY_AUTH_GATE_DONE] = true
            prefs.remove(KEY_UID)
            prefs.remove(KEY_EMAIL)
            prefs.remove(KEY_DISPLAY_NAME)
            prefs.remove(KEY_ID_TOKEN)
            prefs.remove(KEY_REFRESH_TOKEN)
            prefs.remove(KEY_LAST_SYNC)
        }
    }

    override suspend fun signOut() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_SIGNED_IN)
            prefs.remove(KEY_UID)
            prefs.remove(KEY_EMAIL)
            prefs.remove(KEY_DISPLAY_NAME)
            prefs.remove(KEY_ID_TOKEN)
            prefs.remove(KEY_REFRESH_TOKEN)
            prefs.remove(KEY_LAST_SYNC)
            prefs[KEY_IS_GUEST] = true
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

    private suspend fun handleFirebaseAuthResponse(response: FirebaseAuthResponse): AccountResult = when (response) {
        is FirebaseAuthResponse.Authenticated -> {
            val session = response.session
            dataStore.edit { prefs ->
                prefs[KEY_SIGNED_IN] = true
                prefs[KEY_IS_GUEST] = false
                prefs[KEY_AUTH_GATE_DONE] = true
                prefs[KEY_UID] = session.uid
                prefs[KEY_EMAIL] = session.email
                if (session.displayName != null) prefs[KEY_DISPLAY_NAME] = session.displayName else prefs.remove(KEY_DISPLAY_NAME)
                // Do not persist plaintext auth tokens in Preferences DataStore; scrub any legacy values.
                prefs.remove(KEY_ID_TOKEN)
                prefs.remove(KEY_REFRESH_TOKEN)
                prefs.remove(KEY_LAST_SYNC)
            }
            AccountResult.Success
        }
        is FirebaseAuthResponse.NotConfigured -> AccountResult.NotConfigured(response.message)
        is FirebaseAuthResponse.Error -> AccountResult.Failed(response.message)
        FirebaseAuthResponse.ResetEmailSent -> AccountResult.Success
    }

    private fun Preferences.toAccountState(): AccountState {
        val syncConfigured = backend.isConfigured
        val firebaseReady = firebaseAuth.isConfigured
        val signedIn = (syncConfigured || firebaseReady) && this[KEY_SIGNED_IN] == true
        return AccountState(
            isSignedIn = signedIn,
            uid = if (signedIn) this[KEY_UID] else null,
            displayName = if (signedIn) this[KEY_DISPLAY_NAME] else null,
            email = if (signedIn) this[KEY_EMAIL] else null,
            isGuest = !signedIn && (this[KEY_IS_GUEST] == true),
            authGateCompleted = signedIn || this[KEY_AUTH_GATE_DONE] == true,
            autoSync = this[KEY_AUTO_SYNC] ?: true,
            enabledScopes = decodeScopes(this[KEY_SCOPES]),
            lastSyncEpochMs = if (signedIn) this[KEY_LAST_SYNC] else null,
            backendConfigured = syncConfigured,
            firebaseConfigured = firebaseReady,
            googleSignInConfigured = firebaseAuth.isGoogleSignInConfigured,
        )
    }

    // A misbehaving backend must surface as a result, not crash the settings screen.
    private suspend fun callBackend(block: suspend () -> AccountResult): AccountResult = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        AccountResult.Failed(GENERIC_FAILURE_MESSAGE)
    }

    private fun decodeScopes(raw: Set<String>?): Set<SyncScope> =
        raw?.mapNotNullTo(LinkedHashSet()) { name -> SyncScope.entries.firstOrNull { it.name == name } }
            ?: SyncScope.entries.toSet()

    companion object {
        const val INVALID_EMAIL_MESSAGE = "Enter a valid email address"
        const val WEAK_PASSWORD_MESSAGE = "Password must be at least 6 characters"
        const val SIGN_IN_FIRST_MESSAGE = "Sign in to sync this device"
        const val GENERIC_FAILURE_MESSAGE = "Something went wrong. Your data is still on this device."

        private val KEY_SIGNED_IN = booleanPreferencesKey("signed_in")
        private val KEY_IS_GUEST = booleanPreferencesKey("is_guest")
        private val KEY_AUTH_GATE_DONE = booleanPreferencesKey("auth_gate_completed")
        private val KEY_UID = stringPreferencesKey("uid")
        private val KEY_EMAIL = stringPreferencesKey("email")
        private val KEY_DISPLAY_NAME = stringPreferencesKey("display_name")
        private val KEY_ID_TOKEN = stringPreferencesKey("id_token")
        private val KEY_REFRESH_TOKEN = stringPreferencesKey("refresh_token")
        private val KEY_AUTO_SYNC = booleanPreferencesKey("auto_sync")
        private val KEY_SCOPES = stringSetPreferencesKey("enabled_scopes")
        private val KEY_LAST_SYNC = longPreferencesKey("last_sync_epoch_ms")

        fun isValidEmail(email: String): Boolean = email.length <= MAX_EMAIL_CHARS && EMAIL_PATTERN.matches(email)
    }
}
