# Multilingual Support (i18n)

Radr supports runtime multilingual UI, voice guidance, notifications, map label preferences, routing/geocoding language hints, and paired Wear OS watch language sync across `:core:protocol`, `:core:hud`, `:app`, and `:wear`.

## Supported Languages (Wave 1)

Wave 1 ships the launch languages prioritized by market analysis (DACH and France subscription core alongside English):

- English (`en`, base default under `values/`, `unqualifiedResLocale=en`, standardized to US English)
- German (`de`, `values-de/`, covering Germany, Austria, and Switzerland)
- French (`fr`, `values-fr/`, covering France, Belgium, Switzerland, and Canada)

All three languages use Latin script, which is already covered by the bundled Noto Sans SDF glyph ranges (`0-255`, `256-511`, `8192-8447`) in `app/src/main/assets/glyphs/`.

## Per-App Language Switching Architecture

Radr keeps `ComponentActivity` and native platform themes on both phone and watch without adding `androidx.appcompat`.

- Both `app/build.gradle.kts` and `wear/build.gradle.kts` enable `androidResources { generateLocaleConfig = true; localeFilters += listOf("en", "de", "fr") }` with `unqualifiedResLocale=en` in `src/main/res/resources.properties`.
- **Phone (`app/src/main/java/com/radr/app/i18n/AppLocales.kt`)**: On Android 13+ (API 33+), reads and writes `LocaleManager.applicationLocales`, synchronizing with Android System Settings > App Language (guarded so unchanged values do not trigger recreation loops). On API 25-32, stores the override tag synchronously in `SharedPreferences("radr_locale")`, wraps `Activity`/`Service` base contexts via `createConfigurationContext` (`setLocale` + `setLayoutDirection`), updates `RideNotifications` channels, and recreates `MainActivity`.
- **Watch sync (`core/protocol` + `wear/src/main/java/com/radr/app/i18n/WatchLocales.kt`)**: `SettingsPayload` carries an optional additive `@SerialName("lang") val languageTag: String? = null` field (`null` = follow watch system locale). `SidecarStatePublisher` mirrors `AppLocales.overrideTag` over `/radr/v1/settings`. `WatchPreferencesRepository` persists `language_tag`, and `WatchLocales.applyFromPhone` applies it via `LocaleManager` on Wear OS 4+ (API 33+) or `SharedPreferences("radr_wear_locale")` + context wrapping + `recreateSignal` on Wear OS 3 (API 30-32).
- **Live services**: `NavigationService` collects `AppLocales.overrideTag.drop(1)` (for API 25-32) and overrides `onConfigurationChanged` (for API 33+) to refresh notification channel names, TTS locale, `statusSummary`, and the active ongoing notification. `WatchNavigationService` refreshes its notification channel and ongoing activity status (using `#s#` + `Status.TextPart` so localized text is never misparsed as template syntax).

## String Resources and Reactive Text

Phone base strings are split by domain under `app/src/main/res/values/` and mirrored under `values-de/` and `values-fr/`:

- `strings.xml` - app name (`translatable="false"`), language picker labels, tabs, root dialogs, and `RadrAppViewModel` / `LibraryViewModel` notices
- `strings_navigation.xml` - units, profiles, HUD styles, maneuvers, whole-sentence instructions, voice TTS templates and distance plurals, notifications, rerouter, route planner, incoming shares/GPX, and trip share labels
- `strings_data.xml` - account/auth/Firebase/Google Sign-In messages, geocoding subtitles and place types, nearby places, region catalog/download/storage errors, GPX codec errors, and Play Billing errors
- `strings_explore_ride.xml` - Explore, Ride controls, Battery Saver, Locked ride, and Saved screens
- `strings_settings_studio.xml` - Settings, Account, Offline Maps, Custom Basemaps, Theme Studio, Edit Colors, preview sample labels, and Upgrade dialog

Watch strings live in `wear/src/main/res/values{,-de,-fr}/strings.xml`.

Long-lived state exposed from ViewModels and services uses `UiText` (`app/src/main/java/com/radr/app/i18n/UiText.kt`) or `@StringRes` enum mappers (`ui/i18n/ExploreLabels.kt`, `ui/i18n/SettingsLabels.kt`, `HudFormatters`) so locale changes never leave stale strings in `StateFlow`.

## Formatting, Voice Guidance, Maps, and Search

