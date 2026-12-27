package net.techbuz.ridehud.sidecar

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WatchPreferencesRepositoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun oldKeepScreenOnChoiceIsReadUntilAScreenModeIsSaved() = runBlocking {
        val store = PreferenceDataStoreFactory.create { folder.root.resolve("watch.preferences_pb") }
        val repository = WatchPreferencesRepository(store)
        assertEquals(WatchScreenMode.ALWAYS_ON, repository.load().screenMode)
        store.edit { it[booleanPreferencesKey("keep_screen_on")] = false }
        assertEquals(WatchScreenMode.WATCH_DECIDES, repository.load().screenMode)
        repository.saveScreenMode(WatchScreenMode.WAKE_FOR_TURNS)
        assertEquals(WatchScreenMode.WAKE_FOR_TURNS, repository.load().screenMode)
    }
}
