package net.techbuz.ridehud.data.account

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import net.techbuz.ridehud.data.group.RideAccount
import net.techbuz.ridehud.data.navigation.BackendProxyAuthHeaders
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class FirebaseProxySessionTest {
    @get:Rule val tmp = TemporaryFolder()

    private var uid = "rider-A"
    private var verified = true
    private var clock = 0L
    private var checks = 0
    private var status = 200
    private var refreshError = "INVALID_REFRESH_TOKEN"
    private val exchanges = mutableListOf<String>()
    private val auth = FirebaseAuthRestClient(
        apiKey = "test",
        googleWebClientId = "test",
        httpClient = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            var code = 200
            val body = when (request.url.encodedPath) {
                "/v1/accounts:signInWithPassword", "/v1/accounts:signInWithIdp" ->
                    """{"localId":"$uid","idToken":"original","refreshToken":"refresh+$uid","emailVerified":$verified}"""
                "/v1/accounts:lookup" -> """{"users":[{"localId":"$uid","emailVerified":$verified}]}"""
                "/v1/token" -> {
                    assertEquals("securetoken.googleapis.com", request.url.host)
                    assertEquals("test", request.url.queryParameter("key"))
                    val form = request.body as FormBody
                    assertEquals("refresh_token", form.value(0))
                    assertEquals("refresh_token", form.name(1))
                    exchanges += form.value(1)
                    code = status
                    if (code == 200) {
                        """{"id_token":"new-${exchanges.size}","user_id":"$uid","refresh_token":"next-$uid","expires_in":"3600"}"""
                    } else {
                        """{"error":{"message":"$refreshError"}}"""
                    }
                }
                else -> error("Unexpected Firebase request")
            }
            Response.Builder().request(request).code(code).protocol(Protocol.HTTP_1_1).message("test")
                .body(body.toResponseBody()).build()
        }.build(),
    )
    private val cipher = object : RefreshTokenCipher {
        private val entries = mutableListOf<Pair<String, String>>()
        override fun encrypt(subject: String, token: String): ByteArray {
            entries += subject to token
            return byteArrayOf(entries.lastIndex.toByte())
        }
        override fun decrypt(subject: String, ciphertext: ByteArray): String {
            require(ciphertext.size == 1)
            val entry = entries[ciphertext.single().toInt()]
            assertEquals(entry.first, subject)
            return entry.second
        }
    }
    private lateinit var store: DataStore<Preferences>

    private fun TestScope.createStore() {
        store = PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "account.preferences_pb") }
    }

    private fun session(
        refresh: suspend (String) -> RefreshedToken = auth::refresh,
        appCheck: suspend () -> String = { "app-${++checks}" },
    ) = FirebaseProxySession(store, "demo", cipher, refresh, appCheck, elapsedMs = { clock })

    private fun account(session: FirebaseProxySession) =
        LocalFirstAccountRepository(store, firebaseAuth = auth, proxySession = session)

    private class DelayedVerification(private val client: FirebaseAuthClient) : FirebaseAuthClient by client {
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()

        override suspend fun checkEmailVerified(
            idToken: String,
            fallbackEmail: String,
            fallbackDisplayName: String?,
            fallbackRefreshToken: String?,
        ): FirebaseAuthResponse {
            val reply = client.checkEmailVerified(idToken, fallbackEmail, fallbackDisplayName, fallbackRefreshToken)
            started.complete(Unit)
            resume.await()
            return reply
        }

        override suspend fun applyEmailVerificationCode(oobCode: String): FirebaseAuthResponse {
            started.complete(Unit)
            resume.await()
            return FirebaseAuthResponse.EmailVerified("rider@example.org")
        }

        override suspend fun sendEmailVerification(idToken: String): FirebaseAuthResponse {
            started.complete(Unit)
            resume.await()
            return FirebaseAuthResponse.VerificationEmailSent
        }
    }

    private suspend fun pendingAccount(session: FirebaseProxySession, delayed: DelayedVerification): AccountRepository {
        val account = LocalFirstAccountRepository(store, firebaseAuth = delayed, proxySession = session)
        verified = false
        assertTrue(account.signInWithEmailPassword("rider@example.org", "test123") is AccountResult.VerificationRequired)
        verified = true
        return account
    }

    @Test
    fun lateVerificationCannotUndoGuest() = runTest {
        createStore()
        val session = session()
        val delayed = DelayedVerification(auth)
        val account = pendingAccount(session, delayed)
        val result = async { account.checkEmailVerification() }
        delayed.started.await()
        account.continueAsGuest()
        delayed.resume.complete(Unit)
        val reply = result.await()
        assertNull(session.subjects.first())
        assertTrue(account.state.first().isGuest)
        assertTrue(reply is AccountResult.Failed)
    }

    @Test
    fun lateVerificationCannotReplaceNewLogin() = runTest {
        createStore()
        val session = session()
        val delayed = DelayedVerification(auth)
        val account = pendingAccount(session, delayed)
        val result = async { account.checkEmailVerification() }
        delayed.started.await()
        uid = "rider-B"
        assertEquals(AccountResult.Success, account.signInWithGoogleIdToken("other"))
        delayed.resume.complete(Unit)
        val reply = result.await()
        assertEquals("firebase:demo:rider-B", session.subjects.first())
        assertTrue(reply is AccountResult.Failed)
        session.provider().getHeaders()
        assertEquals(listOf("refresh+rider-B"), exchanges)
    }

    @Test
    fun staleCheckCannotConsumeARepeatedChallengeForTheSameAccount() = runTest {
        createStore()
        val session = session()
        val delayed = DelayedVerification(auth)
        val account = pendingAccount(session, delayed)
        val result = async { account.checkEmailVerification() }
        delayed.started.await()
        account.clearPendingVerification()
        verified = false
        assertTrue(account.signInWithEmailPassword("rider@example.org", "test123") is AccountResult.VerificationRequired)
        val replacement = account.pendingVerification.value
        delayed.resume.complete(Unit)
        result.await()
        assertNull(session.subjects.first())
        assertEquals(replacement, account.pendingVerification.value)
    }

    @Test
    fun lateVerificationLinkCannotConsumeANewerChallenge() = runTest {
        createStore()
        val session = session()
        val delayed = DelayedVerification(auth)
        val account = pendingAccount(session, delayed)
        val result = async { account.applyEmailVerificationCode("VerifyCode_1234567890") }
        delayed.started.await()
        account.continueAsGuest()
        verified = false
        assertTrue(account.signInWithEmailPassword("rider@example.org", "test123") is AccountResult.VerificationRequired)
        verified = true
        delayed.resume.complete(Unit)
        result.await()
        assertNull(session.subjects.first())
        assertEquals("rider@example.org", account.pendingVerification.value?.email)
    }

    @Test
    fun lateResendCannotReviveCancelledVerification() = runTest {
        createStore()
        val delayed = DelayedVerification(auth)
        val account = pendingAccount(session(), delayed)
        val result = async { account.resendVerificationEmail() }
        delayed.started.await()
        account.clearPendingVerification()
        delayed.resume.complete(Unit)
        val reply = result.await()
        assertNull(account.pendingVerification.value)
        assertTrue(reply is AccountResult.Failed)
    }

    @Test
    fun resendDuringVerificationKeepsTheSameChallenge() = runTest {
        createStore()
        val session = session()
        val delayed = DelayedVerification(auth)
        val account = pendingAccount(session, delayed)
        // Started first, so it also resumes first and replaces the pending value before the check completes.
        val resend = async { account.resendVerificationEmail() }
        val check = async { account.checkEmailVerification() }
        delayed.started.await()
        testScheduler.runCurrent()
        delayed.resume.complete(Unit)
        assertTrue(resend.await() is AccountResult.Info)
        assertEquals(AccountResult.Success, check.await())
        assertNull(account.pendingVerification.value)
        assertEquals("firebase:demo:rider-A", session.subjects.first())
    }

    @Test
    fun overlappingResendsBothSucceed() = runTest {
        createStore()
        val delayed = DelayedVerification(auth)
        val account = pendingAccount(session(), delayed)
        val resends = List(2) { async { account.resendVerificationEmail() } }
        delayed.started.await()
        testScheduler.runCurrent()
        delayed.resume.complete(Unit)
        resends.forEach { assertTrue(it.await() is AccountResult.Info) }
        assertEquals(true, account.pendingVerification.value?.verificationEmailSent)
    }

    @Test
    fun truncatedCiphertextClearsOnlyTheInvalidProxySession() = runTest {
        createStore()
        val session = session()
        val account = account(session)
        account.signInWithGoogleIdToken("google")
        store.edit { it[FirebaseProxySession.ENCRYPTED_TOKEN] = byteArrayOf() }
        val failure = runCatching { session.provider().getHeaders() }.exceptionOrNull()
        assertNull(session.subjects.first())
        assertTrue(failure is InvalidSessionException)
        assertNull(store.data.first()[FirebaseProxySession.ENCRYPTED_TOKEN])
        assertEquals(uid, account.state.first().uid)
        assertTrue(exchanges.isEmpty())
    }

    @Test
    fun verifiedEmailRefreshesAfterVerificationAndAcrossRestarts() = runTest {
        createStore()
        val session = session()
        val provider = session.provider()
        val account = account(session)
        account.continueAsGuest()
        assertTrue(runCatching { provider.getHeaders() }.exceptionOrNull() is InvalidSessionException)
        verified = false
        assertTrue(account.signInWithEmailPassword("rider@example.org", "test123") is AccountResult.VerificationRequired)
        assertNull(session.subjects.first())
        assertTrue(runCatching { provider.getHeaders() }.isFailure)
        assertEquals(0, checks)
        assertTrue(exchanges.isEmpty())

        verified = true
        assertEquals(AccountResult.Success, account.checkEmailVerification())
        assertEquals("firebase:demo:rider-A", session.subjects.first())
        val first = async { provider.getHeaders() }
        val second = async { provider.getHeaders() }
        assertEquals("new-1", first.await().bearerToken)
        assertEquals("new-1", second.await().bearerToken)
        assertEquals(2, checks)
        assertEquals(listOf("refresh+rider-A"), exchanges)
        clock = 3_550_000
        assertEquals("new-2", provider.getHeaders().bearerToken)
        assertEquals("new-3", session().provider().getHeaders().bearerToken)
        assertEquals(listOf("refresh+rider-A", "next-rider-A", "next-rider-A"), exchanges)
        val persisted = store.data.first().asMap().values
        assertFalse(persisted.any { it is String && (it.contains("rider-A") && it != uid || it.contains("new-")) })

        account.signOut()
        assertNull(session.subjects.first())
        assertTrue(runCatching { provider.getHeaders() }.isFailure)
        assertTrue(runCatching { session().provider().getHeaders() }.isFailure)
    }

    @Test
    fun googleSessionComposesOnlyPurchaseFieldsAndRejectsAccountSwitchDuringLookup() = runTest {
        createStore()
        val session = session()
        val account = account(session)
        assertEquals(AccountResult.Success, account.signInWithGoogleIdToken("google"))
        val receipt = BackendProxyAuthHeaders("wrong", "wrong", "wrong", "receipt", "pro", "inapp")
        val combined = session.provider { expected ->
            assertEquals("firebase:demo:rider-A", expected)
            receipt
        }.getHeaders()
        assertEquals(BackendProxyAuthHeaders("new-1", "app-1", null, "receipt", "pro", "inapp"), combined)
        assertNull(session.provider().getHeaders().playPurchaseToken)
        assertFalse(combined.toString().contains("receipt"))

        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val pending = async {
            runCatching {
                session.provider {
                    started.complete(Unit)
                    resume.await()
                    receipt
                }.getHeaders()
            }
        }
        started.await()
        uid = "rider-B"
        account.signInWithGoogleIdToken("google-other")
        resume.complete(Unit)
        assertTrue(pending.await().exceptionOrNull() is InvalidSessionException)
        assertEquals("firebase:demo:rider-B", session.subjects.first())
        assertEquals("new-2", session.provider().getHeaders().bearerToken)
        account.continueAsGuest()
        assertNull(session.subjects.first())
        assertTrue(runCatching { session.provider().getHeaders() }.isFailure)
    }

    @Test
    fun aGroupRideIsLeftWhileTheSessionStillWorks() = runTest {
        createStore()
        for (signOut in listOf<suspend (AccountRepository) -> Unit>({ it.signOut() }, { it.continueAsGuest() })) {
            val session = session()
            val seen = mutableListOf<String?>()
            val account = LocalFirstAccountRepository(store, firebaseAuth = auth, proxySession = session, beforeSignOut = { seen += session.provider().getHeaders().bearerToken })
            account.signInWithGoogleIdToken("google")
            signOut(account)
            assertEquals(listOf("new-${exchanges.size}"), seen)
            assertNull(session.rideAccounts.first())
        }
    }

    @Test
    fun anEndedSessionIsNotAnotherAccountForAGroupRide() = runTest {
        createStore()
        val session = session()
        account(session).signInWithGoogleIdToken("google")
        assertEquals(RideAccount("firebase:demo:rider-A", hasSession = true), session.rideAccounts.first())
        status = 400
        assertTrue(runCatching { session.provider().getHeaders() }.exceptionOrNull() is InvalidSessionException)
        assertEquals(RideAccount("firebase:demo:rider-A", hasSession = false), session.rideAccounts.first())
    }

    @Test
    fun signOutCannotBeUndoneByInFlightRefresh() = runTest {
        createStore()
        lateinit var account: AccountRepository
        val session = session(refresh = {
            account.signOut()
            RefreshedToken(uid, "stale", "stale", "3600")
        })
        account = account(session)
        account.signInWithGoogleIdToken("google")
        assertTrue(runCatching { session.provider().getHeaders() }.exceptionOrNull() is InvalidSessionException)
        assertNull(session.subjects.first())
        assertEquals(0, checks)
    }

    @Test
    fun refreshErrorWithDetailStillEndsTheSession() = runTest {
        createStore()
        val session = session()
        val account = account(session)
        account.signInWithGoogleIdToken("google")
        assertFalse(account.state.first().onlineSessionEnded)
        status = 400
        refreshError = "INVALID_REFRESH_TOKEN : revoked"
        assertTrue(runCatching { session.provider().getHeaders() }.exceptionOrNull() is InvalidSessionException)
        assertNull(session.subjects.first())
        val ended = account.state.first()
        assertTrue(ended.isSignedIn && ended.onlineSessionEnded)
        assertEquals("Sign In Again", ended.syncBadge)

        account.signInWithGoogleIdToken("google")
        assertFalse(account.state.first().onlineSessionEnded)
        account.signOut()
        assertFalse(account.state.first().onlineSessionEnded)
    }

    @Test
    fun onlyANewLoginRejectsARequestWaitingForAttestation() = runTest {
        createStore()
        var issued = 0
        var started = CompletableDeferred<Unit>()
        var resume = CompletableDeferred<Unit>()
        val session = session(
            refresh = { RefreshedToken(uid, "id-${++issued}", "refresh-$issued", "3600") },
            appCheck = {
                if (!started.isCompleted) {
                    started.complete(Unit)
                    resume.await()
                }
                "app"
            },
        )
        val account = account(session)
        account.signInWithGoogleIdToken("google")
        val waiting = async { runCatching { session.provider().getHeaders() } }
        started.await()
        clock = 3_550_000
        assertEquals("id-2", session.provider().getHeaders().bearerToken)
        resume.complete(Unit)
        assertEquals("id-1", waiting.await().getOrThrow().bearerToken)

        started = CompletableDeferred()
        resume = CompletableDeferred()
        val stale = async { runCatching { session.provider().getHeaders() } }
        started.await()
        account.signOut()
        account.signInWithGoogleIdToken("google")
        resume.complete(Unit)
        assertTrue(stale.await().exceptionOrNull() is InvalidSessionException)
    }

    @Test
    fun invalidCredentialsNeverProducePartialHeaders() = runTest {
        createStore()
        val session = session(appCheck = { "" })
        val account = account(session)
        verified = false
        assertTrue(account.signInWithGoogleIdToken("google") is AccountResult.Failed)
        assertNull(session.subjects.first())
        verified = true
        account.signInWithGoogleIdToken("google")
        assertTrue(runCatching { session.provider().getHeaders() }.isFailure)
        uid = "wrong"
        clock = 3_600_000
        assertTrue(runCatching { session.provider().getHeaders() }.exceptionOrNull() is InvalidSessionException)
        assertNull(session.subjects.first())
        account.signInWithGoogleIdToken("google")
        status = 503
        assertTrue(runCatching { session.provider().getHeaders() }.exceptionOrNull() is IOException)
        assertEquals("firebase:demo:wrong", session.subjects.first())
        status = 400
        assertTrue(runCatching { session.provider().getHeaders() }.exceptionOrNull() is InvalidSessionException)
        assertNull(session.subjects.first())
    }
}
