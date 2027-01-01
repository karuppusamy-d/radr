package net.techbuz.ridehud.i18n

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import net.techbuz.ridehud.R
import net.techbuz.ridehud.data.account.FirebaseAuthRestClient
import net.techbuz.ridehud.data.map.catalog.RegionBbox
import net.techbuz.ridehud.data.map.catalog.RegionCatalog
import net.techbuz.ridehud.data.map.catalog.RegionCatalogEntry
import net.techbuz.ridehud.data.map.catalog.RegionPackManifest
import net.techbuz.ridehud.data.navigation.BackendProxyAuthHeaders
import net.techbuz.ridehud.data.navigation.BackendProxyAuthProvider
import net.techbuz.ridehud.data.navigation.BackendProxyConfig
import net.techbuz.ridehud.data.navigation.NearbyPlace
import net.techbuz.ridehud.data.navigation.SqliteGeocoder
import net.techbuz.ridehud.data.navigation.StadiaPeliasGeocoder
import net.techbuz.ridehud.data.share.OutgoingShare
import net.techbuz.ridehud.data.share.SharedLocation
import net.techbuz.ridehud.data.share.SharedLocationParser
import net.techbuz.ridehud.data.share.SharedPoint
import net.techbuz.ridehud.domain.navigation.DROPPED_PIN
import net.techbuz.ridehud.domain.navigation.GeoPoint
import net.techbuz.ridehud.domain.navigation.SearchResult
import net.techbuz.ridehud.domain.navigation.samePlace
import net.techbuz.ridehud.map.OfflineMapStyleBuilder
import net.techbuz.ridehud.map.RideHudMapLayers
import net.techbuz.ridehud.map.TapCandidate
import net.techbuz.ridehud.map.pickTapped
import net.techbuz.ridehud.navigation.NavNotificationFormatter
import net.techbuz.ridehud.navigation.VoiceCueFormatter
import net.techbuz.ridehud.ui.RideHudFormat
import net.techbuz.ridehud.core.protocol.HapticCueStage
import net.techbuz.ridehud.core.protocol.ManeuverModifier
import net.techbuz.ridehud.core.protocol.ManeuverType
import net.techbuz.ridehud.core.protocol.NavTickPayload
import net.techbuz.ridehud.core.protocol.RiderProfile
import net.techbuz.ridehud.core.protocol.SessionState
import net.techbuz.ridehud.core.protocol.ThemeId
import net.techbuz.ridehud.core.protocol.UnitSystem
import net.techbuz.ridehud.offline.valhalla.LatLon
import net.techbuz.ridehud.offline.valhalla.search.PlaceSearchResult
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
        assertEquals("es", AppLanguage.normalizeTag("es-MX"))
        assertEquals("it", AppLanguage.normalizeTag("it-CH"))
        assertEquals("nl", AppLanguage.normalizeTag("nl-BE"))
        assertEquals("ja", AppLanguage.normalizeTag("ja-JP"))
        assertEquals("ko", AppLanguage.normalizeTag("ko-KR"))
        assertEquals("ta", AppLanguage.normalizeTag("ta-IN"))
        assertEquals("hi", AppLanguage.normalizeTag("hi-IN"))
        assertNull(AppLanguage.normalizeTag("pt-BR"))
        assertNull(AppLanguage.normalizeTag("ar-SA"))
        assertNull(AppLanguage.normalizeTag(""))
        assertNull(AppLanguage.normalizeTag("   "))
        assertNull(AppLanguage.normalizeTag(null))

        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromTag("en-US"))
        assertEquals(AppLanguage.GERMAN, AppLanguage.fromTag("de-AT"))
        assertEquals(AppLanguage.FRENCH, AppLanguage.fromTag("fr-CA"))
        assertEquals(AppLanguage.SPANISH, AppLanguage.fromTag("es-ES"))
        assertEquals(AppLanguage.ITALIAN, AppLanguage.fromTag("it-IT"))
        assertEquals(AppLanguage.DUTCH, AppLanguage.fromTag("nl-NL"))
        assertEquals(AppLanguage.JAPANESE, AppLanguage.fromTag("ja-JP"))
        assertEquals(AppLanguage.KOREAN, AppLanguage.fromTag("ko-KR"))
        assertEquals(AppLanguage.TAMIL, AppLanguage.fromTag("ta-IN"))
        assertEquals(AppLanguage.HINDI, AppLanguage.fromTag("hi-IN"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag("pt-BR"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(""))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(null))
    }

    @Test
    fun rideHudFormatFormatsValuesAcrossAllSupportedLanguages() {
        val enInstruction = withLanguage(AppLanguage.ENGLISH) { ctx ->
            assertEquals("1.5 km", RideHudFormat.distance(ctx, 1_500, UnitSystem.METRIC))
            assertEquals("330 ft", RideHudFormat.distance(ctx, 100, UnitSystem.IMPERIAL))
            assertEquals(ctx.getString(R.string.unit_unknown_value), RideHudFormat.distance(ctx, null, UnitSystem.METRIC))
            assertEquals("80" to "km/h", RideHudFormat.speedParts(ctx, 80, UnitSystem.METRIC).let { it.value to it.unit })
            assertEquals("50" to "mph", RideHudFormat.speedParts(ctx, 80, UnitSystem.IMPERIAL).let { it.value to it.unit })
            assertEquals("59 min", RideHudFormat.duration(ctx, 59))
            assertEquals("1 hr", RideHudFormat.duration(ctx, 60))
            assertEquals("2 hr 5 min", RideHudFormat.duration(ctx, 125))
            assertEquals("1.5 MB", RideHudFormat.storage(ctx, 1_572_864L))
            assertEquals("2.0 GB", RideHudFormat.storage(ctx, 2_147_483_648L))
            RideHudFormat.instruction(ctx, ManeuverType.TURN_LEFT, ManeuverModifier.LEFT, "Anna Salai").also {
                assertEquals("Turn left onto Anna Salai", it)
            }
        }
        val nonEnglish = AppLanguage.entries.filter { it != AppLanguage.SYSTEM && it != AppLanguage.ENGLISH }
        for (lang in nonEnglish) {
            val locale = Locale.forLanguageTag(lang.tag!!)
            val onePointFive = RideHudFormat.formatOneDecimal(1.5, locale)
            val twoPointZero = RideHudFormat.formatOneDecimal(2.0, locale)
            val fiftyNine = RideHudFormat.formatInt(59, locale)
            val one = RideHudFormat.formatInt(1, locale)
            val two = RideHudFormat.formatInt(2, locale)
            val five = RideHudFormat.formatInt(5, locale)
            withLanguage(lang) { ctx ->
                assertEquals(ctx.getString(R.string.unit_kilometers_short, onePointFive), RideHudFormat.distance(ctx, 1_500, UnitSystem.METRIC))
                assertTrue(RideHudFormat.distance(ctx, 1_500, UnitSystem.METRIC).contains(onePointFive))
                assertEquals(ctx.getString(R.string.unit_kmh_label), RideHudFormat.speedParts(ctx, 80, UnitSystem.METRIC).unit)
                assertEquals(ctx.getString(R.string.unit_mph_label), RideHudFormat.speedParts(ctx, 80, UnitSystem.IMPERIAL).unit)
                assertEquals(ctx.getString(R.string.unit_min_short, fiftyNine), RideHudFormat.duration(ctx, 59))
                assertEquals(ctx.getString(R.string.unit_hr_short, one), RideHudFormat.duration(ctx, 60))
                assertEquals(ctx.getString(R.string.unit_hr_min_short, two, five), RideHudFormat.duration(ctx, 125))
                assertEquals(ctx.getString(R.string.unit_mb, onePointFive), RideHudFormat.storage(ctx, 1_572_864L))
                assertEquals(ctx.getString(R.string.unit_gb, twoPointZero), RideHudFormat.storage(ctx, 2_147_483_648L))
                val instruction = RideHudFormat.instruction(ctx, ManeuverType.TURN_LEFT, ManeuverModifier.LEFT, "Anna Salai")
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
        val nonEnglish = AppLanguage.entries.filter { it != AppLanguage.SYSTEM && it != AppLanguage.ENGLISH }
        for (lang in nonEnglish) {
            val locale = Locale.forLanguageTag(lang.tag!!)
            val oneDecimal = RideHudFormat.formatOneDecimal(1.0, locale)
            val twoDecimal = RideHudFormat.formatOneDecimal(2.0, locale)
            withLanguage(lang) { ctx ->
                val action = ctx.getString(R.string.tts_maneuver_turn_right)
                val oneKm = ctx.resources.getQuantityString(R.plurals.tts_distance_kilometers, 1, oneDecimal)
                val twoKm = ctx.resources.getQuantityString(R.plurals.tts_distance_kilometers, 2, twoDecimal)
                val oneMi = ctx.resources.getQuantityString(R.plurals.tts_distance_miles, 1, oneDecimal)
                val twoMi = ctx.resources.getQuantityString(R.plurals.tts_distance_miles, 2, twoDecimal)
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
        val allLanguages = AppLanguage.entries.filter { it != AppLanguage.SYSTEM }
        for (lang in allLanguages) {
            withLanguage(lang) { ctx ->
                val sample = NavNotificationFormatter.ride(ctx, tick(meters = 280), 20_000, "Home", null)
                assertEquals(
                    ctx.getString(
                        R.string.notif_distance_maneuver,
                        RideHudFormat.distance(ctx, 280, UnitSystem.METRIC),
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
        fun expectedNames(vararg keys: String) = keys.joinToString(prefix = """["case",""", postfix = """,""]""", separator = ",") {
            """["!=",["string",["get","$it"],""],""],["get","$it"]"""
        }
        val enStyle = OfflineMapStyleBuilder.buildStyleJson(null, ThemeId.ATLAS_NIGHT, "en")
        assertTrue(enStyle.contains(expectedNames("name:en", "name_en", "name:latin", "name")))
        val pmtiles = File(tmp.root, "region.pmtiles")
        for (lang in listOf("de", "fr", "es", "it", "nl", "ja", "ko", "ta", "hi")) {
            val onlineStyle = OfflineMapStyleBuilder.buildStyleJson(null, ThemeId.ATLAS_NIGHT, lang)
            assertTrue(onlineStyle.contains(expectedNames("name:$lang", "name_$lang", "name:latin", "name:en", "name")))
            assertTrue(onlineStyle.contains(""""font-faces":"""))
            assertTrue(onlineStyle.contains(OfflineMapStyleBuilder.FONT_DEVANAGARI_REGULAR))
            assertTrue(onlineStyle.contains(OfflineMapStyleBuilder.FONT_TAMIL_REGULAR))
            val offlineStyle = OfflineMapStyleBuilder.buildStyleJson(pmtiles, ThemeId.ATLAS_NIGHT, lang)
            assertTrue(offlineStyle.contains(expectedNames("name:$lang", "name", "name:en")))
        }

        val finger = GeoPoint(48.137, 11.576)
        val candidate = TapCandidate(
            layerId = RideHudMapLayers.idFor(RideHudMapLayers.LABELS_PLACES, "ofm"),
            point = finger,
            properties = mapOf(
                "name" to "Lokal",
                "name:en" to "Munich",
                "name:de" to "M\u00fcnchen",
                "name_fr" to "Munich FR",
                "name:ja" to "\u30df\u30e5\u30f3\u30d8\u30f3",
                "name:ta" to "\u0bae\u0bbf\u0baf\u0bc2\u0ba9\u0bbf\u0b95\u0bcd",
                "name:hi" to "\u092e\u094d\u092f\u0942\u0928\u093f\u0916",
            ),
        )
        assertEquals("Munich", pickTapped(listOf(candidate), finger, "en")?.name)
        assertEquals("M\u00fcnchen", pickTapped(listOf(candidate), finger, "de")?.name)
        assertEquals("Munich FR", pickTapped(listOf(candidate), finger, "fr")?.name)
        assertEquals("\u30df\u30e5\u30f3\u30d8\u30f3", pickTapped(listOf(candidate), finger, "ja")?.name)
        assertEquals("\u0bae\u0bbf\u0baf\u0bc2\u0ba9\u0bbf\u0b95\u0bcd", pickTapped(listOf(candidate), finger, "ta")?.name)
        assertEquals("\u092e\u094d\u092f\u0942\u0928\u093f\u0916", pickTapped(listOf(candidate), finger, "hi")?.name)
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
    fun unnamedNearbyPlacesAreNamedInTheAppLanguage() {
        withLanguage(AppLanguage.GERMAN) { ctx ->
            for (place in NearbyPlace.entries) {
                val unnamed = PlaceSearchResult(
                    id = 1L, name = "Generic", nameEn = null, category = place.category, kind = place.kind, location = LatLon(48.13, 11.58),
                    context = "Mitte", isGenericName = true, importance = 0.1, distanceMeters = 100.0, score = 0.0,
                )
                val fallback = place.kind.replace('_', ' ').replaceFirstChar { it.titlecase() }
                val title = SqliteGeocoder.toSearchResult(ctx, unnamed, UnitSystem.METRIC).title
                assertTrue("$place is named $title", title != fallback && title != "Generic")
            }
        }
    }

    @Test
    fun outgoingShareDestinationInPreservesEmbeddedViaText() {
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
    fun localizedSharesRoundTripThroughTheIncomingParser() {
        val pin = SharedPoint(GeoPoint(13.05, 80.25))
        val stop = SharedPoint(GeoPoint(13.06, 80.24), "Station (North)")
        for (language in AppLanguage.entries.filter { it != AppLanguage.SYSTEM }) {
            withLanguage(language) { ctx ->
                fun parse(share: OutgoingShare): SharedLocation.Place =
                    SharedLocationParser.parse(share.message(ctx)) as SharedLocation.Place

                assertEquals(language.name, pin, parse(OutgoingShare.Place(pin)).destination)
                for (destination in listOf(pin, pin.copy(label = "Cafe (East)"))) {
                    for (stops in listOf(emptyList(), listOf(stop))) {
                        val trip = OutgoingShare.Trip(destination, stops, RiderProfile.MOTORCYCLE)
                        val parsed = parse(trip)
                        assertEquals(trip.title(ctx), destination, parsed.destination)
                        assertEquals(trip.title(ctx), stops.map { it.point }, parsed.stops.map { it.point })
                    }
                }
            }
        }
    }

    @Test
    fun localizedLocationPlaceholdersAreNeverImportedAsNames() {
        for (language in AppLanguage.entries.filter { it != AppLanguage.SYSTEM }) {
            withLanguage(language) { ctx ->
                for (id in listOf(R.string.incoming_shared_location, R.string.explore_your_location, R.string.place_dropped_pin)) {
                    val label = ctx.getString(id)
                    assertEquals(label, SharedLocation.Unreadable, SharedLocationParser.parse(label))
                }
            }
        }
    }

    @Test
    fun sharedLocationParserIgnoresLocalizedPlaceholderNames() {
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
            "Marcador colocado",
            "Ubicaci\u00f3n compartida",
            "Mi ubicaci\u00f3n",
            "Ubicaci\u00f3n actual",
            "Ubicaci\u00f3n",
            "Segnaposto",
            "Posizione condivisa",
            "La mia posizione",
            "Posizione attuale",
            "Posizione",
            "Geplaatste pin",
            "Gedeelde locatie",
            "Mijn locatie",
            "Huidige locatie",
            "Locatie",
            "\u30c9\u30ed\u30c3\u30d7\u3057\u305f\u30d4\u30f3",
            "\u5171\u6709\u3055\u308c\u305f\u4f4d\u7f6e\u60c5\u5831",
            "\u73fe\u5728\u5730",
            "\u4f4d\u7f6e\u60c5\u5831",
            "\uc9c0\uc815\ud55c \ud540",
            "\uacf5\uc720\ub41c \uc704\uce58",
            "\ub0b4 \uc704\uce58",
            "\ud604\uc7ac \uc704\uce58",
            "\uc704\uce58",
            "\u0b95\u0bc1\u0bb1\u0bbf\u0ba4\u0bcd\u0ba4 \u0b87\u0b9f\u0bae\u0bcd",
            "\u0baa\u0b95\u0bbf\u0bb0\u0bcd\u0ba8\u0bcd\u0ba4 \u0b87\u0b9f\u0bae\u0bcd",
            "\u0b8e\u0ba9\u0bcd \u0b87\u0b9f\u0bae\u0bcd",
            "\u0ba4\u0bb1\u0bcd\u0baa\u0bcb\u0ba4\u0bc8\u0baf \u0b87\u0b9f\u0bae\u0bcd",
            "\u0b87\u0b9f\u0bae\u0bcd",
            "\u092a\u093f\u0928 \u0915\u093f\u092f\u093e \u0917\u092f\u093e \u0938\u094d\u0925\u093e\u0928",
            "\u0938\u093e\u091d\u093e \u0915\u093f\u092f\u093e \u0917\u092f\u093e \u0938\u094d\u0925\u093e\u0928",
            "\u092e\u0947\u0930\u093e \u0938\u094d\u0925\u093e\u0928",
            "\u0935\u0930\u094d\u0924\u092e\u093e\u0928 \u0938\u094d\u0925\u093e\u0928",
            "\u0938\u094d\u0925\u093e\u0928",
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
                baseUrl = "https://proxy.ridehud.example",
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
            baseUrl = "https://auth.ridehud.example/v1",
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
        val sentinels = listOf(
            DROPPED_PIN,
            "Gesetzte Markierung",
            "Rep\u00e8re plac\u00e9",
            "Marcador colocado",
            "Segnaposto",
            "Geplaatste pin",
            "\u30c9\u30ed\u30c3\u30d7\u3057\u305f\u30d4\u30f3",
            "\uc9c0\uc815\ud55c \ud540",
            "\u0b95\u0bc1\u0bb1\u0bbf\u0ba4\u0bcd\u0ba4 \u0b87\u0b9f\u0bae\u0bcd",
            "\u092a\u093f\u0928 \u0915\u093f\u092f\u093e \u0917\u092f\u093e \u0938\u094d\u0925\u093e\u0928",
        )
        for (first in sentinels) {
            for (second in sentinels) {
                assertFalse("$first vs $second", samePlace(a, first, fiftyMetersAway, second))
                assertTrue("$first vs $second", samePlace(a, first, oneMeterAway, second))
            }
        }
        assertTrue(samePlace(a, "Cafe", fiftyMetersAway, "Cafe"))
    }
}