- **Numbers, dates, and structured displays**: `RadrFormat` (`app/src/main/java/com/radr/app/ui/Formatters.kt`) and `HudFormatters` (`wear/src/main/java/com/radr/app/presentation/HudFormatters.kt`) use locale-aware `NumberFormat`, `DateFormat.getTimeFormat(context)`, and `DateFormat.getBestDateTimePattern`. `SpeedBubble`, `BatterySaverRideView`, and `AmbientManeuver` consume structured `SpeedDisplay` / `DistanceDisplay` parts instead of splitting localized strings on spaces. Android 16+ Live Update status bar chips stay under 7 characters across `en`, `de`, and `fr`.
- **GPX and wire invariants**: Exported GPX XML coordinates/descriptions, Google Maps share URLs, and GPX export filenames stay `Locale.US`; protocol slugs/hex normalization (`SidecarThemes.kt`) and deduplication (`FallbackProviders.kt`) use `Locale.ROOT`.
- **TTS (`VoiceGuidanceController.kt`)**: Calls `tts.setLanguage(locale)` on initialization and `updateLocale(locale)` on locale changes, falling back from regional locale to language-only to `Locale.US`. `VoiceCueFormatter` formats whole-sentence templates and distance `<plurals>` in the active TTS locale so spoken audio and wording match.
- **Map labels and taps (`OfflineMapStyleBuilder.kt`, `MapTap.kt`, `MapLibreHudView.kt`)**: For OpenMapTiles (`openMapTilesLabels`), non-English locales prioritize `name:<lang> -> name_<lang> -> name:latin -> name:en -> name`. For Protomaps (`protomapsLabels`), non-English locales prioritize `name:<lang> -> name -> name:en`. `languageCode` is included in `mapStyleKey` so switching languages rebuilds the map style.
- **Routing, geocoding, and offline search**: `StadiaPeliasGeocoder` sends `lang` on `/v1/search` (proxy and direct debug paths) and `/v1/place`. `StadiaValhallaRoutingProvider` and `ValhallaNativeRoutingProvider` forward `language` and rider `units`. `SqliteGeocoder` and `PmtilesPlaceSearch` format distances in the rider's `UnitSystem`, localize `isGenericName` entries, set `SearchResult.isOffline = true`, and choose `nameEn` vs `name` by language. `SearchText.kt` in `:offline-valhalla` includes diacritic-folded German and French category keywords. `FirebaseAuthRestClient` sends `X-Firebase-Locale` on `accounts:sendOobCode` requests.
- **Trip sharing and dropped-pin round-trip**: `OutgoingShare.destinationIn` and `TripStops.samePlace` recognize English, German, and French prefixes/sentinels (`Ride to ` / `Fahrt nach ` / `Trajet vers `, ` via ` / ` ueber `, and dropped-pin labels). `SharedLocationParser` filters German and French map-app placeholder names.
- **Shared theme previews (`:core:hud`)**: `CachedPicture` reads `LocalLayoutDirection` and `LocalLocaleList`, and `HudPicture` accepts `HudSampleLabels` inside its cache key so previews redraw immediately on locale or unit changes.
- **RTL readiness**: `RadrIcons` enables `autoMirror = true` only on directional UI icons (`Back`, `ChevronRight`, `LogOut`, `Skip`, `Send`, `Directions`) and never on physical turn arrows or map glyphs.

## Non-Translatable Terms

Never translate `Radr`, `Radr Pro`, `PRO`, `Google`, `Google Play`, `Wear OS`, `Firebase`, `Android`, `Bluetooth`, `Chase Radar`, `GPS`, `GPX`, `PMTiles`, `.pmtiles`, `XYZ`, `TileJSON`, `OLED`, `HUD`, `TTS`, `Wi-Fi`, `5G`, `SHA-256`, built-in theme proper names (`Atlas Day`, `Atlas Night`, `Dusk Slate`, `Phosphor`, `Voltage`, `Synthwave`, `Wireframe`, `Pit Lane`, `Lapis`, `Deep Sweep`, `Wet Asphalt`, `Moonless`), or license/attribution identifiers (`OpenFreeMap (c) OpenMapTiles Data from OpenStreetMap`, `OpenStreetMap`, `OpenMapTiles`, `OpenTopoMap`, `Protomaps`, `MapLibre`, `Ferrostar`, `Valhalla`, `Pelias`, `Noto Sans`, `ODbL`, `BSD-2-Clause`, `BSD-3-Clause`, `SIL Open Font License 1.1`, `CC-BY-SA`). Built-in theme inspiration taglines are localized via `SettingsLabels.kt`.

## Adding Wave 2 Languages

Planned Wave 2 languages from the market analysis are Spanish (`es`), Italian (`it`), Dutch (`nl`), Japanese (`ja`), and Korean (`ko`):

1. Add the BCP-47 tag to `localeFilters` in `app/build.gradle.kts` and `wear/build.gradle.kts`, and add entries to `AppLanguage` (`AppLocales.kt`) and `WatchLocales.SUPPORTED_TAGS` (`WatchLocales.kt`).
2. Add matching `values-<lang>/` copies of all 5 `:app` XML files and `:wear`'s `strings.xml`, omitting `translatable="false"` entries.
3. Add trip-share prefixes, dropped-pin sentinels, placeholder names (`TripShare.kt`, `TripStops.kt`, `SharedLocationParser.kt`), and offline category keywords (`SearchText.kt`).
4. For non-Latin scripts (`ja`, `ko`, Indic, Arabic, Cyrillic), add matching SDF glyph PBF ranges under `app/src/main/assets/glyphs/` or configure MapLibre system font rendering before enabling offline map label localization.
5. Extend `TranslationParityTest` and `AppLocalesTest` with the new locale tag and run unit tests and `lint`.

## Testing

- `app/src/test/java/com/radr/app/i18n/TranslationParityTest.kt` verifies 100% key parity, `translatable="false"` exclusion, non-empty values, and identical positional format specifiers across `values/`, `values-de/`, and `values-fr/` for both `:app` and `:wear`.
- `app/src/test/java/com/radr/app/i18n/AppLocalesTest.kt` exercises `AppLanguage`, `RadrFormat`, `VoiceCueFormatter`, `NavNotificationFormatter` (including `< 7` char Live Update chips across `en`/`de`/`fr`), `OfflineMapStyleBuilder`, `MapTap`, `RegionCatalogModels`, `SqliteGeocoder`, `TripShare`, `SharedLocationParser`, `StadiaPeliasGeocoder`, `FirebaseAuthRestClient`, and `TripStops`.
- `wear/src/test/java/com/radr/app/i18n/WatchLocalesTest.kt` covers `WatchLocales`, `HudFormatters`, `WatchScreenMode`, `ThemeButton`, and `WatchNavigationService` status specs on pure JVM.
- `offline-valhalla/src/test/java/com/radr/offline/valhalla/search/SearchTextTest.kt` verifies diacritic-folded German and French category keywords.
