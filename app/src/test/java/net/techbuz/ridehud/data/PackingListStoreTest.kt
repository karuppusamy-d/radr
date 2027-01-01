package net.techbuz.ridehud.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import net.techbuz.ridehud.data.packing.PackingItem
import net.techbuz.ridehud.data.packing.PackingKind
import net.techbuz.ridehud.data.packing.PackingListStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PackingListStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val file by lazy { File(tmp.root, "packing.json") }
    private var ids = 0

    private fun TestScope.store() = PackingListStore(file, UnconfinedTestDispatcher(testScheduler)) { "own-${ids++}" }

    private fun PackingListStore.items(kind: PackingKind) = lists.value.of(kind)

    @Test
    fun editsStayInTheirOwnListAndSurviveARestart() = runTest {
        val store = store()
        store.add(PackingKind.TOURING, "  Tent   and pegs ")
        store.setChecked(PackingKind.TOURING, "HELMET", true)
        store.rename(PackingKind.TOURING, "STRAPS", "Bungee")
        store.remove(PackingKind.TOURING, "PAPERS")

        val reloaded = store().also { it.load() }
        val touring = reloaded.items(PackingKind.TOURING)
        assertEquals(PackingItem("own-0", "Tent and pegs"), touring.last())
        assertTrue(touring.single { it.id == "HELMET" }.checked)
        assertEquals("Bungee", touring.single { it.id == "STRAPS" }.label)
        assertFalse(touring.any { it.id == "PAPERS" })
        assertEquals(PackingKind.CYCLING.original, reloaded.items(PackingKind.CYCLING))
        assertEquals(PackingKind.COMMUTING.original, reloaded.items(PackingKind.COMMUTING))
    }

    @Test
    fun resetBringsBackTheOriginalItemsOfOneList() = runTest {
        val store = store()
        store.add(PackingKind.CYCLING, "Map")
        store.add(PackingKind.COMMUTING, "Laptop")
        PackingKind.CYCLING.original.forEach { store.remove(PackingKind.CYCLING, it.id) }

        store.reset(PackingKind.CYCLING)

        assertEquals(PackingKind.CYCLING.original, store.items(PackingKind.CYCLING))
        assertEquals("Laptop", store.items(PackingKind.COMMUTING).last().label)
    }

    @Test
    fun uncheckingKeepsTheItems() = runTest {
        val store = store()
        store.add(PackingKind.CYCLING, "Map")
        store.items(PackingKind.CYCLING).forEach { store.setChecked(PackingKind.CYCLING, it.id, true) }
        assertTrue(store.items(PackingKind.CYCLING).all { it.checked })

        store.uncheckAll(PackingKind.CYCLING)

        assertEquals(PackingKind.CYCLING.original + PackingItem("own-0", "Map"), store.items(PackingKind.CYCLING))
    }

    @Test
    fun blankNamesAndAFullListAreRefused() = runTest {
        val store = store()
        store.add(PackingKind.CYCLING, "   ")
        store.rename(PackingKind.CYCLING, "HELMET", " ")
        assertFalse("nothing changed, so nothing is written", file.exists())

        val emoji = String(Character.toChars(0x1F3CD))
        assertEquals("x".repeat(PackingListStore.MAX_LABEL_CHARS - 1), PackingListStore.cleanLabel("x".repeat(PackingListStore.MAX_LABEL_CHARS - 1) + emoji))

        repeat(PackingListStore.MAX_ITEMS + 5) { store.add(PackingKind.CYCLING, "Item $it") }
        assertEquals(PackingListStore.MAX_ITEMS, store.items(PackingKind.CYCLING).size)
    }

    @Test
    fun anUnreadableFileIsKeptAsideAndUnknownItemsAreDropped() = runTest {
        file.writeText("{ not json")
        val store = store().also { it.load() }
        assertEquals(PackingKind.CYCLING.original, store.items(PackingKind.CYCLING))
        assertTrue(File(tmp.root, "packing.json.corrupt").isFile)

        file.writeText("""{"version":1,"changed":{"CYCLING":[{"id":"JETPACK"},{"id":"HELMET"},{"id":"HELMET"},{"id":"x","label":"Map"}]}}""")
        val other = store().also { it.load() }
        assertEquals(listOf("HELMET", "x"), other.items(PackingKind.CYCLING).map { it.id })
    }

    @Test
    @Config(qualifiers = "de")
    fun ourOwnItemsFollowTheAppLanguageAndTheRidersDoNot() {
        val context = ApplicationProvider.getApplicationContext<Application>()

        assertEquals("Handschuhe", PackingItem("GLOVES").name(context))
        assertEquals("Map", PackingItem("x", "Map").name(context))
        for (kind in PackingKind.entries) assertTrue(kind.original.all { it.name(context).isNotBlank() })
    }
}
