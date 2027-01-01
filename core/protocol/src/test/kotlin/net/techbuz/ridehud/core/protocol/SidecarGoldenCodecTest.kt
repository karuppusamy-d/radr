package net.techbuz.ridehud.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SidecarGoldenCodecTest {

    @Test
    fun decodesSpecGoldenNavTickVerbatim() {
        val goldenJson = """
            {
              "v": 1,
              "sid": "session-uuid",
              "rev": 2,
              "seq": 148,
              "ts": 1797672000000,
              "state": "NAVIGATING",
              "mid": "m-04",
              "mtype": "TURN_RIGHT",
              "mmod": "SHARP_RIGHT",
              "distM": 185,
              "road": "MG Road",
              "spdKmh": 46,
              "remM": 6420,
              "etaSec": 1797672620,
              "cue": "ADVANCE",
              "theme": "PHOSPHOR",
              "units": "METRIC"
            }
        """.trimIndent()

        val decoded = SidecarJson.decodeFromString<NavTickPayload>(goldenJson)
        assertEquals(1, decoded.protocolVersion)
        assertEquals("session-uuid", decoded.sessionId)
        assertEquals(2, decoded.routeRevision)
        assertEquals(148L, decoded.sequenceNumber)
        assertEquals(1797672000000L, decoded.timestampMs)
        assertEquals(SessionState.NAVIGATING, decoded.state)
        assertEquals("m-04", decoded.maneuverId)
        assertEquals(ManeuverType.TURN_RIGHT, decoded.maneuverType)
        assertEquals(ManeuverModifier.SHARP_RIGHT, decoded.maneuverModifier)
        assertEquals(185, decoded.distanceToManeuverMeters)
        assertEquals("MG Road", decoded.roadName)
        assertEquals(46, decoded.speedKmh)
        assertEquals(6420, decoded.remainingDistanceMeters)
        assertEquals(1797672620L, decoded.etaEpochSeconds)
        assertEquals(HapticCueStage.ADVANCE, decoded.hapticCue)
        assertEquals(ThemeId.PHOSPHOR, decoded.themeId)
        assertEquals(UnitSystem.METRIC, decoded.unitSystem)

        val encodedBytes = SidecarJson.encodeToBytes(decoded)
        assertTrue("Expected compact nav tick <= 350 bytes, got ${encodedBytes.size}", encodedBytes.size <= 350)
        assertEquals(decoded, SidecarJson.decodeFromBytes<NavTickPayload>(encodedBytes))
    }

    @Test
    fun unknownFieldsAndFutureEnumValuesFallbackSafely() {
        val futureJson = """
            {
              "v": 2,
              "sid": "s-future",
              "rev": 5,
              "seq": 9,
              "ts": 1797672999000,
              "state": "FUTURE_STATE",
              "mid": "m-99",
              "mtype": "TELEPORT_UP",
              "mmod": "VERTICAL",
              "cue": "DOUBLE_BUZZ",
              "theme": "NEON_PURPLE",
              "units": "NAUTICAL",
              "futureField": {"nested": true}
            }
        """.trimIndent()

        val decoded = SidecarJson.decodeFromString<NavTickPayload>(futureJson)
        assertEquals(2, decoded.protocolVersion)
        assertEquals(SessionState.UNKNOWN, decoded.state)
        assertEquals(ManeuverType.UNKNOWN, decoded.maneuverType)
        assertEquals(ManeuverModifier.UNKNOWN, decoded.maneuverModifier)
        assertEquals(HapticCueStage.UNKNOWN, decoded.hapticCue)
        assertEquals(ThemeId.UNKNOWN, decoded.themeId)
        assertEquals(UnitSystem.UNKNOWN, decoded.unitSystem)
    }

    @Test
    fun roundTripsAllControlAndSyncPayloads() {
        val route = RouteMetadataPayload(
            sessionId = "s-1",
            routeId = "r-1",
            routeRevision = 1,
            destinationLabel = "Cubbon Park",
            riderProfile = RiderProfile.BICYCLE,
            totalDistanceMeters = 8_500,
            timestampMs = 1_000L,
        )
        val session = SessionStatePayload(
            sessionId = "s-1",
            routeRevision = 1,
            state = SessionState.NAVIGATING,
            riderProfile = RiderProfile.BICYCLE,
            timestampMs = 1_000L,
        )
        val settings = SettingsPayload(
            themeId = ThemeId.PIT_LANE,
            unitSystem = UnitSystem.IMPERIAL,
            hapticsEnabled = false,
            riderProfile = RiderProfile.MOTORCYCLE,
            timestampMs = 1_100L,
        )
        val cmd = WatchCommandPayload(
            commandId = "cmd-1",
            type = CommandType.SET_THEME,
            themeId = ThemeId.WIREFRAME,
            timestampMs = 1_200L,
        )
        val ack = CommandAckPayload(
            commandId = "cmd-1",
            accepted = true,
            reason = null,
            timestampMs = 1_250L,
        )
        val sync = SyncSnapshotPayload(
            session = session,
            route = route,
            nav = null,
            settings = settings,
            timestampMs = 1_300L,
        )

        assertEquals(route, SidecarJson.decodeFromBytes<RouteMetadataPayload>(SidecarJson.encodeToBytes(route)))
        assertEquals(session, SidecarJson.decodeFromBytes<SessionStatePayload>(SidecarJson.encodeToBytes(session)))
        assertEquals(settings, SidecarJson.decodeFromBytes<SettingsPayload>(SidecarJson.encodeToBytes(settings)))
        assertEquals(cmd, SidecarJson.decodeFromBytes<WatchCommandPayload>(SidecarJson.encodeToBytes(cmd)))
        assertEquals(ack, SidecarJson.decodeFromBytes<CommandAckPayload>(SidecarJson.encodeToBytes(ack)))
        assertFalse(SidecarJson.encodeToString(ack).contains("\"reason\""))
        assertEquals(sync, SidecarJson.decodeFromBytes<SyncSnapshotPayload>(SidecarJson.encodeToBytes(sync)))
    }

    @Test
    fun truncatesRoadNamesSafely() {
        assertNull(SidecarJson.truncateRoadName(null))
        assertNull(SidecarJson.truncateRoadName("   "))
        assertEquals("MG Road", SidecarJson.truncateRoadName("  MG Road  "))
        val longName = "Outer Ring Road Service Lane Towards Bellandur Lake Junction"
        val truncated = SidecarJson.truncateRoadName(longName)!!
        assertEquals(SidecarConstants.MAX_ROAD_NAME_CHARS, truncated.length)
    }

    @Test
    fun ridersOfAGroupStaySmallAndNeverPrintAPlace() {
        val golden = """{"v":1,"sid":"s-1","seq":7,"col":false,"r":[{"n":3,"lat":13.058012,"lon":80.254031,"m":"J","hdg":90,"old":false},{"n":4,"lat":13.0581,"lon":80.2541,"old":true}]}"""
        val riders = RidersPayload(
            sessionId = "s-1",
            sequenceNumber = 7,
            riders = listOf(WatchRider(3, 13.058012, 80.254031, mark = "J", headingDeg = 90), WatchRider(4, 13.0581, 80.2541, isOld = true)),
        )
        assertEquals(golden, SidecarJson.encodeToString(riders))
        assertEquals(riders, SidecarJson.decodeFromString<RidersPayload>(golden))
        assertFalse("$riders ${riders.riders}".contains("13."))
        // A newer phone may say more.
        assertEquals(1, SidecarJson.decodeFromString<RidersPayload>("""{"sid":"s","seq":1,"new":1,"r":[{"n":1,"lat":1.0,"lon":2.0,"x":"y"}]}""").riders.size)
        val full = riders.copy(riders = List(19) { riders.riders[0].copy(number = it) })
        assertTrue(SidecarJson.encodeToBytes(full).size < 2_000)
    }
}
