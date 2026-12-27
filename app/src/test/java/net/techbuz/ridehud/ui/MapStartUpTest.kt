package net.techbuz.ridehud.ui

import net.techbuz.ridehud.data.map.InstalledRegion
import net.techbuz.ridehud.data.settings.BasemapSourceType
import net.techbuz.ridehud.data.settings.CustomBasemapConfig
import net.techbuz.ridehud.data.settings.MapBaseStyle
import net.techbuz.ridehud.data.settings.MapRenderSpec
import net.techbuz.ridehud.map.mapStyleKey
import net.techbuz.ridehud.core.protocol.ThemeCatalog
import net.techbuz.ridehud.core.protocol.ThemeId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class MapStartUpTest {

    @Test
    fun theMapWaitsForTheSavedBasemapEvenWhenTheRegionsAreReadyFirst() = runTest {
        val file = File("/maps/a.pmtiles")
        val installed = MutableStateFlow<List<InstalledRegion>?>(listOf(InstalledRegion("a.pmtiles", file, sizeBytes = 1)))
        val spec = MutableStateFlow<MapRenderSpec?>(null)
        val files = regionFilesOnceSettingsLoad(installed, spec)
        assertNull(files.first())

        spec.value = MapRenderSpec(ThemeCatalog.forThemeId(ThemeId.entries.first()), emptySet(), MapBaseStyle.OLED_STEALTH, camera3d = true)
        assertEquals(listOf(file), files.first())
        installed.value = null
        assertNull(files.first())
    }

    @Test
    fun aCustomBasemapIsDrawnOnceTheRegionsAreReadAndNotAgainAfterADownload() {
        val own = CustomBasemapConfig(sourceType = BasemapSourceType.CUSTOM_PMTILES, customPmtilesPath = "/maps/own.pmtiles")
        val ready = mapStyleKey(emptyList(), own, extrudeBuildings = true)
        assertNotEquals(mapStyleKey(null, own, extrudeBuildings = true), ready)
        assertEquals(ready, mapStyleKey(listOf(File("/maps/new.pmtiles")), own, extrudeBuildings = true))
        assertNotEquals(ready, mapStyleKey(emptyList(), CustomBasemapConfig(), extrudeBuildings = true))
    }
}
