package net.techbuz.ridehud.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import net.techbuz.ridehud.data.account.AccountResult
import net.techbuz.ridehud.data.account.AccountState
import net.techbuz.ridehud.data.account.AuthActionLinkParser
import net.techbuz.ridehud.data.account.AuthActionMode
import net.techbuz.ridehud.data.account.CloudSyncBackend
import net.techbuz.ridehud.data.account.FirebaseAuthClient
import net.techbuz.ridehud.data.account.FirebaseAuthResponse
import net.techbuz.ridehud.data.account.FirebaseAuthRestClient
import net.techbuz.ridehud.data.account.FirebaseAuthSession
import net.techbuz.ridehud.data.account.GoogleSignInHelper
import net.techbuz.ridehud.data.account.LocalFirstAccountRepository
import net.techbuz.ridehud.data.account.SignInMethod
import net.techbuz.ridehud.data.account.SyncScope
import net.techbuz.ridehud.data.account.UnconfiguredCloudSyncBackend
import net.techbuz.ridehud.ui.PasswordResetUiState
import net.techbuz.ridehud.ui.resolvePasswordResetResendEmail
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
        "Cloud sync is not set up in this build. RideHud keeps everything on this device.",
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

        assertTrue(LocalFirstAccountRepository.isValidEmail("first.last+ridehud@mail.example.co"))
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

        val signUpResult = repository.signUpWithEmailPassword("rider@example.com", "secret123", "Asha")
        assertTrue(signUpResult is AccountResult.VerificationRequired)
        val unverifiedState = repository.state.first()
        assertFalse("Unverified sign-up must not sign in yet", unverifiedState.isSignedIn)
        assertNotNull(repository.pendingVerification.value)

        // Signing in before verifying email remains gated.
        assertTrue(repository.signInWithEmailPassword("rider@example.com", "secret123") is AccountResult.VerificationRequired)
        assertFalse(repository.state.first().isSignedIn)

        // Resend verification email works while pending.
        assertTrue(repository.resendVerificationEmail() is AccountResult.Info)

        // Once email is verified in Firebase, checkEmailVerification completes sign-in.
        firebase.verifiedEmails += "rider@example.com"
        assertEquals(AccountResult.Success, repository.checkEmailVerification())
        val signedUp = repository.state.first()
        assertTrue(signedUp.isSignedIn)
        assertFalse(signedUp.isGuest)
        assertTrue(signedUp.authGateCompleted)
        assertEquals("uid-1", signedUp.uid)
        assertEquals("Asha", signedUp.displayName)
        assertEquals("rider@example.com", signedUp.email)
        assertNull(repository.pendingVerification.value)

        repository.signOut()
        val afterOut = repository.state.first()
        assertFalse(afterOut.isSignedIn)
        assertTrue(afterOut.isGuest)
        assertNull(afterOut.uid)

        assertEquals(AccountResult.Success, repository.signInWithEmailPassword("rider@example.com", "secret123"))
        assertTrue(repository.state.first().isSignedIn)

        val reset = repository.sendPasswordReset("rider@example.com")
        assertTrue(reset is AccountResult.Info)

        val verifiedReset = repository.verifyPasswordResetCode(
            "https://ridehud-app.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=RESET_CODE_1234567890",
        )
        assertEquals(AccountResult.PasswordResetReady("rider@example.com", "RESET_CODE_1234567890"), verifiedReset)
        val confirmedReset = repository.confirmPasswordReset("RESET_CODE_1234567890", "newSecret99")
        assertTrue(confirmedReset is AccountResult.Info)

        assertEquals(
            "Incorrect email or password.",
            FirebaseAuthRestClient.parseFirebaseError("""{"error":{"message":"INVALID_LOGIN_CREDENTIALS"}}"""),
        )
        assertEquals(
            "An account with this email already exists. Sign in instead.",
            FirebaseAuthRestClient.parseFirebaseError("""{"error":{"message":"EMAIL_EXISTS"}}"""),
        )
        assertEquals(
            "This link or code has expired. Request a new email and try again.",
            FirebaseAuthRestClient.parseFirebaseError("""{"error":{"message":"EXPIRED_OOB_CODE"}}"""),
        )
    }

    private class FakeFirebaseClient(
        val verifiedEmails: MutableSet<String> = mutableSetOf(),
    ) : FirebaseAuthClient {
        override val isConfigured: Boolean = true

        override suspend fun signInWithPassword(email: String, password: String): FirebaseAuthResponse {
            val session = FirebaseAuthSession(
                uid = "uid-1",
                email = email,
                displayName = "Asha",
                idToken = "tok-1",
                refreshToken = "ref-1",
                emailVerified = email in verifiedEmails,
            )
            return if (email in verifiedEmails) {
                FirebaseAuthResponse.Authenticated(session)
            } else {
                FirebaseAuthResponse.EmailVerificationRequired(session, verificationEmailSent = false)
            }
        }

        override suspend fun signUpWithPassword(email: String, password: String, displayName: String?): FirebaseAuthResponse =
            FirebaseAuthResponse.EmailVerificationRequired(
                FirebaseAuthSession(
                    uid = "uid-1",
                    email = email,
                    displayName = displayName,
                    idToken = "tok-2",
                    refreshToken = "ref-2",
                    emailVerified = false,
                ),
                verificationEmailSent = true,
            )

        override suspend fun sendEmailVerification(idToken: String): FirebaseAuthResponse =
            FirebaseAuthResponse.VerificationEmailSent

        override suspend fun checkEmailVerified(
            idToken: String,
            fallbackEmail: String,
            fallbackDisplayName: String?,
            fallbackRefreshToken: String?,
        ): FirebaseAuthResponse {
            val session = FirebaseAuthSession(
                uid = "uid-1",
                email = fallbackEmail,
                displayName = fallbackDisplayName ?: "Asha",
                idToken = idToken,
                refreshToken = fallbackRefreshToken,
                emailVerified = fallbackEmail in verifiedEmails,
            )
            return if (fallbackEmail in verifiedEmails) {
                FirebaseAuthResponse.Authenticated(session)
            } else {
                FirebaseAuthResponse.EmailVerificationRequired(session, verificationEmailSent = false)
            }
        }

        override suspend fun applyEmailVerificationCode(oobCode: String): FirebaseAuthResponse {
            verifiedEmails += "rider@example.com"
            return FirebaseAuthResponse.EmailVerified("rider@example.com")
        }

        override suspend fun sendPasswordReset(email: String): FirebaseAuthResponse =
            FirebaseAuthResponse.ResetEmailSent

        override suspend fun verifyPasswordResetCode(oobCode: String): FirebaseAuthResponse =
            FirebaseAuthResponse.PasswordResetCodeValid("rider@example.com")

        override suspend fun confirmPasswordReset(oobCode: String, newPassword: String): FirebaseAuthResponse =
            FirebaseAuthResponse.PasswordResetConfirmed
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
            firebaseAuth = FakeFirebaseClient(verifiedEmails = mutableSetOf("rider@example.com")),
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
        val emailVerifiedKey = androidx.datastore.preferences.core.booleanPreferencesKey("email_verified")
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
        // Legacy pre-gate session without email_verified=true is rejected locally while still scrubbing legacy tokens.
        val unverifiedUpgrade = repository.state.first()
        assertFalse(unverifiedUpgrade.isSignedIn)
        assertNull(unverifiedUpgrade.uid)
        val rawAfterFirstRead = store.data.first()
        assertNull("Legacy id_token must be scrubbed on read", rawAfterFirstRead[idTokenKey])
        assertNull("Legacy refresh_token must be scrubbed on read", rawAfterFirstRead[refreshTokenKey])

        // Legacy Firebase session (has uid) without email_verified=true stays blocked even when CloudSyncBackend is also configured.
        val dualConfiguredRepo = LocalFirstAccountRepository(
            dataStore = store,
            backend = FakeBackend(),
            firebaseAuth = FakeFirebaseClient(),
        )
        assertFalse(dualConfiguredRepo.state.first().isSignedIn)

        // Once email_verified=true is recorded, verified sessions restore as signed in.
        store.edit { prefs -> prefs[emailVerifiedKey] = true }
        val verifiedState = repository.state.first()
        assertTrue(verifiedState.isSignedIn)
        assertEquals("uid-legacy", verifiedState.uid)
        assertTrue(dualConfiguredRepo.state.first().isSignedIn)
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
                        path.endsWith("accounts:sendOobCode") ->
                            """{"email":"asha@example.com"}"""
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

            assertTrue(response is FirebaseAuthResponse.EmailVerificationRequired)
            assertTrue((response as FirebaseAuthResponse.EmailVerificationRequired).verificationEmailSent)
            assertEquals(3, recordedCalls.size)
            assertTrue(recordedCalls[0].first.endsWith("accounts:signUp"))
            assertTrue(recordedCalls[1].first.endsWith("accounts:update"))
            assertTrue(recordedCalls[2].first.endsWith("accounts:sendOobCode"))
            assertEquals("test-firebase-io", recordedCalls[0].second)
            assertEquals("test-firebase-io", recordedCalls[1].second)
            assertEquals("test-firebase-io", recordedCalls[2].second)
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

    @Test
    fun authActionLinkParserExtractsResetVerifyNestedAndRawCodes() {
        val reset = AuthActionLinkParser.parse(
            "https://ridehud-app.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=AbCdEfGh1234567890&apiKey=AIza",
        )
        assertEquals(AuthActionMode.RESET_PASSWORD, reset?.mode)
        assertEquals("AbCdEfGh1234567890", reset?.oobCode)

        val verify = AuthActionLinkParser.parse(
            "ridehud://auth/action?mode=verifyEmail&oobCode=VerifyCode_9876543210",
        )
        assertEquals(AuthActionMode.VERIFY_EMAIL, verify?.mode)
        assertEquals("VerifyCode_9876543210", verify?.oobCode)

        val nested = AuthActionLinkParser.parse(
            "https://ridehud-app.firebaseapp.com/__/auth/action?link=https%3A%2F%2Fridehud-app.firebaseapp.com%2F__%2Fauth%2Faction%3Fmode%3DresetPassword%26oobCode%3DNestedCode_123456789",
        )
        assertEquals(AuthActionMode.RESET_PASSWORD, nested?.mode)
        assertEquals("NestedCode_123456789", nested?.oobCode)

        val raw = AuthActionLinkParser.parse("RawOobCode-1234567890")
        assertNull(raw?.mode)
        assertEquals("RawOobCode-1234567890", raw?.oobCode)

        assertNull(AuthActionLinkParser.parse("too-short"))
        assertNull(AuthActionLinkParser.parse("https://example.com/no-code"))

        // External intents must strictly validate scheme, host, path, and explicit mode.
        assertNotNull(
            AuthActionLinkParser.parseIncomingIntentUri(
                "https://ridehud-app.firebaseapp.com/__/auth/action?mode=resetPassword&oobCode=AbCdEfGh1234567890",
                allowedAuthHost = "ridehud-app.firebaseapp.com",
            ),
        )
        assertNotNull(
            AuthActionLinkParser.parseIncomingIntentUri(
                "ridehud://auth/action?mode=verifyEmail&oobCode=VerifyCode_9876543210",
                allowedAuthHost = "ridehud-app.firebaseapp.com",
            ),
        )
        assertNull(
            AuthActionLinkParser.parseIncomingIntentUri(
                "https://evil.example/__/auth/action?mode=verifyEmail&oobCode=AbCdEfGh1234567890",
                allowedAuthHost = "ridehud-app.firebaseapp.com",
            ),
        )
        assertNull(
            AuthActionLinkParser.parseIncomingIntentUri(
                "https://ridehud-app.firebaseapp.com/other?mode=verifyEmail&oobCode=AbCdEfGh1234567890",
                allowedAuthHost = "ridehud-app.firebaseapp.com",
            ),
        )
        assertNull(
            AuthActionLinkParser.parseIncomingIntentUri(
                "https://ridehud-app.firebaseapp.com/__/auth/action?link=https%3A%2F%2Fevil.example%2F__%2Fauth%2Faction%3Fmode%3DresetPassword%26oobCode%3DNestedCode_123456789",
                allowedAuthHost = "ridehud-app.firebaseapp.com",
            ),
        )
        assertNull(
            AuthActionLinkParser.parseIncomingIntentUri(
                "https://ridehud-app.firebaseapp.com/__/auth/action?oobCode=AbCdEfGh1234567890",
                allowedAuthHost = "ridehud-app.firebaseapp.com",
            ),
        )
    }

    @Test
    fun productionSignInChecksLookupAndInAppResetUsesResetPasswordEndpoint() = runTest {
        var verifiedFlag = false
        val requests = mutableListOf<Pair<String, String>>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                requests += path to buf.readUtf8()
                val body = when {
                    path.endsWith("accounts:signInWithPassword") ->
                        """{"localId":"uid-22","email":"rider@example.com","idToken":"id-tok-22","refreshToken":"ref-tok-22"}"""
                    path.endsWith("accounts:lookup") ->
                        """{"users":[{"localId":"uid-22","email":"rider@example.com","displayName":"Ravi","emailVerified":$verifiedFlag}]}"""
                    path.endsWith("accounts:resetPassword") ->
                        """{"email":"rider@example.com"}"""
                    path.endsWith("accounts:update") ->
                        """{"email":"other@example.com"}"""
                    else -> "{}"
                }
                Response.Builder()
                    .request(req)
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
        )

        val blocked = client.signInWithPassword("rider@example.com", "secret123")
        assertTrue(blocked is FirebaseAuthResponse.EmailVerificationRequired)

        verifiedFlag = true
        val allowed = client.signInWithPassword("rider@example.com", "secret123")
        assertTrue(allowed is FirebaseAuthResponse.Authenticated)
        assertEquals("ref-tok-22", (allowed as FirebaseAuthResponse.Authenticated).session.refreshToken)

        val resetCheck = client.verifyPasswordResetCode("ResetCode_1234567890")
        assertEquals(FirebaseAuthResponse.PasswordResetCodeValid("rider@example.com"), resetCheck)
        val resetConfirm = client.confirmPasswordReset("ResetCode_1234567890", "newPass123")
        assertEquals(FirebaseAuthResponse.PasswordResetConfirmed, resetConfirm)
        assertTrue(requests.any { it.first.endsWith("accounts:resetPassword") && it.second.contains("newPass123") })

        // Verifying a different account's oobCode must preserve the active pending verification session.
        val repo = LocalFirstAccountRepository(newDataStore(), UnconfiguredCloudSyncBackend, client)
        verifiedFlag = false
        assertTrue(repo.signInWithEmailPassword("rider@example.com", "secret123") is AccountResult.VerificationRequired)
        assertEquals("rider@example.com", repo.pendingVerification.value?.email)
        val otherVerified = repo.applyEmailVerificationCode("OtherVerifyCode_123456")
        assertTrue(otherVerified is AccountResult.Info)
        assertEquals("rider@example.com", repo.pendingVerification.value?.email)
    }

    @Test
    fun manifestHttpsAuthFilterEnablesAutoVerify() {
        val manifestFile = listOf(File("src/main/AndroidManifest.xml"), File("app/src/main/AndroidManifest.xml"))
            .first { it.isFile }
        val text = manifestFile.readText()
        val singleFilterPattern = Regex(
            """<intent-filter\b[^>]*android:autoVerify="true"[^>]*>(?:(?!</intent-filter>)[\s\S])*?android:scheme="https"(?:(?!</intent-filter>)[\s\S])*?android:host="\$\{firebaseAuthHost\}"(?:(?!</intent-filter>)[\s\S])*?android:pathPrefix="/__/auth/action"(?:(?!</intent-filter>)[\s\S])*?</intent-filter>""",
        )
        assertTrue(
            "Single HTTPS Firebase auth intent-filter must declare android:autoVerify=\"true\"",
            singleFilterPattern.containsMatchIn(text),
        )
    }

    @Test
    fun passwordResetResendEmailRespectsManualEditBeforeVerificationAndAuthoritativeEmailAfter() {
        val prefilledOnly = PasswordResetUiState(active = true, email = "old@example.com")
        assertEquals("edited@example.com", resolvePasswordResetResendEmail(prefilledOnly, "edited@example.com"))

        val verified = PasswordResetUiState(active = true, email = "verified@example.com", codeVerified = true)
        assertEquals("verified@example.com", resolvePasswordResetResendEmail(verified, "edited@example.com"))

        val sent = PasswordResetUiState(active = true, email = "sent@example.com", emailSent = true)
        assertEquals("sent@example.com", resolvePasswordResetResendEmail(sent, "edited@example.com"))
    }
}
