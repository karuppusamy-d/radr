package net.techbuz.ridehud.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GroupTermsTest {
    @get:Rule
    val folder = TemporaryFolder()

    // New terms get a higher number, and then every rider is asked again.
    @Test
    fun `the terms count only in the version that was accepted`() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope) { File(folder.root, "terms.preferences_pb") }
        val repo = RideHudPreferencesRepository(store)
        assertFalse(repo.settings.first().groupTermsAccepted)
        repo.acceptGroupTerms()
        assertTrue(repo.settings.first().groupTermsAccepted)
        store.edit { it[intPreferencesKey("group_terms_version")] = 0 }
        assertFalse(repo.settings.first().groupTermsAccepted)
    }
}
