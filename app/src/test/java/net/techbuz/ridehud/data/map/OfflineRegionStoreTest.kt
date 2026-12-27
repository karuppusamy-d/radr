package net.techbuz.ridehud.data.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File

class OfflineRegionStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun validPmtilesBytes(extraSize: Int = 256): ByteArray {
        val bytes = ByteArray(OfflineRegionStore.PMTILES_V3_MAGIC.size + extraSize)
        OfflineRegionStore.PMTILES_V3_MAGIC.copyInto(bytes)
        return bytes
    }

    @Test
    fun importsValidPmtilesAtomicallyAndReconcilesDelete() {
        val mapsDir = File(tempFolder.root, "maps")
        val store = OfflineRegionStore(mapsDir)

        val imported = store.importFromStream(
            rawFileName = "Chennai City!.pmtiles",
            input = ByteArrayInputStream(validPmtilesBytes()),
        ).getOrThrow()

        assertEquals("Chennai_City_.pmtiles", imported.fileName)
        assertTrue(imported.file.exists())
        assertFalse(File(mapsDir, "${imported.fileName}.part").exists())
        assertEquals(1, store.listRegions().size)

        assertTrue(store.deleteRegion(imported.fileName))
        assertTrue(store.listRegions().isEmpty())
    }

    @Test
    fun rejectsInvalidArchiveAndCleansUpPartFile() {
        val mapsDir = File(tempFolder.root, "maps")
        val store = OfflineRegionStore(mapsDir)

        val result = store.importFromStream(
            rawFileName = "corrupt.pmtiles",
            input = ByteArrayInputStream("not-a-pmtiles-archive".encodeToByteArray()),
        )

        assertTrue(result.isFailure)
        assertTrue(store.listRegions().isEmpty())
        assertFalse(File(mapsDir, "corrupt.pmtiles.part").exists())
        assertFalse(File(mapsDir, "corrupt.pmtiles").exists())
    }
}
