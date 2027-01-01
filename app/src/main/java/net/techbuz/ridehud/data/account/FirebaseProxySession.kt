package net.techbuz.ridehud.data.account

import android.content.Context
import android.os.SystemClock
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.byteArrayPreferencesKey
import androidx.datastore.preferences.core.edit
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.account.LocalFirstAccountRepository.Companion.verifiedFirebaseUid
import net.techbuz.ridehud.data.group.RideAccount
import net.techbuz.ridehud.data.navigation.BackendProxyAuthHeaders
import net.techbuz.ridehud.data.navigation.BackendProxyAuthProvider
import net.techbuz.ridehud.i18n.AppLocales
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

internal interface RefreshTokenCipher {
    fun encrypt(subject: String, token: String): ByteArray
    fun decrypt(subject: String, ciphertext: ByteArray): String
}

class FirebaseProxySession internal constructor(
    private val store: DataStore<Preferences>,
    private val projectId: String,
    private val cipher: RefreshTokenCipher,
    private val refresh: suspend (String) -> RefreshedToken,
    private val appCheck: suspend () -> String,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    private val context: Context? = null,
) {
    private class Bearer(val ciphertext: ByteArray, val token: String, val expiresAtMs: Long)

    private val refreshMutex = Mutex()
    @Volatile private var login = Any()
    @Volatile private var cached: Bearer? = null

    private fun subject(uid: String) = "firebase:$projectId:$uid"

    internal val subjects = store.data.map { prefs ->
        prefs.verifiedFirebaseUid()?.takeIf { prefs[ENCRYPTED_TOKEN] != null }?.let(::subject)
    }.catch { if (it is IOException) emit(null) else throw it }

    // Unlike [subjects] this keeps an account whose session has ended, and an unreadable store is no answer instead of "signed out".
    internal val rideAccounts = store.data.map { prefs ->
        prefs.verifiedFirebaseUid()?.let { RideAccount(subject(it), hasSession = prefs[ENCRYPTED_TOKEN] != null) }
    }.retryWhen { e, _ -> (e is IOException).also { if (it) delay(READ_AGAIN_MS) } }

    internal fun clear(prefs: MutablePreferences) {
        login = Any()
        cached = null
        prefs.remove(ENCRYPTED_TOKEN)
    }

    internal fun install(prefs: MutablePreferences, session: FirebaseAuthSession) {
        clear(prefs)
        val token = session.refreshToken?.takeIf { it.isNotBlank() } ?: return
        // A failed Keystore operation must never fall back to a plaintext token.
        val sealed = runCatching { cipher.encrypt(subject(session.uid), token) }.getOrNull() ?: return
        prefs[ENCRYPTED_TOKEN] = sealed
    }

    internal fun provider(
        purchaseHeaders: suspend (String) -> BackendProxyAuthHeaders = { BackendProxyAuthHeaders() },
    ) = BackendProxyAuthProvider {
        try {
            val session = login
            val (uid, bearer) = refreshMutex.withLock {
                val snapshot = store.data.first()
                val uid = snapshot.verifiedFirebaseUid() ?: throw InvalidSessionException()
                val ciphertext = snapshot[ENCRYPTED_TOKEN] ?: throw InvalidSessionException()
                if (session !== login) throw InvalidSessionException()
                uid to bearer(uid, ciphertext)
            }
            val attestation = appCheck().takeIf { it.isNotBlank() } ?: throw IOException()
            val purchase = purchaseHeaders(subject(uid))
            // Read the store before comparing logins, so even a new login to the same UID is rejected. A rotated token alone is fine.
            val current = store.data.first()
            if (session !== login || current.verifiedFirebaseUid() != uid || current[ENCRYPTED_TOKEN] == null ||
                elapsedMs() >= bearer.expiresAtMs
            ) {
                throw InvalidSessionException()
            }
            BackendProxyAuthHeaders(
                bearerToken = bearer.token,
                appCheckToken = attestation,
                playPurchaseToken = purchase.playPurchaseToken,
                playProductId = purchase.playProductId,
                playPurchaseType = purchase.playPurchaseType,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidSessionException) {
            throw e
        } catch (_: Exception) {
            val message = context?.let(AppLocales::localizedContext)?.getString(R.string.proxy_verify_failed)
                ?: "Could not verify online access. Try again later."
            throw IOException(message)
        }
    }

    private fun Preferences.matches(uid: String, ciphertext: ByteArray) =
        verifiedFirebaseUid() == uid && this[ENCRYPTED_TOKEN].contentEquals(ciphertext)

    private suspend fun bearer(uid: String, ciphertext: ByteArray): Bearer {
        val now = elapsedMs()
        cached?.let {
            if (it.ciphertext.contentEquals(ciphertext) && it.expiresAtMs > now + 60_000) return it
        }

        // Refresh on first use too, since the pre-verification ID token can still say email_verified=false.
        val token = try {
            val old = try {
                cipher.decrypt(subject(uid), ciphertext)
            } catch (_: IllegalArgumentException) {
                // A truncated IV can fail before the cipher authenticates the payload.
                throw InvalidSessionException()
            } catch (_: java.security.GeneralSecurityException) {
                throw InvalidSessionException()
            }
            val fresh = refresh(old)
            if (fresh.uid != uid || fresh.idToken.isBlank() || fresh.refreshToken.isBlank()) throw InvalidSessionException()
            val seconds = fresh.expiresIn.toLongOrNull()?.takeIf { it in 1..3600 } ?: throw InvalidSessionException()
            val sealed = if (fresh.refreshToken == old) ciphertext else cipher.encrypt(subject(uid), fresh.refreshToken)
            Bearer(sealed, fresh.idToken, now + seconds * 1000)
        } catch (e: InvalidSessionException) {
            store.edit { if (it.matches(uid, ciphertext)) clear(it) }
            throw e
        }

        store.edit {
            if (!it.matches(uid, ciphertext)) throw InvalidSessionException()
            it[ENCRYPTED_TOKEN] = token.ciphertext
            cached = token
        }
        return token
    }

    internal companion object {
        private const val READ_AGAIN_MS = 1_000L
        val ENCRYPTED_TOKEN = byteArrayPreferencesKey("proxy_refresh_v1")
    }
}
