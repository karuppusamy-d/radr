package net.techbuz.ridehud.data.account

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import net.techbuz.ridehud.R
import net.techbuz.ridehud.i18n.AppLocales
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

internal val Context.accountDataStore: DataStore<Preferences> by preferencesDataStore(name = "ridehud_account")

private val NAME_SEPARATOR = Regex("\\s+")
private val EMAIL_PATTERN = Regex("^[A-Za-z0-9._%+-]{1,64}@(?:[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.)+[A-Za-z]{2,63}$")
private const val MAX_EMAIL_CHARS = 254
private const val MIN_PASSWORD_CHARS = 6

enum class SyncScope(val title: String, val titleRes: Int) {
    SAVED_PINS_ROUTES("Saved Pins & Routes", R.string.account_scope_saved_pins),
    THEMES_LAYERS("Custom Themes & Map Layers", R.string.account_scope_themes_layers),
    RIDER_WATCH_PREFS("Rider & Watch HUD Prefs", R.string.account_scope_rider_watch_prefs),
    RIDE_HISTORY("Ride History Log", R.string.account_scope_ride_history),
    ;

    fun displayTitle(context: Context): String = AppLocales.localizedContext(context).getString(titleRes)
}

enum class AccountSyncBadge {
    SIGN_IN_AGAIN,
    SYNCED,
    SIGNED_IN,
    GUEST,
    LOCAL_ONLY,
}

enum class SignInMethod { PASSKEY, GOOGLE, EMAIL }

// In-memory only: never persisted to DataStore because it holds a transient verification session idToken.
data class PendingEmailVerification(
    val uid: String,
    val email: String,
    val displayName: String?,
    val idToken: String,
    val verificationEmailSent: Boolean,
    internal val refreshToken: String? = null,
    // Copies keep this identity; a repeated sign-in gets a new one even when Firebase returns equal values.
    internal val challenge: Any = Any(),
) {
    override fun toString() = "PendingEmailVerification(redacted)"
}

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
    // The account is still known, but online requests fail until the rider signs in again.
    val onlineSessionEnded: Boolean = false,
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

    val syncBadgeKind: AccountSyncBadge
        get() = when {
            onlineSessionEnded -> AccountSyncBadge.SIGN_IN_AGAIN
            isSignedIn && backendConfigured && lastSyncEpochMs != null -> AccountSyncBadge.SYNCED
            isSignedIn -> AccountSyncBadge.SIGNED_IN
            isGuest -> AccountSyncBadge.GUEST
            else -> AccountSyncBadge.LOCAL_ONLY
        }

    val syncBadge: String
        get() = when (syncBadgeKind) {
            AccountSyncBadge.SIGN_IN_AGAIN -> "Sign In Again"
            AccountSyncBadge.SYNCED -> "Synced"
            AccountSyncBadge.SIGNED_IN -> "Signed In"
            AccountSyncBadge.GUEST -> "Guest"
            AccountSyncBadge.LOCAL_ONLY -> "Local Only"
        }

    fun syncBadge(context: Context): String {
        val localized = AppLocales.localizedContext(context)
        val resId = when (syncBadgeKind) {
            AccountSyncBadge.SIGN_IN_AGAIN -> R.string.account_badge_sign_in_again
            AccountSyncBadge.SYNCED -> R.string.account_badge_synced
            AccountSyncBadge.SIGNED_IN -> R.string.account_badge_signed_in
            AccountSyncBadge.GUEST -> R.string.account_badge_guest
            AccountSyncBadge.LOCAL_ONLY -> R.string.account_badge_local_only
        }
        return localized.getString(resId)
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
    data class VerificationRequired(
        val email: String,
        val emailSent: Boolean,
        val message: String,
    ) : AccountResult
    data class PasswordResetReady(val email: String, val oobCode: String) : AccountResult
    data class NotConfigured(val message: String) : AccountResult
    data class Failed(val message: String) : AccountResult
}

