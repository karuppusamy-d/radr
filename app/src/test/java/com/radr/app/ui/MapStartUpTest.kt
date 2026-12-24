package com.radr.app.ui

import com.radr.app.data.map.InstalledRegion
import com.radr.app.data.settings.BasemapSourceType
import com.radr.app.data.settings.CustomBasemapConfig
import com.radr.app.data.settings.MapBaseStyle
import com.radr.app.data.settings.MapRenderSpec
import com.radr.app.map.mapStyleKey
import com.radr.core.protocol.ThemeCatalog
import com.radr.core.protocol.ThemeId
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
