package com.radr.app.i18n

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import com.radr.app.R
import com.radr.app.data.account.FirebaseAuthRestClient
import com.radr.app.data.map.catalog.RegionBbox
import com.radr.app.data.map.catalog.RegionCatalog
import com.radr.app.data.map.catalog.RegionCatalogEntry
import com.radr.app.data.map.catalog.RegionPackManifest
import com.radr.app.data.navigation.BackendProxyAuthHeaders
import com.radr.app.data.navigation.BackendProxyAuthProvider
import com.radr.app.data.navigation.BackendProxyConfig
import com.radr.app.data.navigation.SqliteGeocoder
import com.radr.app.data.navigation.StadiaPeliasGeocoder
import com.radr.app.data.share.OutgoingShare
import com.radr.app.data.share.SharedLocation
import com.radr.app.data.share.SharedLocationParser
import com.radr.app.domain.navigation.DROPPED_PIN
import com.radr.app.domain.navigation.GeoPoint
import com.radr.app.domain.navigation.SearchResult
import com.radr.app.domain.navigation.samePlace
import com.radr.app.map.OfflineMapStyleBuilder
import com.radr.app.map.RadrMapLayers
import com.radr.app.map.TapCandidate
import com.radr.app.map.pickTapped
import com.radr.app.navigation.NavNotificationFormatter
import com.radr.app.navigation.VoiceCueFormatter
import com.radr.app.ui.RadrFormat
import com.radr.core.protocol.HapticCueStage
import com.radr.core.protocol.ManeuverModifier
import com.radr.core.protocol.ManeuverType
import com.radr.core.protocol.NavTickPayload
import com.radr.core.protocol.SessionState
import com.radr.core.protocol.ThemeId
import com.radr.core.protocol.UnitSystem
import com.radr.offline.valhalla.LatLon
import com.radr.offline.valhalla.search.PlaceSearchResult
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AppLocalesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // Sets both LocaleManager and the configuration context so SDK 33+ resource lookup and effectiveLocale agree.
    private fun <T> withLanguage(language: AppLanguage, block: (Context) -> T): T {
        val base = RuntimeEnvironment.getApplication()
        val manager = base.getSystemService(LocaleManager::class.java)
        val previousLocales = manager?.applicationLocales
        val previousDefault = Locale.getDefault()
        val tag = language.tag ?: "en"
        val locale = Locale.forLanguageTag(tag)
        return try {
            manager?.applicationLocales = if (language.tag == null) {
                LocaleList.getEmptyLocaleList()
            } else {
                LocaleList.forLanguageTags(tag)
            }
            Locale.setDefault(locale)
            val config = Configuration(base.resources.configuration).apply {
                setLocale(locale)
                setLocales(LocaleList(locale))
            }
            block(base.createConfigurationContext(config))
        } finally {
            manager?.applicationLocales = previousLocales ?: LocaleList.getEmptyLocaleList()
            Locale.setDefault(previousDefault)
        }
    }

    private fun tick(
        meters: Int? = 280,
        type: ManeuverType = ManeuverType.TURN_RIGHT,
        modifier: ManeuverModifier = ManeuverModifier.RIGHT,
        state: SessionState = SessionState.NAVIGATING,
        units: UnitSystem = UnitSystem.METRIC,
        road: String? = "Anna Salai",
        cue: HapticCueStage = HapticCueStage.ADVANCE,
    ) = NavTickPayload(
        sessionId = "s-1",
        routeRevision = 1,
        sequenceNumber = 1L,
        timestampMs = 1_000L,
        state = state,
        maneuverId = "m-1",
        maneuverType = type,
        maneuverModifier = modifier,
        distanceToManeuverMeters = meters,
        remainingDistanceMeters = 12_000,
        speedKmh = 54,
        etaEpochSeconds = 1_700_000_000L,
        roadName = road,
        hapticCue = cue,
        unitSystem = units,
    )

    private fun stubClient(responseJson: String, onRequest: (Request) -> Unit): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            onRequest(request)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(responseJson.toResponseBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }
        .build()

    private fun catalogEntry(regionId: String, displayName: String, countryCode: String) = RegionCatalogEntry(
        regionId = regionId,
        displayName = displayName,
        countryCode = countryCode,
        bbox = RegionBbox(0.0, 0.0, 1.0, 1.0),
        buildDate = "2026-01-01",
        osmTimestamp = "2026-01-01T00:00:00Z",
    )

    @Test
    fun normalizeTagAndFromTagHandleSupportedRegionalAndUnsupportedValues() {
        assertEquals("en", AppLanguage.normalizeTag("en"))
        assertEquals("en", AppLanguage.normalizeTag("en-GB"))
        assertEquals("de", AppLanguage.normalizeTag("de-AT"))
        assertEquals("de", AppLanguage.normalizeTag("DE-de"))
        assertEquals("fr", AppLanguage.normalizeTag(" fr-CA "))
        assertNull(AppLanguage.normalizeTag("ja-JP"))
        assertNull(AppLanguage.normalizeTag(""))
        assertNull(AppLanguage.normalizeTag("   "))
        assertNull(AppLanguage.normalizeTag(null))

        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromTag("en-US"))
        assertEquals(AppLanguage.GERMAN, AppLanguage.fromTag("de-AT"))
        assertEquals(AppLanguage.FRENCH, AppLanguage.fromTag("fr-CA"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag("ja-JP"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(""))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(null))
    }

    @Test
    fun radrFormatFormatsValuesAcrossEnglishGermanAndFrench() {
        val enInstruction = withLanguage(AppLanguage.ENGLISH) { ctx ->
            assertEquals("1.5 km", RadrFormat.distance(ctx, 1_500, UnitSystem.METRIC))
            assertEquals("330 ft", RadrFormat.distance(ctx, 100, UnitSystem.IMPERIAL))
            assertEquals(ctx.getString(R.string.unit_unknown_value), RadrFormat.distance(ctx, null, UnitSystem.METRIC))
            assertEquals("80" to "km/h", RadrFormat.speedParts(ctx, 80, UnitSystem.METRIC).let { it.value to it.unit })
            assertEquals("50" to "mph", RadrFormat.speedParts(ctx, 80, UnitSystem.IMPERIAL).let { it.value to it.unit })
            assertEquals("59 min", RadrFormat.duration(ctx, 59))
            assertEquals("1 hr", RadrFormat.duration(ctx, 60))
            assertEquals("2 hr 5 min", RadrFormat.duration(ctx, 125))
            assertEquals("1.5 MB", RadrFormat.storage(ctx, 1_572_864L))
            assertEquals("2.0 GB", RadrFormat.storage(ctx, 2_147_483_648L))
            RadrFormat.instruction(ctx, ManeuverType.TURN_LEFT, ManeuverModifier.LEFT, "Anna Salai").also {
                assertEquals("Turn left onto Anna Salai", it)
            }
        }
        for (lang in listOf(AppLanguage.GERMAN, AppLanguage.FRENCH)) {
            withLanguage(lang) { ctx ->
                assertEquals(ctx.getString(R.string.unit_kilometers_short, "1,5"), RadrFormat.distance(ctx, 1_500, UnitSystem.METRIC))
                assertTrue(RadrFormat.distance(ctx, 1_500, UnitSystem.METRIC).contains("1,5"))
                assertEquals(ctx.getString(R.string.unit_kmh_label), RadrFormat.speedParts(ctx, 80, UnitSystem.METRIC).unit)
                assertEquals(ctx.getString(R.string.unit_mph_label), RadrFormat.speedParts(ctx, 80, UnitSystem.IMPERIAL).unit)
                assertEquals(ctx.getString(R.string.unit_min_short, "59"), RadrFormat.duration(ctx, 59))
                assertEquals(ctx.getString(R.string.unit_hr_short, "1"), RadrFormat.duration(ctx, 60))
                assertEquals(ctx.getString(R.string.unit_hr_min_short, "2", "5"), RadrFormat.duration(ctx, 125))
                assertEquals(ctx.getString(R.string.unit_mb, "1,5"), RadrFormat.storage(ctx, 1_572_864L))
                assertEquals(ctx.getString(R.string.unit_gb, "2,0"), RadrFormat.storage(ctx, 2_147_483_648L))
                val instruction = RadrFormat.instruction(ctx, ManeuverType.TURN_LEFT, ManeuverModifier.LEFT, "Anna Salai")
                val expected = ctx.getString(R.string.nav_instruction_onto, ctx.getString(R.string.maneuver_turn_left), "Anna Salai")
                assertEquals(expected, instruction)
                assertNotEquals(enInstruction, instruction)
            }
        }
    }

    @Test
    fun voiceCueFormatterLocalizesDistancesAndTurnsAcrossAllLanguages() {
        val enMetricOne = withLanguage(AppLanguage.ENGLISH) { ctx ->
            assertEquals("In 1.0 kilometer, turn right onto Anna Salai.", VoiceCueFormatter.formatAnnouncement(ctx, tick(meters = 1_000), Locale.ENGLISH))
            assertEquals("In 2.0 kilometers, turn right onto Anna Salai.", VoiceCueFormatter.formatAnnouncement(ctx, tick(meters = 2_000), Locale.ENGLISH))
            assertEquals("In 1.0 mile, turn right onto Anna Salai.", VoiceCueFormatter.formatAnnouncement(ctx, tick(meters = 1_609, units = UnitSystem.IMPERIAL), Locale.ENGLISH))
            assertEquals("In 2.0 miles, turn right onto Anna Salai.", VoiceCueFormatter.formatAnnouncement(ctx, tick(meters = 3_219, units = UnitSystem.IMPERIAL), Locale.ENGLISH))
            assertEquals("Now, turn right onto Anna Salai.", VoiceCueFormatter.formatAnnouncement(ctx, tick(meters = 30, cue = HapticCueStage.IMMINENT), Locale.ENGLISH))
            assertEquals("Off route. Looking for a new route.", VoiceCueFormatter.formatAnnouncement(ctx, tick(state = SessionState.OFF_ROUTE, cue = HapticCueStage.OFF_ROUTE), Locale.ENGLISH))
            assertNull(VoiceCueFormatter.formatAnnouncement(ctx, tick(cue = HapticCueStage.NONE), Locale.ENGLISH))
            VoiceCueFormatter.formatAnnouncement(ctx, tick(meters = 1_000), Locale.ENGLISH)!!
        }
        for (lang in listOf(AppLanguage.GERMAN, AppLanguage.FRENCH)) {
            val locale = Locale.forLanguageTag(lang.tag!!)
            withLanguage(lang) { ctx ->
                val action = ctx.getString(R.string.tts_maneuver_turn_right)
                val oneKm = ctx.resources.getQuantityString(R.plurals.tts_distance_kilometers, 1, "1,0")
                val twoKm = ctx.resources.getQuantityString(R.plurals.tts_distance_kilometers, 2, "2,0")
                val oneMi = ctx.resources.getQuantityString(R.plurals.tts_distance_miles, 1, "1,0")
                val twoMi = ctx.resources.getQuantityString(R.plurals.tts_distance_miles, 2, "2,0")
                val actualOneKm = VoiceCueFormatter.formatAnnouncement(ctx, tick(meters = 1_000), locale)!!
                assertEquals(ctx.getString(R.string.tts_in_distance_onto, oneKm, action, "Anna Salai"), actualOneKm)
                assertNotEquals(enMetricOne, actualOneKm)
                assertEquals(ctx.getString(R.string.tts_in_distance_onto, twoKm, action, "Anna Salai"), VoiceCueFormatter.formatAnnouncement(ctx, tick(meters = 2_000), locale))
                assertEquals(ctx.getString(R.string.tts_in_distance_onto, oneMi, action, "Anna Salai"), VoiceCueFormatter.formatAnnouncement(ctx, tick(meters = 1_609, units = UnitSystem.IMPERIAL), locale))
                assertEquals(ctx.getString(R.string.tts_in_distance_onto, twoMi, action, "Anna Salai"), VoiceCueFormatter.formatAnnouncement(ctx, tick(meters = 3_219, units = UnitSystem.IMPERIAL), locale))
                assertEquals(ctx.getString(R.string.tts_now_onto, action, "Anna Salai"), VoiceCueFormatter.formatAnnouncement(ctx, tick(meters = 30, cue = HapticCueStage.IMMINENT), locale))
                assertEquals(ctx.getString(R.string.tts_off_route), VoiceCueFormatter.formatAnnouncement(ctx, tick(state = SessionState.OFF_ROUTE, cue = HapticCueStage.OFF_ROUTE), locale))
            }
        }
    }

    @Test
    fun navNotificationFormatterLocalizesAndKeepsStatusBarChipShort() {
        val distances = listOf(50, 280, 999, 1_000, 1_500, 12_000, 250_000)
        val enTitle = withLanguage(AppLanguage.ENGLISH) { ctx ->
            NavNotificationFormatter.ride(ctx, tick(meters = 280), 20_000, "Home", null).title
        }
        for (lang in listOf(AppLanguage.ENGLISH, AppLanguage.GERMAN, AppLanguage.FRENCH)) {
            withLanguage(lang) { ctx ->
                val sample = NavNotificationFormatter.ride(ctx, tick(meters = 280), 20_000, "Home", null)
                assertEquals(
                    ctx.getString(
                        R.string.notif_distance_maneuver,
                        RadrFormat.distance(ctx, 280, UnitSystem.METRIC),
                        ctx.getString(R.string.maneuver_turn_right),
                    ),
                    sample.title,
                )
                assertEquals("Anna Salai", sample.text)
                if (lang != AppLanguage.ENGLISH) assertNotEquals(enTitle, sample.title)
                assertNull(NavNotificationFormatter.ride(ctx, tick(type = ManeuverType.ARRIVE, road = "Home"), 20_000, "Home", null).text)
                for (units in listOf(UnitSystem.METRIC, UnitSystem.IMPERIAL)) {
                    for (meters in distances) {
                        val chip = NavNotificationFormatter.ride(ctx, tick(meters = meters, units = units), 250_000, "Home", null).chip!!
                        assertTrue("$lang $meters $units -> '$chip' (len=${chip.length})", chip.isNotEmpty() && chip.length < 7)
                    }
                }
            }
        }
    }

    @Test
    fun offlineMapStyleAndMapTapPreferLocalizedNames() {
        val enStyle = OfflineMapStyleBuilder.buildStyleJson(null, ThemeId.ATLAS_NIGHT, "en")
        assertTrue(enStyle.contains("""["coalesce",["get","name:en"],["get","name_en"],["get","name:latin"],["get","name"]]"""))
        val deStyle = OfflineMapStyleBuilder.buildStyleJson(null, ThemeId.ATLAS_NIGHT, "de")
        assertTrue(deStyle.contains("""["coalesce",["get","name:de"],["get","name_de"],["get","name:latin"],["get","name:en"],["get","name"]]"""))
        val frStyle = OfflineMapStyleBuilder.buildStyleJson(null, ThemeId.ATLAS_NIGHT, "fr")
        assertTrue(frStyle.contains("""["coalesce",["get","name:fr"],["get","name_fr"],["get","name:latin"],["get","name:en"],["get","name"]]"""))

        val pmtiles = File(tmp.root, "region.pmtiles")
        val deOffline = OfflineMapStyleBuilder.buildStyleJson(pmtiles, ThemeId.ATLAS_NIGHT, "de")
        assertTrue(deOffline.contains("""["coalesce",["get","name:de"],["get","name"],["get","name:en"]]"""))
        val frOffline = OfflineMapStyleBuilder.buildStyleJson(pmtiles, ThemeId.ATLAS_NIGHT, "fr")
        assertTrue(frOffline.contains("""["coalesce",["get","name:fr"],["get","name"],["get","name:en"]]"""))

        val finger = GeoPoint(48.137, 11.576)
        val candidate = TapCandidate(
            layerId = RadrMapLayers.LABELS_PLACES,
            point = finger,
            properties = mapOf("name" to "Lokal", "name:en" to "Munich", "name:de" to "M\u00fcnchen", "name_fr" to "Munich FR"),
        )
        assertEquals("Munich", pickTapped(listOf(candidate), finger, "en")?.name)
        assertEquals("M\u00fcnchen", pickTapped(listOf(candidate), finger, "de")?.name)
        assertEquals("Munich FR", pickTapped(listOf(candidate), finger, "fr")?.name)
    }

    @Test
    fun regionCatalogLocalizesAndSortsCountryDisplayNames() {
        assertEquals("Germany", RegionPackManifest.resolveCountryDisplayName("DE", null, Locale.ENGLISH))
        assertEquals("Deutschland", RegionPackManifest.resolveCountryDisplayName("DE", null, Locale.GERMAN))
        assertEquals("Allemagne", RegionPackManifest.resolveCountryDisplayName("DE", null, Locale.FRENCH))
        assertEquals("France", RegionPackManifest.resolveCountryDisplayName("FR", null, Locale.ENGLISH))
        assertEquals("Frankreich", RegionPackManifest.resolveCountryDisplayName("FR", null, Locale.GERMAN))
        assertEquals("France", RegionPackManifest.resolveCountryDisplayName("FR", null, Locale.FRENCH))

        val catalog = RegionCatalog(
            regions = listOf(
                catalogEntry("at-vienna", "Vienna", "AT"),
                catalogEntry("de-berlin", "Berlin", "DE"),
                catalogEntry("fr-paris", "Paris", "FR"),
            ),
        )
        assertEquals(listOf("AT", "FR", "DE"), catalog.groupedByCountry(Locale.ENGLISH).map { it.countryCode })
        assertEquals(listOf("DE", "FR", "AT"), catalog.groupedByCountry(Locale.GERMAN).map { it.countryCode })
        assertEquals(listOf("DE", "AT", "FR"), catalog.groupedByCountry(Locale.FRENCH).map { it.countryCode })
    }

    @Test
    fun sqliteGeocoderFormatsUnitsGenericTitlesAndOfflineFlag() {
        val named = PlaceSearchResult(
            id = 1L,
            name = "Tankstelle Mitte",
            nameEn = "Central Fuel",
            category = "amenity",
            kind = "fuel",
            location = LatLon(48.13, 11.58),
            context = "Mitte",
            isGenericName = false,
            importance = 1.0,
            distanceMeters = 1_609.344,
            score = 1.0,
        )
        val generic = named.copy(isGenericName = true)
        withLanguage(AppLanguage.ENGLISH) { ctx ->
            val enMetric = SqliteGeocoder.toSearchResult(ctx, named, UnitSystem.METRIC)
            assertEquals("Central Fuel", enMetric.title)
            assertTrue(enMetric.isOffline)
            assertFalse(enMetric.subtitle.contains("(offline)"))
            assertTrue(enMetric.subtitle.contains("1.6 km"))

            val enImperial = SqliteGeocoder.toSearchResult(ctx, generic, UnitSystem.IMPERIAL)
            assertEquals(ctx.getString(R.string.place_type_fuel), enImperial.title)
            assertTrue(enImperial.isOffline)
            assertTrue(enImperial.subtitle.startsWith("Mitte"))
            assertFalse(enImperial.subtitle.contains(ctx.getString(R.string.place_type_fuel)))
            assertTrue(enImperial.subtitle.contains("1.0 mi"))
        }
        withLanguage(AppLanguage.GERMAN) { ctx ->
            val deResult = SqliteGeocoder.toSearchResult(ctx, named, UnitSystem.METRIC)
            assertEquals("Tankstelle Mitte", deResult.title)
            assertTrue(deResult.isOffline)
            assertTrue(deResult.subtitle.contains("1,6"))
        }
    }

    @Test
    fun outgoingShareDestinationInHandlesEnglishGermanAndFrenchTitles() {
        assertEquals("Hill", OutgoingShare.destinationIn("Ride to Hill", hasStops = false))
        assertEquals("Cafe via Road", OutgoingShare.destinationIn("Ride to Cafe via Road via Tea", hasStops = true))
        assertNull(OutgoingShare.destinationIn("Ride to a dropped pin", hasStops = false))

        assertEquals("M\u00fcnchen", OutgoingShare.destinationIn("Fahrt nach M\u00fcnchen", hasStops = false))
        assertEquals("Cafe \u00fcber Pass", OutgoingShare.destinationIn("Fahrt nach Cafe \u00fcber Pass \u00fcber See", hasStops = true))
        assertNull(OutgoingShare.destinationIn("Fahrt nach eine gesetzte Markierung", hasStops = false))

        assertEquals("Gen\u00e8ve", OutgoingShare.destinationIn("Trajet vers Gen\u00e8ve", hasStops = false))
        assertEquals("Caf\u00e9 via Col", OutgoingShare.destinationIn("Trajet vers Caf\u00e9 via Col via Lac", hasStops = true))
        assertNull(OutgoingShare.destinationIn("Trajet vers un rep\u00e8re plac\u00e9", hasStops = false))
    }

    @Test
    fun sharedLocationParserIgnoresGermanAndFrenchPlaceholderNames() {
        val placeholders = listOf(
            "Gesetzte Markierung",
            "Geteilter Standort",
            "Mein Standort",
            "Aktueller Standort",
            "Standort",
            "Rep\u00e8re plac\u00e9",
            "Position partag\u00e9e",
            "Ma position",
            "Position actuelle",
            "Position",
        )
        for (placeholder in placeholders) {
            assertEquals(placeholder, SharedLocation.Unreadable, SharedLocationParser.parse(placeholder))
            val parsed = SharedLocationParser.parse("$placeholder\n48.1351, 11.5820") as SharedLocation.Place
            assertNull(placeholder, parsed.destination.label)
        }
    }

    @Test
    fun stadiaPeliasGeocoderSendsConfiguredLanguageOnSearchAndPlaceLookup() = runTest {
        var language = "de"
        val requests = mutableListOf<Request>()
        val payload = """{"features":[{"geometry":{"coordinates":[11.58,48.13]},"properties":{"gid":"osm:node:1","name":"Munich"}}]}"""
        val geocoder = StadiaPeliasGeocoder(
            apiKey = "",
            httpClient = stubClient(payload) { requests += it },
            proxyConfig = BackendProxyConfig(
                baseUrl = "https://proxy.radr.example",
                authProvider = BackendProxyAuthProvider { BackendProxyAuthHeaders(appCheckToken = "tok") },
            ),
            languageProvider = { language },
        )

        geocoder.search("Munich").getOrThrow()
        assertEquals("/v1/search", requests.last().url.encodedPath)
        assertEquals("de", requests.last().url.queryParameter("lang"))

        language = "fr"
        geocoder.locate(SearchResult("osm:node:1", "Munich", "", point = null)).getOrThrow()
        assertEquals("/v1/place", requests.last().url.encodedPath)
        assertEquals("fr", requests.last().url.queryParameter("lang"))
    }

    @Test
    fun firebaseAuthRestClientSendsLocaleHeaderOnOobRequests() = runTest {
        var locale = "fr"
        val requests = mutableListOf<Request>()
        val client = FirebaseAuthRestClient(
            apiKey = "test-key",
            baseUrl = "https://auth.radr.example/v1",
            httpClient = stubClient("{}") { requests += it },
            localeProvider = { locale },
        )

        client.sendEmailVerification("id-token")
        assertEquals("/v1/accounts:sendOobCode", requests.last().url.encodedPath)
        assertEquals("fr", requests.last().header("X-Firebase-Locale"))

        locale = "de"
        client.sendPasswordReset("rider@example.com")
        assertEquals("/v1/accounts:sendOobCode", requests.last().url.encodedPath)
        assertEquals("de", requests.last().header("X-Firebase-Locale"))
    }

    @Test
    fun samePlaceTreatsAllDroppedPinSentinelsAsUnnamedPins() {
        val a = GeoPoint(13.0500, 80.2500)
        val fiftyMetersAway = GeoPoint(13.05045, 80.2500)
        val oneMeterAway = GeoPoint(13.050008, 80.2500)
        val sentinels = listOf(DROPPED_PIN, "Gesetzte Markierung", "Rep\u00e8re plac\u00e9")
        for (first in sentinels) {
            for (second in sentinels) {
                assertFalse("$first vs $second", samePlace(a, first, fiftyMetersAway, second))
                assertTrue("$first vs $second", samePlace(a, first, oneMeterAway, second))
            }
        }
        assertTrue(samePlace(a, "Cafe", fiftyMetersAway, "Cafe"))
    }
}