interface CloudSyncBackend {
    val isConfigured: Boolean

    suspend fun signIn(method: SignInMethod, email: String?): AccountResult

    suspend fun push(scopes: Set<SyncScope>): AccountResult
}

object UnconfiguredCloudSyncBackend : CloudSyncBackend {
    private const val MESSAGE = "Cloud sync is not set up in this build. RideHud keeps everything on this device."

    override val isConfigured: Boolean = false

    override suspend fun signIn(method: SignInMethod, email: String?): AccountResult = AccountResult.NotConfigured(MESSAGE)

    override suspend fun push(scopes: Set<SyncScope>): AccountResult = AccountResult.NotConfigured(MESSAGE)
}

interface AccountRepository {
    val state: Flow<AccountState>
    val pendingVerification: StateFlow<PendingEmailVerification?>

    suspend fun signIn(method: SignInMethod, email: String? = null): AccountResult

    suspend fun signInWithEmailPassword(email: String, password: String): AccountResult

    suspend fun signUpWithEmailPassword(email: String, password: String, displayName: String? = null): AccountResult

    suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String? = null,
        fallbackEmail: String? = null,
        fallbackDisplayName: String? = null,
    ): AccountResult

    suspend fun resendVerificationEmail(): AccountResult

    suspend fun checkEmailVerification(): AccountResult

    suspend fun applyEmailVerificationCode(rawLinkOrCode: String): AccountResult

    fun clearPendingVerification()

    suspend fun sendPasswordReset(email: String): AccountResult

    suspend fun verifyPasswordResetCode(rawLinkOrCode: String): AccountResult

    suspend fun confirmPasswordReset(rawLinkOrCode: String, newPassword: String): AccountResult

    suspend fun continueAsGuest()

    suspend fun signOut()

    // Both ask the rider to sign in once more, so that an unlocked phone is not enough and Firebase accepts the deletion.
    suspend fun deleteAccount(password: String): AccountResult

    suspend fun deleteAccountWithGoogle(idToken: String, rawNonce: String?, email: String?): AccountResult

    suspend fun setAutoSync(enabled: Boolean)

    suspend fun setScopeEnabled(scope: SyncScope, enabled: Boolean)

    suspend fun syncNow(): AccountResult
}

