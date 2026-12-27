package net.techbuz.ridehud.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SidecarHudExtensionsTest {

    @Test
    fun decodesGoldenNavTickWithRiderPoseAndKeepsLegacyTicksCompatible() {
        val golden = """
            {"v":1,"sid":"s-9","rev":1,"seq":12,"ts":1797672000000,"state":"NAVIGATING","mid":"m-02",
             "mtype":"TURN_RIGHT","distM":240,"road":"Cathedral Rd","spdKmh":48,"cue":"NONE",
             "theme":"DUSK_SLATE","units":"METRIC","lat":13.058012,"lon":80.254103,"hdg":28,"legM":340}
        """.trimIndent()
        val tick = SidecarJson.decodeFromString<NavTickPayload>(golden)
        assertEquals(13.058012, tick.latitude!!, 1e-9)
        assertEquals(80.254103, tick.longitude!!, 1e-9)
        assertEquals(28, tick.headingDeg)
        assertEquals(340, tick.legDistanceMeters)
        assertEquals(ThemeId.DUSK_SLATE, tick.themeId)
        val bytes = SidecarJson.encodeToBytes(tick)
        assertTrue("Pose tick must stay compact, got ${bytes.size}", bytes.size <= 400)
        assertEquals(tick, SidecarJson.decodeFromBytes<NavTickPayload>(bytes))

        // A v1.0 phone omits pose; the watch must decode it with null pose and fall back to Turn-Only.
        val legacy = SidecarJson.decodeFromString<NavTickPayload>(
            """{"v":1,"sid":"s-1","rev":1,"seq":1,"ts":1,"state":"NAVIGATING"}""",
        )
        assertNull(legacy.latitude)
        assertNull(legacy.headingDeg)
        assertFalse(SidecarJson.encodeToString(legacy).contains("\"lat\""))
    }

    @Test
    fun settingsDefaultHudStyleForLegacyPhonesAndFallsBackOnFutureStyles() {
        val legacy = SidecarJson.decodeFromString<SettingsPayload>(
            """{"v":1,"theme":"PHOSPHOR","units":"METRIC","haptics":true,"profile":"BICYCLE","ts":5}""",
        )
        assertEquals(WatchHudStyle.CHASE_RADAR_3D, legacy.hudStyle)
        assertTrue(legacy.mirrorHazards)
        assertTrue(legacy.showBuildings)

        val future = SidecarJson.decodeFromString<SettingsPayload>(
            """{"v":2,"theme":"PHANTOM","hud":"HOLOGRAM","hazards":false,"bldg":false,"ts":6}""",
        )
        assertEquals(ThemeId.UNKNOWN, future.themeId)
        assertEquals(WatchHudStyle.UNKNOWN, future.hudStyle)
        assertFalse(future.mirrorHazards)

        val turnOnly = SettingsPayload(hudStyle = WatchHudStyle.TURN_ONLY, timestampMs = 7L)
        val json = SidecarJson.encodeToString(turnOnly)
        assertTrue(json.contains("\"hud\":\"TURN_ONLY\""))
        assertEquals(turnOnly, SidecarJson.decodeFromString<SettingsPayload>(json))
    }

    @Test
    fun watchCommandsCarryThemeKeyAndHudStyleAndOldCommandsStillDecode() {
        val cmd = WatchCommandPayload(
            commandId = "c-1",
            type = CommandType.SET_THEME,
            themeId = ThemeId.CUSTOM,
            themeKey = "CUSTOM_COASTAL_DAWN",
            timestampMs = 9L,
        )
        assertEquals(cmd, SidecarJson.decodeFromBytes<WatchCommandPayload>(SidecarJson.encodeToBytes(cmd)))

        val hud = SidecarJson.decodeFromString<WatchCommandPayload>(
            """{"v":1,"cid":"c-2","type":"SET_HUD_STYLE","hud":"CHASE_RADAR_2D","ts":10}""",
        )
        assertEquals(CommandType.SET_HUD_STYLE, hud.type)
        assertEquals(WatchHudStyle.CHASE_RADAR_2D, hud.hudStyle)

        val unknown = SidecarJson.decodeFromString<WatchCommandPayload>(
            """{"v":3,"cid":"c-3","type":"WARP_DRIVE","ts":11}""",
        )
        assertEquals(CommandType.UNKNOWN, unknown.type)
        assertNull(unknown.themeKey)
    }

    @Test
    fun routePolylineAndCorridorRoundTripWithinBudget() {
        // Reference vector from the Google encoded polyline algorithm documentation.
        val reference = listOf(
            SidecarGeoPoint(38.5, -120.2),
            SidecarGeoPoint(40.7, -120.95),
            SidecarGeoPoint(43.252, -126.453),
        )
        assertEquals("_p~iF~ps|U_ulLnnqC_mqNvxq`@", SidecarPolyline.encodeCoordinates(reference))
        val decoded = SidecarPolyline.decodeCoordinates("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertEquals(3, decoded.size)
        assertEquals(43.252, decoded[2].latitude, 1e-6)
        assertEquals(-126.453, decoded[2].longitude, 1e-6)
        assertEquals(0, SidecarPolyline.decodePairs("\u0001broken").size)

        val ring = SidecarGeometry.encodeMeters(intArrayOf(-40, 12, 12, -40), intArrayOf(30, 30, -8, -8))
        val corridor = CorridorPayload(
            sessionId = "s-9",
            corridorSequence = 3L,
            originLatitude = 13.058012,
            originLongitude = 80.254103,
            roads = listOf(
                CorridorLine(CorridorRoadClass.MAJOR, SidecarGeometry.encodeMeters(intArrayOf(-300, 0, 260), intArrayOf(-200, 0, 180))),
                CorridorLine(CorridorRoadClass.MINOR, SidecarGeometry.encodeMeters(intArrayOf(10, 90), intArrayOf(-5, -5))),
            ),
            water = listOf(ring),
            buildings = listOf(CorridorBuilding(ring, heightMeters = 24)),
            hazards = SidecarGeometry.encodeMeters(intArrayOf(120), intArrayOf(-60)),
            timestampMs = 20L,
        )
        val json = SidecarJson.encodeToString(corridor)
        val back = SidecarJson.decodeFromString<CorridorPayload>(json)
        assertEquals(corridor, back)
        assertTrue(SidecarPolyline.decodePairs(back.roads.first().points).contentEquals(intArrayOf(-300, -200, 0, 0, 260, 180)))

        val legacyRoute = SidecarJson.decodeFromString<RouteMetadataPayload>(
            """{"v":1,"sid":"s","routeId":"r","rev":1,"dest":"Marina","profile":"MOTORCYCLE","totalM":700,"ts":1}""",
        )
        assertNull(legacyRoute.encodedPolyline)

        // Old sync snapshots without tokens or corridor still decode.
        val legacySync = SidecarJson.decodeFromString<SyncSnapshotPayload>(
            """{"v":1,"session":{"v":1,"sid":"s","rev":1,"state":"IDLE","ts":1},"ts":2,"extra":[1,2]}""",
        )
        assertNull(legacySync.themeTokens)
        assertNull(legacySync.corridor)
    }

    @Test
    fun simplifiesCollinearRoutesAndRespectsPointBudget() {
        val straight = List(200) { SidecarGeoPoint(13.0 + it * 0.0001, 80.25) }
        assertEquals(2, SidecarGeometry.simplifyRoute(straight).size)

        val zigzag = List(5_000) { SidecarGeoPoint(13.0 + it * 0.0001, 80.25 + if (it % 2 == 0) 0.0 else 0.0003) }
        val budgeted = SidecarGeometry.simplifyRoute(zigzag, maxPoints = 300)
        assertTrue("Expected <= 300 points, got ${budgeted.size}", budgeted.size <= 300)
        assertEquals(zigzag.first(), budgeted.first())
        assertEquals(zigzag.last(), budgeted.last())
    }

    @Test
    fun themeCatalogShipsTenThemesWithValidTwelveTokenSets() {
        val labels = ThemeCatalog.BUILT_IN.map { it.label }
        assertEquals(
            listOf(
                "Dusk Slate", "Phosphor", "Voltage", "Synthwave", "Wireframe",
                "Pit Lane", "Lapis", "Deep Sweep", "Wet Asphalt", "Moonless",
            ),
            labels,
        )
        ThemeCatalog.BUILT_IN.forEach { theme ->
            val colors = listOf(
                theme.hudAccent, theme.background, theme.majorRoads.color, theme.mediumRoads.color,
                theme.minorRoads.color, theme.routeGlow.color, theme.routeCore.color, theme.water.color,
                theme.buildings.color, theme.labels.color, theme.bikeLanes.color, theme.hazards.color,
            )
            assertEquals(12, colors.size)
            colors.forEach { assertTrue("${theme.id} has invalid color $it", SidecarColors.isValid(it)) }
            assertEquals(theme, theme.sanitized())
            assertEquals(ThemeId.valueOf(theme.id), ThemeCatalog.themeIdFor(theme.id))
        }
        assertEquals("#00F0FF", ThemeCatalog.forThemeId(ThemeId.WIREFRAME).majorRoads.color)
        assertEquals(ThemeId.CUSTOM, ThemeCatalog.themeIdFor(ThemeCatalog.customKeyFor("Coastal Dawn!")))
        assertEquals("CUSTOM_COASTAL_DAWN", ThemeCatalog.customKeyFor("Coastal Dawn!"))
        assertEquals(0xFF39FF14.toInt(), SidecarColors.toArgb("#39ff14"))
    }

    @Test
    fun themeTokensPayloadCarriesCatalogAndSanitizesHostileValues() {
        val custom = ThemeCatalog.DEFAULT.copy(
            id = "CUSTOM_RIDGE",
            label = "Ridge",
            majorRoads = LayerStyleToken("#ABCDEF", width = 6.5f, opacity = 0.7f),
        )
        val payload = ThemeTokensPayload(
            activeThemeKey = custom.id,
            activeTokens = custom,
            themes = ThemeCatalog.BUILT_IN + custom,
            timestampMs = 30L,
        )
        val bytes = SidecarJson.encodeToBytes(payload)
        assertTrue("Theme catalog payload should stay small, got ${bytes.size}", bytes.size < 12_000)
        val back = SidecarJson.decodeFromBytes<ThemeTokensPayload>(bytes)
        assertEquals(payload, back)
        assertEquals(11, back.themes.size)

        val hostile = custom.copy(
            hudAccent = "red",
            majorRoads = LayerStyleToken("#12345", width = Float.NaN, opacity = 7f),
        ).sanitized()
        assertEquals(ThemeCatalog.DEFAULT.hudAccent, hostile.hudAccent)
        assertEquals(ThemeCatalog.DEFAULT.majorRoads.color, hostile.majorRoads.color)
        assertEquals(ThemeCatalog.DEFAULT.majorRoads.width, hostile.majorRoads.width)
        assertEquals(1f, hostile.majorRoads.opacity)
    }

    @Test
    fun freeRoamSessionSetPrefsCommandAndAtlasPhoneThemesRoundTrip() {
        assertTrue(SessionState.FREE_ROAM.isActiveSession())
        assertTrue(SessionState.FREE_ROAM.isFreeRoam())
        assertFalse(SessionState.NAVIGATING.isFreeRoam())

        val freeRoamFreshness = WatchFreshnessEvaluator.evaluate(
            sessionState = SessionState.FREE_ROAM,
            isPhoneReachable = true,
            lastPacketElapsedRealtimeMs = 1_000L,
            nowElapsedRealtimeMs = 2_000L,
        )
        assertEquals(FreshnessState.LIVE, freeRoamFreshness.freshness)
        assertFalse(freeRoamFreshness.allowHaptics)

        val delayedFreeRoam = WatchFreshnessEvaluator.evaluate(
            sessionState = SessionState.FREE_ROAM,
            isPhoneReachable = true,
            lastPacketElapsedRealtimeMs = 1_000L,
            nowElapsedRealtimeMs = 6_500L,
        )
        assertEquals(FreshnessState.DELAYED, delayedFreeRoam.freshness)
        assertFalse(delayedFreeRoam.allowHaptics)

        val delayedNavigating = WatchFreshnessEvaluator.evaluate(
            sessionState = SessionState.NAVIGATING,
            isPhoneReachable = true,
            lastPacketElapsedRealtimeMs = 1_000L,
            nowElapsedRealtimeMs = 6_500L,
        )
        assertEquals(FreshnessState.DELAYED, delayedNavigating.freshness)
        assertTrue(delayedNavigating.allowHaptics)

        val delayedOffRoute = WatchFreshnessEvaluator.evaluate(
            sessionState = SessionState.OFF_ROUTE,
            isPhoneReachable = true,
            lastPacketElapsedRealtimeMs = 1_000L,
            nowElapsedRealtimeMs = 6_500L,
        )
        assertEquals(FreshnessState.DELAYED, delayedOffRoute.freshness)
        assertFalse(delayedOffRoute.allowHaptics)

        val settings = SettingsPayload(freeRoamMap = true, languageTag = "de", timestampMs = 42L)
        val settingsJson = SidecarJson.encodeToString(settings)
        assertTrue(settingsJson.contains("\"freeRoam\":true"))
        assertTrue(settingsJson.contains("\"lang\":\"de\""))
        assertEquals(settings, SidecarJson.decodeFromString<SettingsPayload>(settingsJson))

        // Older phones omit "lang", so decoded settings keep null (follow watch system locale).
        val legacySettings = SidecarJson.decodeFromString<SettingsPayload>("""{"v":1,"ts":42}""")
        assertEquals(null, legacySettings.languageTag)

        val cmd = WatchCommandPayload(
            commandId = "c-prefs",
            type = CommandType.SET_PREFS,
            unitSystem = UnitSystem.IMPERIAL,
            hapticsEnabled = false,
            mirrorHazards = false,
            freeRoamMap = true,
            timestampMs = 43L,
        )
        val back = SidecarJson.decodeFromBytes<WatchCommandPayload>(SidecarJson.encodeToBytes(cmd))
        assertEquals(cmd, back)

        assertEquals(2, ThemeCatalog.PHONE_BUILT_IN.size)
        assertEquals("Atlas Day", ThemeCatalog.forThemeId(ThemeId.ATLAS_DAY).label)
        assertEquals("Atlas Night", ThemeCatalog.forThemeId(ThemeId.ATLAS_NIGHT).label)
        assertEquals(ThemeId.ATLAS_DAY, ThemeCatalog.themeIdFor("ATLAS_DAY"))
        assertEquals(ThemeId.ATLAS_NIGHT, ThemeCatalog.themeIdFor("ATLAS_NIGHT"))
    }
}
