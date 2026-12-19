package com.radr.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.radr.app.data.account.AccountResult
import com.radr.app.data.account.AccountState
import com.radr.app.data.account.CloudSyncBackend
import com.radr.app.data.account.LocalFirstAccountRepository
import com.radr.app.data.account.SignInMethod
import com.radr.app.data.account.SyncScope
import com.radr.app.data.account.UnconfiguredCloudSyncBackend
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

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
}