// Identity fields live only in this DataStore and are never logged; Guest Mode keeps everything local-first.
class LocalFirstAccountRepository(
    private val dataStore: DataStore<Preferences>,
    private val backend: CloudSyncBackend = UnconfiguredCloudSyncBackend,
    private val firebaseAuth: FirebaseAuthClient = FirebaseAuthRestClient(apiKey = ""),
    private val proxySession: FirebaseProxySession? = null,
    private val context: Context? = null,
    // Whatever needs the session once more, such as leaving a group ride. It has to end by itself soon.
    private val beforeSignOut: suspend () -> Unit = {},
    private val afterDeletion: suspend () -> Unit = {},
) : AccountRepository {
    constructor(
        context: Context,
        firebaseAuth: FirebaseAuthClient = FirebaseAuthRestClient(apiKey = ""),
    ) : this(context.applicationContext.accountDataStore, UnconfiguredCloudSyncBackend, firebaseAuth, context = context.applicationContext)

    private fun localized(): Context? = context?.let(AppLocales::localizedContext)

    private fun msg(resId: Int, fallback: String, vararg args: Any): String =
        localized()?.getString(resId, *args) ?: fallback

    private fun cloudUnconfiguredFallback(raw: String): String =
        if (backend === UnconfiguredCloudSyncBackend) msg(R.string.account_cloud_unconfigured, raw) else raw

    private val _pendingVerification = MutableStateFlow<PendingEmailVerification?>(null)
    override val pendingVerification: StateFlow<PendingEmailVerification?> = _pendingVerification.asStateFlow()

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
        if (method == SignInMethod.EMAIL && validEmail == null) {
            return AccountResult.Failed(msg(R.string.account_invalid_email, INVALID_EMAIL_MESSAGE))
        }
        val result = callBackend { backend.signIn(method, validEmail) }
        val localizedResult = if (result is AccountResult.NotConfigured) {
            result.copy(message = cloudUnconfiguredFallback(result.message))
        } else {
            result
        }
        if (localizedResult is AccountResult.Success && backend.isConfigured) {
            _pendingVerification.value = null
            dataStore.edit { prefs ->
                clearProxySession(prefs)
                prefs.remove(KEY_UID)
                prefs[KEY_SIGNED_IN] = true
                prefs[KEY_EMAIL_VERIFIED] = true
                prefs[KEY_IS_GUEST] = false
                prefs[KEY_AUTH_GATE_DONE] = true
                if (validEmail != null) prefs[KEY_EMAIL] = validEmail else prefs.remove(KEY_EMAIL)
                prefs.remove(KEY_DISPLAY_NAME)
                prefs.remove(KEY_LAST_SYNC)
            }
        }
        return localizedResult
    }

    override suspend fun signInWithEmailPassword(email: String, password: String): AccountResult {
        val trimmed = email.trim()
        if (!isValidEmail(trimmed)) return AccountResult.Failed(msg(R.string.account_invalid_email, INVALID_EMAIL_MESSAGE))
        if (password.length < MIN_PASSWORD_CHARS) return AccountResult.Failed(msg(R.string.account_weak_password, WEAK_PASSWORD_MESSAGE))
        val response = try {
            firebaseAuth.signInWithPassword(trimmed, password)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
        return handleFirebaseAuthResponse(response)
    }

    override suspend fun signUpWithEmailPassword(email: String, password: String, displayName: String?): AccountResult {
        val trimmed = email.trim()
        if (!isValidEmail(trimmed)) return AccountResult.Failed(msg(R.string.account_invalid_email, INVALID_EMAIL_MESSAGE))
        if (password.length < MIN_PASSWORD_CHARS) return AccountResult.Failed(msg(R.string.account_weak_password, WEAK_PASSWORD_MESSAGE))
        val response = try {
            firebaseAuth.signUpWithPassword(trimmed, password, displayName?.trim()?.takeIf { it.isNotEmpty() })
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
        return handleFirebaseAuthResponse(response)
    }

    override suspend fun signInWithGoogleIdToken(
        idToken: String,
        rawNonce: String?,
        fallbackEmail: String?,
        fallbackDisplayName: String?,
    ): AccountResult {
        if (idToken.isBlank()) return AccountResult.Failed(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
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
            FirebaseAuthResponse.Error(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
        return handleFirebaseAuthResponse(response)
    }

    override suspend fun resendVerificationEmail(): AccountResult {
        val pending = _pendingVerification.value
            ?: return AccountResult.Failed(msg(R.string.account_no_pending_verification, NO_PENDING_VERIFICATION_MESSAGE))
        val response = try {
            firebaseAuth.sendEmailVerification(pending.idToken)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
        return when (response) {
            FirebaseAuthResponse.VerificationEmailSent -> {
                val current = _pendingVerification.value
                if (current?.challenge !== pending.challenge ||
                    !_pendingVerification.compareAndSet(current, current.copy(verificationEmailSent = true))
                ) return AccountResult.Failed(msg(R.string.account_no_pending_verification, NO_PENDING_VERIFICATION_MESSAGE))
                AccountResult.Info(
                    msg(
                        R.string.account_verification_resent,
                        "Verification email resent to ${pending.email}. Check your inbox or spam folder.",
                        pending.email,
                    ),
                )
            }
            is FirebaseAuthResponse.NotConfigured -> AccountResult.NotConfigured(response.message)
            is FirebaseAuthResponse.Error -> AccountResult.Failed(response.message)
            else -> AccountResult.Failed(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
    }

    override suspend fun checkEmailVerification(): AccountResult {
        val pending = _pendingVerification.value
            ?: return AccountResult.Failed(msg(R.string.account_no_pending_verification, NO_PENDING_VERIFICATION_MESSAGE))
        return checkEmailVerification(pending)
    }

    private suspend fun checkEmailVerification(pending: PendingEmailVerification): AccountResult {
        val response = try {
            firebaseAuth.checkEmailVerified(
                idToken = pending.idToken,
                fallbackEmail = pending.email,
                fallbackDisplayName = pending.displayName,
                fallbackRefreshToken = pending.refreshToken,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
        return when (response) {
            is FirebaseAuthResponse.Authenticated -> handleFirebaseAuthResponse(response, pending)
            is FirebaseAuthResponse.EmailVerificationRequired -> {
                AccountResult.Failed(
                    msg(
                        R.string.account_email_not_verified_yet,
                        "Email is not verified yet. Open the link in ${pending.email} and tap again.",
                        pending.email,
                    ),
                )
            }
            is FirebaseAuthResponse.NotConfigured -> AccountResult.NotConfigured(response.message)
            is FirebaseAuthResponse.Error -> AccountResult.Failed(response.message)
            else -> AccountResult.Failed(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
    }

    override suspend fun applyEmailVerificationCode(rawLinkOrCode: String): AccountResult {
        val parsed = AuthActionLinkParser.parse(rawLinkOrCode)
            ?: return AccountResult.Failed(msg(R.string.account_invalid_action_code, INVALID_ACTION_CODE_MESSAGE))
        val pending = _pendingVerification.value
        val response = try {
            firebaseAuth.applyEmailVerificationCode(parsed.oobCode)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
        return when (response) {
            is FirebaseAuthResponse.EmailVerified -> {
                val matchesPending = pending != null && _pendingVerification.value?.challenge === pending.challenge &&
                    response.email.isNotBlank() &&
                    response.email.equals(pending.email, ignoreCase = true)
                if (matchesPending) {
                    val checked = checkEmailVerification(pending)
                    if (checked is AccountResult.Success) return checked
                }
                val emailLabel = response.email.ifBlank { msg(R.string.account_your_email, "Your email") }
                AccountResult.Info(
                    msg(
                        R.string.account_email_verified,
                        "$emailLabel is verified! Sign in with your email and password.",
                        emailLabel,
                    ),
                )
            }
            is FirebaseAuthResponse.NotConfigured -> AccountResult.NotConfigured(response.message)
            is FirebaseAuthResponse.Error -> AccountResult.Failed(response.message)
            else -> AccountResult.Failed(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
    }

    override fun clearPendingVerification() {
        _pendingVerification.value = null
    }

    override suspend fun sendPasswordReset(email: String): AccountResult {
        val trimmed = email.trim()
        if (!isValidEmail(trimmed)) return AccountResult.Failed(msg(R.string.account_invalid_email, INVALID_EMAIL_MESSAGE))
        val response = try {
            firebaseAuth.sendPasswordReset(trimmed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
        return when (response) {
            FirebaseAuthResponse.ResetEmailSent -> AccountResult.Info(
                msg(
                    R.string.account_password_reset_sent,
                    "Reset email sent to $trimmed. Open the link to return to RideHud or paste the link/code below.",
                    trimmed,
                ),
            )
            is FirebaseAuthResponse.NotConfigured -> AccountResult.NotConfigured(response.message)
            is FirebaseAuthResponse.Error -> AccountResult.Failed(response.message)
            else -> AccountResult.Success
        }
    }

    override suspend fun verifyPasswordResetCode(rawLinkOrCode: String): AccountResult {
        val parsed = AuthActionLinkParser.parse(rawLinkOrCode)
            ?: return AccountResult.Failed(msg(R.string.account_invalid_action_code, INVALID_ACTION_CODE_MESSAGE))
        val response = try {
            firebaseAuth.verifyPasswordResetCode(parsed.oobCode)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
        return when (response) {
            is FirebaseAuthResponse.PasswordResetCodeValid ->
                AccountResult.PasswordResetReady(email = response.email, oobCode = parsed.oobCode)
            is FirebaseAuthResponse.NotConfigured -> AccountResult.NotConfigured(response.message)
            is FirebaseAuthResponse.Error -> AccountResult.Failed(response.message)
            else -> AccountResult.Failed(msg(R.string.account_invalid_action_code, INVALID_ACTION_CODE_MESSAGE))
        }
    }

    override suspend fun confirmPasswordReset(rawLinkOrCode: String, newPassword: String): AccountResult {
        val parsed = AuthActionLinkParser.parse(rawLinkOrCode)
            ?: return AccountResult.Failed(msg(R.string.account_invalid_action_code, INVALID_ACTION_CODE_MESSAGE))
        if (newPassword.length < MIN_PASSWORD_CHARS) return AccountResult.Failed(msg(R.string.account_weak_password, WEAK_PASSWORD_MESSAGE))
        val response = try {
            firebaseAuth.confirmPasswordReset(parsed.oobCode, newPassword)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FirebaseAuthResponse.Error(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
        return when (response) {
            FirebaseAuthResponse.PasswordResetConfirmed ->
                AccountResult.Info(msg(R.string.account_password_updated, "Password updated! Sign in with your new password."))
            is FirebaseAuthResponse.NotConfigured -> AccountResult.NotConfigured(response.message)
            is FirebaseAuthResponse.Error -> AccountResult.Failed(response.message)
            else -> AccountResult.Failed(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
    }

    private fun clearProxySession(prefs: MutablePreferences) {
        if (proxySession != null) proxySession.clear(prefs) else prefs.remove(FirebaseProxySession.ENCRYPTED_TOKEN)
    }

    override suspend fun continueAsGuest() {
        beforeSignOut()
        _pendingVerification.value = null
        dataStore.edit { prefs ->
            prefs[KEY_SIGNED_IN] = false
            prefs.remove(KEY_EMAIL_VERIFIED)
            prefs[KEY_IS_GUEST] = true
            prefs[KEY_AUTH_GATE_DONE] = true
            clearProxySession(prefs)
            prefs.remove(KEY_UID)
            prefs.remove(KEY_EMAIL)
            prefs.remove(KEY_DISPLAY_NAME)
            prefs.remove(KEY_ID_TOKEN)
            prefs.remove(KEY_REFRESH_TOKEN)
            prefs.remove(KEY_LAST_SYNC)
        }
    }

    override suspend fun signOut() {
        beforeSignOut()
        _pendingVerification.value = null
        dataStore.edit(::forgetAccount)
    }

    private fun forgetAccount(prefs: MutablePreferences) {
        prefs.remove(KEY_SIGNED_IN)
        prefs.remove(KEY_EMAIL_VERIFIED)
        clearProxySession(prefs)
        prefs.remove(KEY_UID)
        prefs.remove(KEY_EMAIL)
        prefs.remove(KEY_DISPLAY_NAME)
        prefs.remove(KEY_ID_TOKEN)
        prefs.remove(KEY_REFRESH_TOKEN)
        prefs.remove(KEY_LAST_SYNC)
        prefs[KEY_IS_GUEST] = true
    }

    override suspend fun deleteAccount(password: String): AccountResult =
        deleteAccount { email -> firebaseAuth.signInWithPassword(email, password) }

    override suspend fun deleteAccountWithGoogle(idToken: String, rawNonce: String?, email: String?): AccountResult =
        deleteAccount { accountEmail ->
            // Firebase would create a new account for a Google address it does not know.
            if (!email.equals(accountEmail, ignoreCase = true)) return@deleteAccount null
            firebaseAuth.signInWithGoogleIdToken(idToken, rawNonce, fallbackEmail = email)
        }

    private suspend fun deleteAccount(signInAgain: suspend (email: String) -> FirebaseAuthResponse?): AccountResult = callBackend {
        val current = state.first()
        val uid = current.uid
        val email = current.email
        if (uid == null || email.isNullOrBlank()) return@callBackend AccountResult.Failed(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        val otherAccount = AccountResult.Failed(
            msg(R.string.account_delete_other_account, "That is a different account. Use $email.", email),
        )
        val session = when (val response = signInAgain(email)) {
            null -> return@callBackend otherAccount
            is FirebaseAuthResponse.Authenticated -> response.session
            is FirebaseAuthResponse.NotConfigured -> return@callBackend AccountResult.NotConfigured(response.message)
            is FirebaseAuthResponse.Error -> return@callBackend AccountResult.Failed(response.message)
            else -> return@callBackend AccountResult.Failed(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        }
        if (session.uid != uid) return@callBackend otherAccount
        // Leaving a group ride needs the account, so it cannot wait until the deletion has worked.
        beforeSignOut()
        when (val response = firebaseAuth.deleteAccount(session.idToken)) {
            FirebaseAuthResponse.AccountDeleted -> {
                _pendingVerification.value = null
                dataStore.edit { prefs -> if (prefs[KEY_UID] == uid) forgetAccount(prefs) }
                afterDeletion()
                AccountResult.Info(msg(R.string.account_deleted, "Your account is deleted."))
            }
            is FirebaseAuthResponse.NotConfigured -> AccountResult.NotConfigured(response.message)
            is FirebaseAuthResponse.Error -> AccountResult.Failed(response.message)
            else -> AccountResult.Failed(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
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
        if (backend.isConfigured && !current.isSignedIn) {
            return AccountResult.Failed(msg(R.string.account_sign_in_first, SIGN_IN_FIRST_MESSAGE))
        }
        val result = callBackend { backend.push(current.enabledScopes) }
        val localizedResult = if (result is AccountResult.NotConfigured) {
            result.copy(message = cloudUnconfiguredFallback(result.message))
        } else {
            result
        }
        if (localizedResult is AccountResult.Success && current.isSignedIn) {
            dataStore.edit { it[KEY_LAST_SYNC] = System.currentTimeMillis() }
        }
        return localizedResult
    }

    private suspend fun handleFirebaseAuthResponse(
        response: FirebaseAuthResponse,
        pending: PendingEmailVerification? = null,
    ): AccountResult = when (response) {
        is FirebaseAuthResponse.Authenticated -> if (!response.session.emailVerified || response.session.uid.isBlank()) {
            AccountResult.Failed(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
        } else {
            val session = response.session
            var installed = false
            dataStore.edit { prefs ->
                // Consume the original challenge inside the serialized account edit. A resend may have updated its sent flag.
                if (pending != null) {
                    val current = _pendingVerification.value
                    if (current?.challenge !== pending.challenge || session.uid != pending.uid ||
                        !_pendingVerification.compareAndSet(current, null)
                    ) return@edit
                } else {
                    _pendingVerification.value = null
                }
                prefs[KEY_SIGNED_IN] = true
                prefs[KEY_EMAIL_VERIFIED] = true
                prefs[KEY_IS_GUEST] = false
                prefs[KEY_AUTH_GATE_DONE] = true
                if (proxySession == null) clearProxySession(prefs) else proxySession.install(prefs, session)
                prefs[KEY_UID] = session.uid
                prefs[KEY_EMAIL] = session.email
                if (session.displayName != null) prefs[KEY_DISPLAY_NAME] = session.displayName else prefs.remove(KEY_DISPLAY_NAME)
                // Do not persist plaintext auth tokens in Preferences DataStore; scrub any legacy values.
                prefs.remove(KEY_ID_TOKEN)
                prefs.remove(KEY_REFRESH_TOKEN)
                prefs.remove(KEY_LAST_SYNC)
                installed = true
            }
            if (installed) {
                AccountResult.Success
            } else {
                AccountResult.Failed(msg(R.string.account_no_pending_verification, NO_PENDING_VERIFICATION_MESSAGE))
            }
        }
        is FirebaseAuthResponse.EmailVerificationRequired -> {
            val session = response.session
            _pendingVerification.value = PendingEmailVerification(
                uid = session.uid,
                email = session.email,
                displayName = session.displayName,
                idToken = session.idToken,
                verificationEmailSent = response.verificationEmailSent,
                refreshToken = session.refreshToken,
            )
            val msg = if (response.verificationEmailSent) {
                msg(
                    R.string.account_verification_link_sent,
                    "We sent a verification link to ${session.email}. Verify your email to finish signing in.",
                    session.email,
                )
            } else {
                msg(
                    R.string.account_verify_before_signin,
                    "Please verify ${session.email} before signing in. You can resend the verification email below.",
                    session.email,
                )
            }
            AccountResult.VerificationRequired(
                email = session.email,
                emailSent = response.verificationEmailSent,
                message = msg,
            )
        }
        is FirebaseAuthResponse.NotConfigured -> AccountResult.NotConfigured(response.message)
        is FirebaseAuthResponse.Error -> AccountResult.Failed(response.message)
        FirebaseAuthResponse.ResetEmailSent,
        FirebaseAuthResponse.VerificationEmailSent,
        is FirebaseAuthResponse.EmailVerified,
        is FirebaseAuthResponse.PasswordResetCodeValid,
        FirebaseAuthResponse.PasswordResetConfirmed,
        FirebaseAuthResponse.AccountDeleted,
        -> AccountResult.Success
    }

    private fun Preferences.toAccountState(): AccountState {
        val syncConfigured = backend.isConfigured
        val firebaseReady = firebaseAuth.isConfigured
        // Firebase sessions carry a persisted uid; require email_verified=true even when cloud sync is also configured.
        val isFirebaseSession = this[KEY_UID] != null
        val signedIn = when {
            this[KEY_SIGNED_IN] != true -> false
            isFirebaseSession -> firebaseReady && this[KEY_EMAIL_VERIFIED] == true
            syncConfigured -> true
            else -> false
        }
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
            onlineSessionEnded = signedIn && isFirebaseSession && proxySession != null && this[FirebaseProxySession.ENCRYPTED_TOKEN] == null,
        )
    }

    // A misbehaving backend must surface as a result, not crash the settings screen.
    private suspend fun callBackend(block: suspend () -> AccountResult): AccountResult = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        AccountResult.Failed(msg(R.string.account_generic_failure, GENERIC_FAILURE_MESSAGE))
    }

    private fun decodeScopes(raw: Set<String>?): Set<SyncScope> =
        raw?.mapNotNullTo(LinkedHashSet()) { name -> SyncScope.entries.firstOrNull { it.name == name } }
            ?: SyncScope.entries.toSet()

    companion object {
        const val INVALID_EMAIL_MESSAGE = "Enter a valid email address"
        const val WEAK_PASSWORD_MESSAGE = "Password must be at least 6 characters"
        const val SIGN_IN_FIRST_MESSAGE = "Sign in to sync this device"
        const val NO_PENDING_VERIFICATION_MESSAGE = "Sign in or create an account first to verify your email."
        const val INVALID_ACTION_CODE_MESSAGE = "Paste the full link or code from your Firebase email."
        const val GENERIC_FAILURE_MESSAGE = "Something went wrong. Your data is still on this device."

        private val KEY_SIGNED_IN = booleanPreferencesKey("signed_in")
        private val KEY_EMAIL_VERIFIED = booleanPreferencesKey("email_verified")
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

        internal fun Preferences.verifiedFirebaseUid(): String? =
            this[KEY_UID]?.takeIf { this[KEY_SIGNED_IN] == true && this[KEY_EMAIL_VERIFIED] == true && this[KEY_IS_GUEST] != true }

        fun isValidEmail(email: String): Boolean = email.length <= MAX_EMAIL_CHARS && EMAIL_PATTERN.matches(email)
    }
}
