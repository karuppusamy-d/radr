package net.techbuz.ridehud.data.account

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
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

class DeleteAccountTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val deleteUrl = "https://proxy.example.test/v1/account/delete"
    private val failed = AccountResult.Failed(FirebaseAuthRestClient.DELETE_FAILED_MESSAGE)

    // What happened, in order: the last part of each path, and "left ride".
    private val events = mutableListOf<String>()
    private val deletions = mutableListOf<Triple<String, String?, String>>()
    private var uid = "uid-1"
    private var passwordIsRight = true

    // One answer for each try to delete; null is a lost connection.
    private val answers = ArrayDeque<Pair<Int, String>?>()

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val name = request.url.encodedPath.substringAfterLast('/')
        events += name
        val (code, body) = when (name) {
            "accounts:signInWithPassword" -> if (passwordIsRight) {
                200 to """{"localId":"$uid","email":"rider@example.com","idToken":"fresh","refreshToken":"r"}"""
            } else {
                400 to """{"error":{"message":"INVALID_LOGIN_CREDENTIALS"}}"""
            }
            "accounts:signInWithIdp" -> 200 to """{"localId":"$uid","email":"rider@example.com","idToken":"fresh","refreshToken":"r"}"""
            "accounts:lookup" -> 200 to """{"users":[{"localId":"$uid","email":"rider@example.com","emailVerified":true}]}"""
            else -> {
                val sent = okio.Buffer().also { request.body?.writeTo(it) }.readUtf8()
                deletions += Triple(request.url.toString(), request.header("Authorization"), sent)
                answers.removeFirst() ?: throw IOException("lost")
            }
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()

    private fun TestScope.newStore(): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { File(tmp.root, "account.preferences_pb") })

    private suspend fun TestScope.signedIn(url: String? = deleteUrl): AccountRepository {
        val account = LocalFirstAccountRepository(
            newStore(),
            firebaseAuth = FirebaseAuthRestClient(apiKey = "key", googleWebClientId = "web", httpClient = http, deleteAccountUrl = url),
            beforeSignOut = { events += "left ride" },
            afterDeletion = { events += "names forgotten" },
        )
        assertEquals(AccountResult.Success, account.signInWithEmailPassword("rider@example.com", "secret1"))
        events.clear()
        return account
    }

    private suspend fun assertKept(account: AccountRepository) {
        assertTrue(account.state.first().isSignedIn)
        assertEquals("rider@example.com", account.state.first().email)
    }

    @Test
    fun theBackendDeletesTheAccountAfterANewSignIn() = runTest {
        val account = signedIn()
        answers += 204 to ""

        assertEquals(AccountResult.Info("Your account is deleted."), account.deleteAccount("secret1"))

        assertEquals(listOf("accounts:signInWithPassword", "accounts:lookup", "left ride", "delete", "names forgotten"), events)
        assertEquals(listOf(Triple(deleteUrl, "Bearer fresh", """{"apiKey":"key"}""")), deletions)
        val state = account.state.first()
        assertFalse(state.isSignedIn)
        assertTrue(state.isGuest)
        assertNull(state.email)
    }

    @Test
    fun aWrongPasswordDeletesNothing() = runTest {
        val account = signedIn()
        passwordIsRight = false

        assertEquals(AccountResult.Failed("Incorrect email or password."), account.deleteAccount("wrong"))

        assertEquals(listOf("accounts:signInWithPassword"), events)
        assertKept(account)
    }

    @Test
    fun anotherGoogleAccountIsRefusedBeforeFirebaseCouldCreateIt() = runTest {
        val account = signedIn()
        val refused = AccountResult.Failed("That is a different account. Use rider@example.com.")

        assertEquals(refused, account.deleteAccountWithGoogle("google", "nonce", "other@example.com"))
        assertEquals(refused, account.deleteAccountWithGoogle("google", "nonce", null))
        assertEquals(emptyList<String>(), events)

        uid = "uid-2"
        assertEquals(refused, account.deleteAccountWithGoogle("google", "nonce", "rider@example.com"))
        assertEquals(listOf("accounts:signInWithIdp"), events)
        assertKept(account)
    }

    @Test
    fun theSameGoogleAccountDeletes() = runTest {
        val account = signedIn()
        answers += 204 to ""

        assertEquals(AccountResult.Info("Your account is deleted."), account.deleteAccountWithGoogle("google", "nonce", "Rider@Example.com"))
        assertFalse(account.state.first().isSignedIn)
    }

    @Test
    fun aLostAnswerIsTriedOnceMore() = runTest {
        val account = signedIn()
        answers += listOf(null, 204 to "")
        assertEquals(AccountResult.Info("Your account is deleted."), account.deleteAccount("secret1"))
        assertEquals(2, deletions.size)
    }

    @Test
    fun aFailureKeepsTheRiderSignedIn() = runTest {
        for (tries in listOf(listOf(null, null), listOf(500 to "", 502 to ""), listOf(401 to ""), listOf(404 to ""))) {
            val account = signedInAgain()
            deletions.clear()
            answers += tries
            assertEquals(failed, account.deleteAccount("secret1"))
            assertEquals(tries.size, deletions.size)
            assertKept(account)
        }
    }

    private var kept: AccountRepository? = null
    private suspend fun TestScope.signedInAgain() = kept ?: signedIn().also { kept = it }

    @Test
    fun withoutABackendFirebaseDeletesTheAccount() = runTest {
        val account = signedIn(url = null)
        answers += listOf(null, 400 to """{"error":{"message":"USER_NOT_FOUND"}}""")

        assertEquals(AccountResult.Info("Your account is deleted."), account.deleteAccount("secret1"))

        val sent = Triple("https://identitytoolkit.googleapis.com/v1/accounts:delete?key=key", null, """{"idToken":"fresh"}""")
        assertEquals(listOf(sent, sent), deletions)
    }

    @Test
    fun aGuestHasNothingToDelete() = runTest {
        val account = LocalFirstAccountRepository(newStore(), firebaseAuth = FirebaseAuthRestClient(apiKey = "key", httpClient = http))
        assertTrue(account.deleteAccount("secret1") is AccountResult.Failed)
        assertEquals(emptyList<String>(), events)
    }
}
