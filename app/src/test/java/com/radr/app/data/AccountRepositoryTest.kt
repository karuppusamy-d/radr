package com.radr.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.radr.app.data.account.AccountResult
import com.radr.app.data.account.AccountState
import com.radr.app.data.account.CloudSyncBackend
import com.radr.app.data.account.FirebaseAuthClient
import com.radr.app.data.account.FirebaseAuthResponse
import com.radr.app.data.account.FirebaseAuthRestClient
import com.radr.app.data.account.FirebaseAuthSession
import com.radr.app.data.account.GoogleSignInHelper
import com.radr.app.data.account.LocalFirstAccountRepository
import com.radr.app.data.account.SignInMethod
import com.radr.app.data.account.SyncScope
import com.radr.app.data.account.UnconfiguredCloudSyncBackend
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executors

class AccountRepositoryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val notConfigured = AccountResult.NotConfigured(
        "Cloud sync is not set up in this build. Radr keeps everything on this device.",
    )

    private fun TestScope.newDataStore(): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = backgroundScope,
        produceFile = { File(tmp.root, "account.preferences_pb") },
    )

    @Test
    fun defaultStateIsLocalOnly() = runTest {
        val state = LocalFirstAccountRepository(newDataStore()).state.first()

        assertEquals(AccountState(), state)
        assertFalse(state.isSignedIn)
        assertFalse(state.backendConfigured)
        assertTrue(state.autoSync)
        assertEquals(SyncScope.entries.toSet(), state.enabledScopes)
        assertEquals("Local Only", state.syncBadge)
        assertEquals("R", state.initials)
    }

    @Test
    fun autoSyncAndScopesPersistWithoutBackend() = runTest {
        val dataStore = newDataStore()
        val repository = LocalFirstAccountRepository(dataStore)
        repository.setAutoSync(false)
        repository.setScopeEnabled(SyncScope.RIDE_HISTORY, false)
        repository.setScopeEnabled(SyncScope.THEMES_LAYERS, false)
        repository.setScopeEnabled(SyncScope.THEMES_LAYERS, true)

        val reopened = LocalFirstAccountRepository(dataStore).state.first()
        assertFalse(reopened.autoSync)
        assertEquals(SyncScope.entries.toSet() - SyncScope.RIDE_HISTORY, reopened.enabledScopes)
        assertFalse(reopened.isSignedIn)
    }

    @Test
    fun emailSignInValidatesAddressBeforeCallingBackend() = runTest {
        val backend = FakeBackend()
        val repository = LocalFirstAccountRepository(newDataStore(), backend)
        val invalid = AccountResult.Failed("Enter a valid email address")

        assertEquals(invalid, repository.signIn(SignInMethod.EMAIL, "rider@"))
        assertEquals(invalid, repository.signIn(SignInMethod.EMAIL, "   "))
        assertEquals(invalid, repository.signIn(SignInMethod.EMAIL))
        assertEquals(invalid, repository.signIn(SignInMethod.EMAIL, "two@@example.com"))
        assertTrue(backend.signInCalls.isEmpty())
        assertFalse(repository.state.first().isSignedIn)

        assertTrue(LocalFirstAccountRepository.isValidEmail("first.last+radr@mail.example.co"))
        assertFalse(LocalFirstAccountRepository.isValidEmail("no-domain@localhost"))
    }

    @Test
    fun unconfiguredBackendNeverSignsIn() = runTest {
        val repository = LocalFirstAccountRepository(newDataStore(), UnconfiguredCloudSyncBackend)

        assertEquals(notConfigured, repository.signIn(SignInMethod.EMAIL, "rider@example.com"))
        assertEquals(notConfigured, repository.signIn(SignInMethod.GOOGLE))
        assertEquals(notConfigured, repository.signIn(SignInMethod.PASSKEY))
        assertEquals(notConfigured, repository.syncNow())

        val state = repository.state.first()
        assertFalse(state.isSignedIn)
        assertNull(state.email)
        assertNull(state.lastSyncEpochMs)
        assertEquals("Local Only", state.syncBadge)
    }

    @Test
    fun configuredBackendSignsInAndRecordsSync() = runTest {
        val backend = FakeBackend()
        val repository = LocalFirstAccountRepository(newDataStore(), backend)

        assertEquals(AccountResult.Failed("Sign in to sync this device"), repository.syncNow())
        assertTrue(backend.pushes.isEmpty())

        assertEquals(AccountResult.Success, repository.signIn(SignInMethod.EMAIL, "  kavi@example.com "))
        assertEquals(listOf(SignInMethod.EMAIL to "kavi@example.com"), backend.signInCalls)

        val signedIn = repository.state.first()
        assertTrue(signedIn.isSignedIn)
        assertTrue(signedIn.backendConfigured)
        assertEquals("kavi@example.com", signedIn.email)
        assertEquals("K", signedIn.initials)
        assertNull(signedIn.lastSyncEpochMs)

        repository.setScopeEnabled(SyncScope.RIDE_HISTORY, false)
        val before = System.currentTimeMillis()
        assertEquals(AccountResult.Success, repository.syncNow())
        val after = System.currentTimeMillis()

        assertEquals(listOf(SyncScope.entries.toSet() - SyncScope.RIDE_HISTORY), backend.pushes)
        val synced = repository.state.first()
        val lastSync = synced.lastSyncEpochMs
        assertNotNull(lastSync)
        assertTrue(lastSync!! in before..after)
        assertEquals("Synced", synced.syncBadge)

        repository.setAutoSync(false)
        repository.signOut()
        val signedOut = repository.state.first()
        assertFalse(signedOut.isSignedIn)
        assertNull(signedOut.email)
        assertNull(signedOut.lastSyncEpochMs)
        assertFalse(signedOut.autoSync)
    }

    @Test
    fun failedOrThrowingBackendDoesNotRecordSync() = runTest {
        val backend = FakeBackend(pushResult = AccountResult.Failed("Offline"))
        val repository = LocalFirstAccountRepository(newDataStore(), backend)

        assertEquals(AccountResult.Success, repository.signIn(SignInMethod.PASSKEY))
        assertEquals(AccountResult.Failed("Offline"), repository.syncNow())
        assertNull(repository.state.first().lastSyncEpochMs)

        backend.throwOnPush = true
        assertTrue(repository.syncNow() is AccountResult.Failed)
        assertNull(repository.state.first().lastSyncEpochMs)

        backend.signInResult = AccountResult.Failed("Denied")
        repository.signOut()
        assertEquals(AccountResult.Failed("Denied"), repository.signIn(SignInMethod.GOOGLE))
        assertFalse(repository.state.first().isSignedIn)
    }

    @Test
    fun initialsPreferDisplayNameThenEmail() {
        assertEquals("KR", AccountState(displayName = "kavin  raj kumar").initials)
        assertEquals("M", AccountState(email = "maya@example.com").initials)
        assertEquals("R", AccountState(displayName = "   ").initials)
    }

    private class FakeBackend(
        override val isConfigured: Boolean = true,
        var signInResult: AccountResult = AccountResult.Success,
        var pushResult: AccountResult = AccountResult.Success,
    ) : CloudSyncBackend {
        val signInCalls = mutableListOf<Pair<SignInMethod, String?>>()
        val pushes = mutableListOf<Set<SyncScope>>()
        var throwOnPush = false

        override suspend fun signIn(method: SignInMethod, email: String?): AccountResult {
            signInCalls += method to email
            return signInResult
        }

        override suspend fun push(scopes: Set<SyncScope>): AccountResult {
            if (throwOnPush) throw IllegalStateException("Backend exploded")
            pushes += scopes
            return pushResult
        }
    }

    @Test
    fun firebaseEmailPasswordSignUpSignInResetAndGuestModeWork() = runTest {
        val firebase = FakeFirebaseClient()
        val repository = LocalFirstAccountRepository(
            dataStore = newDataStore(),
            backend = UnconfiguredCloudSyncBackend,
            firebaseAuth = firebase,
        )

        repository.continueAsGuest()
        val guest = repository.state.first()
        assertTrue(guest.isGuest)
        assertTrue(guest.authGateCompleted)
        assertFalse(guest.isSignedIn)
        assertEquals("Guest", guest.syncBadge)

        assertTrue(repository.signUpWithEmailPassword("bad", "123456", null) is AccountResult.Failed)
        assertTrue(repository.signUpWithEmailPassword("rider@example.com", "123", null) is AccountResult.Failed)

        assertEquals(AccountResult.Success, repository.signUpWithEmailPassword("rider@example.com", "secret123", "Asha"))
        val signedUp = repository.state.first()
        assertTrue(signedUp.isSignedIn)
        assertFalse(signedUp.isGuest)
        assertTrue(signedUp.authGateCompleted)
        assertEquals("uid-1", signedUp.uid)
        assertEquals("Asha", signedUp.displayName)
        assertEquals("rider@example.com", signedUp.email)

        repository.signOut()
        val afterOut = repository.state.first()
        assertFalse(afterOut.isSignedIn)
        assertTrue(afterOut.isGuest)
        assertNull(afterOut.uid)

        assertEquals(AccountResult.Success, repository.signInWithEmailPassword("rider@example.com", "secret123"))
        assertTrue(repository.state.first().isSignedIn)

        val reset = repository.sendPasswordReset("rider@example.com")
        assertTrue(reset is AccountResult.Info)

        assertEquals(
            "Incorrect email or password.",
            FirebaseAuthRestClient.parseFirebaseError("""{"error":{"message":"INVALID_LOGIN_CREDENTIALS"}}"""),
        )
        assertEquals(
            "An account with this email already exists. Sign in instead.",
            FirebaseAuthRestClient.parseFirebaseError("""{"error":{"message":"EMAIL_EXISTS"}}"""),
        )
    }

    private class FakeFirebaseClient : FirebaseAuthClient {
        override val isConfigured: Boolean = true

        override suspend fun signInWithPassword(email: String, password: String): FirebaseAuthResponse =
            FirebaseAuthResponse.Authenticated(
                FirebaseAuthSession(uid = "uid-1", email = email, displayName = "Asha", idToken = "tok-1", refreshToken = "ref-1"),
            )

        override suspend fun signUpWithPassword(email: String, password: String, displayName: String?): FirebaseAuthResponse =
            FirebaseAuthResponse.Authenticated(
                FirebaseAuthSession(uid = "uid-1", email = email, displayName = displayName, idToken = "tok-2", refreshToken = "ref-2"),
            )

        override suspend fun sendPasswordReset(email: String): FirebaseAuthResponse =
            FirebaseAuthResponse.ResetEmailSent
    }

    @Test
    fun firebaseAuthDoesNotPersistPlaintextTokensAndScrubsLegacyTokens() = runTest {
        val store = newDataStore()
        val idTokenKey = stringPreferencesKey("id_token")
        val refreshTokenKey = stringPreferencesKey("refresh_token")
        store.edit { prefs ->
            prefs[idTokenKey] = "legacy-id"
            prefs[refreshTokenKey] = "legacy-refresh"
        }

        val repository = LocalFirstAccountRepository(
            dataStore = store,
            backend = UnconfiguredCloudSyncBackend,
            firebaseAuth = FakeFirebaseClient(),
        )
        assertEquals(AccountResult.Success, repository.signInWithEmailPassword("rider@example.com", "secret123"))

        val raw = store.data.first()
        assertNull("id_token must not be persisted in Preferences DataStore", raw[idTokenKey])
        assertNull("refresh_token must not be persisted in Preferences DataStore", raw[refreshTokenKey])
        assertEquals("uid-1", repository.state.first().uid)
    }

    @Test
    fun existingSignedInStoreScrubsLegacyTokensOnFirstReadWithoutReauth() = runTest {
        val store = newDataStore()
        val idTokenKey = stringPreferencesKey("id_token")
        val refreshTokenKey = stringPreferencesKey("refresh_token")
        val signedInKey = androidx.datastore.preferences.core.booleanPreferencesKey("signed_in")
        val uidKey = stringPreferencesKey("uid")
        store.edit { prefs ->
            prefs[signedInKey] = true
            prefs[uidKey] = "uid-legacy"
            prefs[idTokenKey] = "legacy-id-token"
            prefs[refreshTokenKey] = "legacy-refresh-token"
        }

        val repository = LocalFirstAccountRepository(
            dataStore = store,
            backend = UnconfiguredCloudSyncBackend,
            firebaseAuth = FakeFirebaseClient(),
        )
        val state = repository.state.first()
        assertTrue(state.isSignedIn)
        assertEquals("uid-legacy", state.uid)

        val raw = store.data.first()
        assertNull("Legacy id_token must be scrubbed on read", raw[idTokenKey])
        assertNull("Legacy refresh_token must be scrubbed on read", raw[refreshTokenKey])
    }

    @Test
    fun firebaseSignUpRunsProfileUpdateOnIoDispatcher() = runTest {
        val callerExec = Executors.newSingleThreadExecutor { r -> Thread(r, "test-caller-main") }
        val ioExec = Executors.newSingleThreadExecutor { r -> Thread(r, "test-firebase-io") }
        val recordedCalls = mutableListOf<Pair<String, String>>()
        try {
            val http = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val path = chain.request().url.encodedPath
                    recordedCalls += path to Thread.currentThread().name
                    val body = when {
                        path.endsWith("accounts:signUp") ->
                            """{"localId":"uid-9","email":"asha@example.com","idToken":"id-tok","refreshToken":"ref-tok"}"""
                        path.endsWith("accounts:update") ->
                            """{"localId":"uid-9","displayName":"Asha"}"""
                        else -> "{}"
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body.toResponseBody("application/json".toMediaType()))
                        .build()
                }
                .build()
            val client = FirebaseAuthRestClient(
                apiKey = "test-key",
                baseUrl = "https://identitytoolkit.example.test/v1",
                httpClient = http,
                ioDispatcher = ioExec.asCoroutineDispatcher(),
            )

            val response = withContext(callerExec.asCoroutineDispatcher()) {
                client.signUpWithPassword("asha@example.com", "secret123", "Asha")
            }

            assertTrue(response is FirebaseAuthResponse.Authenticated)
            assertEquals(2, recordedCalls.size)
            assertTrue(recordedCalls[0].first.endsWith("accounts:signUp"))
            assertTrue(recordedCalls[1].first.endsWith("accounts:update"))
            assertEquals("test-firebase-io", recordedCalls[0].second)
            assertEquals("test-firebase-io", recordedCalls[1].second)
        } finally {
            callerExec.shutdownNow()
            ioExec.shutdownNow()
        }
    }

    @Test
    fun firebaseGoogleIdTokenSignInExchangesIdpTokenAndPersistsProfile() = runTest {
        var capturedPath = ""
        var capturedBody = ""
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedPath = req.url.encodedPath
                val buffer = okio.Buffer()
                req.body?.writeTo(buffer)
                capturedBody = buffer.readUtf8()
                val body = """{"localId":"uid-google-1","email":"rider@gmail.com","fullName":"Kavya Rider","idToken":"fb-id-tok","refreshToken":"fb-ref-tok"}"""
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val clientOnlyKey = FirebaseAuthRestClient(apiKey = "test-key", httpClient = http)
        assertTrue(clientOnlyKey.isConfigured)
        assertFalse(clientOnlyKey.isGoogleSignInConfigured)

        val client = FirebaseAuthRestClient(
            apiKey = "test-key",
            googleWebClientId = "12345.apps.googleusercontent.com",
            baseUrl = "https://identitytoolkit.example.test/v1",
            httpClient = http,
        )
        assertTrue(client.isGoogleSignInConfigured)

        val store = newDataStore()
        val repository = LocalFirstAccountRepository(
            dataStore = store,
            backend = UnconfiguredCloudSyncBackend,
            firebaseAuth = client,
        )
        val result = repository.signInWithGoogleIdToken(
            idToken = "google.jwt.token+abc",
            rawNonce = "raw-nonce-123",
            fallbackEmail = "fallback@gmail.com",
            fallbackDisplayName = "Fallback",
        )

        assertEquals(AccountResult.Success, result)
        assertTrue(capturedPath.endsWith("accounts:signInWithIdp"))
        assertTrue(capturedBody.contains("providerId=google.com"))
        assertTrue(capturedBody.contains("id_token=google.jwt.token%2Babc"))
        assertTrue(capturedBody.contains("nonce=raw-nonce-123"))

        val state = repository.state.first()
        assertTrue(state.isSignedIn)
        assertTrue(state.googleSignInConfigured)
        assertEquals("uid-google-1", state.uid)
        assertEquals("rider@gmail.com", state.email)
        assertEquals("Kavya Rider", state.displayName)
        assertNull(store.data.first()[stringPreferencesKey("id_token")])
        assertNull(store.data.first()[stringPreferencesKey("refresh_token")])

        assertEquals(
            "This sign-in method is not enabled in Firebase Authentication yet.",
            FirebaseAuthRestClient.parseFirebaseError("""{"error":{"message":"OPERATION_NOT_ALLOWED"}}"""),
        )
        assertEquals(
            "Google Sign-In could not be verified by Firebase. Check your Google provider and Web Client ID setup.",
            FirebaseAuthRestClient.parseFirebaseError("""{"error":{"message":"MISSING_OR_INVALID_NONCE"}}"""),
        )
    }

    @Test
    fun googleSignInNonceAndSha256HashAreWellFormed() {
        val raw = GoogleSignInHelper.generateRawNonce()
        assertEquals(64, raw.length)
        assertTrue(raw.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            GoogleSignInHelper.sha256Hex("hello"),
        )
    }
}
