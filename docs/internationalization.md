# Multilingual Support (i18n)

RideHud supports runtime multilingual UI, voice guidance, notifications, map label preferences, routing/geocoding language hints, and paired Wear OS watch language sync across `:core:protocol`, `:core:hud`, `:app`, and `:wear`.

## Supported Languages

RideHud ships 10 languages on both phone and watch.

- English (`en`, base default under `values/`, `unqualifiedResLocale=en`, standardized to US English)
- German (`de`, `values-de/`, covering Germany, Austria, and Switzerland)
- French (`fr`, `values-fr/`, covering France, Belgium, Switzerland, and Canada)
- Spanish (`es`, `values-es/`)
- Italian (`it`, `values-it/`)
- Dutch (`nl`, `values-nl/`)
- Japanese (`ja`, `values-ja/`)
- Korean (`ko`, `values-ko/`)
- Tamil (`ta`, `values-ta/`)
- Hindi (`hi`, `values-hi/`)

The map uses three local font sources. Label translations depend on the names available in each tile.

- **Latin scripts (`en`, `de`, `fr`, `es`, `it`, `nl`)**: covered by the bundled Noto Sans SDF glyph ranges (`0-255`, `256-511`, `8192-8447`) in `app/src/main/assets/glyphs/`.
- **Indic scripts (`hi`, `ta`)**: `OfflineMapStyleBuilder` emits a root [`font-faces`](https://maplibre.org/maplibre-style-spec/font-faces/) map pointing `NotoSansRegular` and `NotoSansMedium` to bundled hinted TrueType fonts in `app/src/main/assets/fonts/` (`NotoSansDevanagari-*.ttf` for `U+0900-097F`, `U+A8E0-A8FF` and `NotoSansTamil-*.ttf` for `U+0B80-0BFF`), so MapLibre Native 13.8.0 shapes Devanagari and Tamil vowel signs and conjuncts offline via HarfBuzz.
- **CJK and Hangul (`ja`, `ko`)**: `MapLibreHudView` explicitly enables `localIdeographFontFamilyEnabled(true).localIdeographFontFamily("sans-serif")` so Japanese and Korean map labels render from Android system fonts without bundling large CJK glyph packs.

## Per-App Language Switching Architecture

RideHud keeps `ComponentActivity` and native platform themes on both phone and watch without adding `androidx.appcompat`.

- Both `app/build.gradle.kts` and `wear/build.gradle.kts` set `generateLocaleConfig = true` and restrict `localeFilters` to the ten supported tags. The base language is `unqualifiedResLocale=en` in `src/main/res/resources.properties`. Both app bundles disable language splits with `bundle.language.enableSplit = false` so the phone picker and watch sync can switch languages offline.
- **Phone (`app/src/main/java/net/techbuz/ridehud/i18n/AppLocales.kt`)**: On Android 13+ (API 33+), reads and writes `LocaleManager.applicationLocales`, synchronizing with Android System Settings > App Language (guarded so unchanged values do not trigger recreation loops). On API 25-32, stores the override tag synchronously in `SharedPreferences("ridehud_locale")`, wraps `Activity`/`Service` base contexts via `createConfigurationContext` (`setLocale` + `setLayoutDirection`), updates `RideNotifications` channels, and recreates `MainActivity`. On upgrade to API 33+, a saved override moves to Android once if the platform has no selection. An existing platform selection takes precedence. The Settings language picker scrolls vertically to fit System default and all 10 languages on compact screens. Settings rows wrap their titles and subtitles without a line limit.
- **Watch sync (`core/protocol` + `wear/src/main/java/net/techbuz/ridehud/i18n/WatchLocales.kt`)**: `SettingsPayload` carries an optional additive `@SerialName("lang") val languageTag: String? = null` field (`null` = follow watch system locale). `SidecarStatePublisher` mirrors `AppLocales.overrideTag` over `/ridehud/v1/settings`. `WatchPreferencesRepository` persists `language_tag`, and `WatchLocales.applyFromPhone` applies it via `LocaleManager` on Wear OS 4+ (API 33+) or `SharedPreferences("ridehud_wear_locale")` + context wrapping + `recreateSignal` on Wear OS 3 (API 30-32).
- **Live services**: `NavigationService` collects `AppLocales.overrideTag.drop(1)` (for API 25-32) and overrides `onConfigurationChanged` (for API 33+) to refresh notification channel names, TTS locale, `statusSummary`, and the active ongoing notification. A dismissed notification stays hidden until the next stage. The current maneuver and distance are resolved again even before the next GPS update. `WatchNavigationService` refreshes its notification channel and ongoing activity status (using `#s#` + `Status.TextPart` so localized text is never misparsed as template syntax).

On API 32 and below, both devices use the current system configuration when an override is cleared. A service created in another language cannot override that choice. The phone uses the first supported language and script in system preference order, falling back to US English for voice and text. Map labels, search and provider requests keep the explicit app language or the first system language, even if RideHud has no translation. Default distance units follow the device region independently of the app language. An explicit unit setting always wins.

## String Resources and Reactive Text

Phone base strings are split by domain under `app/src/main/res/values/` and mirrored under `values-de/`, `values-fr/`, `values-es/`, `values-it/`, `values-nl/`, `values-ja/`, `values-ko/`, `values-ta/`, and `values-hi/`:

- `strings.xml` - app name (`translatable="false"`), language picker labels, tabs, root dialogs, and `RideHudAppViewModel` / `LibraryViewModel` notices
- `strings_navigation.xml` - units, profiles, HUD styles, maneuvers, whole-sentence instructions, voice TTS templates and distance plurals, notifications, rerouter, route planner, incoming shares/GPX, and trip share labels
- `strings_data.xml` - account/auth/Firebase/Google Sign-In messages, geocoding subtitles and place types, nearby places, region catalog/download/storage errors, GPX codec errors, and Play Billing errors
- `strings_explore_ride.xml` - Explore, Ride controls, Battery Saver, Locked ride, and Saved screens
- `strings_settings_studio.xml` - Settings, Account, Offline Maps, Custom Basemaps, Theme Studio, Edit Colors, preview sample labels, and Upgrade dialog
- `strings_trips.xml` - trip templates, reversing a trip, the monthly recap, the ride journal, packing lists, and the support popup they share
- `strings_group.xml` - group rides, hidden behind a build switch

Watch strings live in `wear/src/main/res/values{,-de,-fr,-es,-it,-nl,-ja,-ko,-ta,-hi}/strings.xml`.

Japanese and Korean use only `other` for plurals. Spanish, French and Italian use `one`, `many` and `other`. The remaining languages use `one` and `other`. Keep the count placeholder in every form because some languages use `one` for multiple values, including 0 and 1 in Hindi.

Long-lived state exposed from ViewModels and services uses `UiText` (`app/src/main/java/net/techbuz/ridehud/i18n/UiText.kt`) or `@StringRes` enum mappers (`ui/i18n/ExploreLabels.kt`, `ui/i18n/SettingsLabels.kt`, `HudFormatters`) so locale changes never leave stale strings in `StateFlow`.

## Formatting, Voice Guidance, Maps, and Search

- **Numbers, dates, and structured displays**: `RideHudFormat` (`app/src/main/java/net/techbuz/ridehud/ui/Formatters.kt`) and `HudFormatters` (`wear/src/main/java/net/techbuz/ridehud/presentation/HudFormatters.kt`) use locale-aware `NumberFormat`, `DateFormat.getTimeFormat(context)`, and `DateFormat.getBestDateTimePattern`. `SpeedBubble`, `BatterySaverRideView`, and `AmbientManeuver` consume structured `SpeedDisplay` / `DistanceDisplay` parts instead of splitting localized strings on spaces. Android 16+ Live Update status bar chips stay under 7 characters across all 10 languages.
- **GPX and wire invariants**: Exported GPX XML coordinates/descriptions, Google Maps share URLs, and GPX export filenames stay `Locale.US`; protocol slugs/hex normalization (`SidecarThemes.kt`) and deduplication (`FallbackProviders.kt`) use `Locale.ROOT`.
- **TTS (`VoiceGuidanceController.kt`)**: Calls `tts.setLanguage(locale)` on initialization and `updateLocale(locale)` on locale changes, falling back from regional locale to language-only to `Locale.US`. `VoiceCueFormatter` formats whole-sentence templates and distance `<plurals>` in the active TTS locale so spoken audio and wording match.
- **Map labels and taps (`OfflineMapStyleBuilder.kt`, `MapTap.kt`, `MapLibreHudView.kt`)**: Labels and taps skip empty name values. For OpenMapTiles (`openMapTilesLabels`), non-English locales prioritize `name:<lang> -> name_<lang> -> name:latin -> name:en -> name`. For Protomaps (`protomapsLabels`), non-English locales prioritize `name:<lang> -> name -> name:en`. `languageCode` is included in `mapStyleKey` so switching languages rebuilds the map style. Bundled `font-faces` TTFs handle Devanagari and Tamil HarfBuzz shaping offline, and `localIdeographFontFamily("sans-serif")` handles CJK and Hangul from system fonts.
- **Routing, geocoding, and offline search**: `StadiaPeliasGeocoder` sends `lang` on `/v1/search` (proxy and direct debug paths) and `/v1/place`. `StadiaValhallaRoutingProvider` and `ValhallaNativeRoutingProvider` forward `language` and rider `units`. `SqliteGeocoder` and `PmtilesPlaceSearch` format distances in the rider's `UnitSystem`, localize `isGenericName` entries, set `SearchResult.isOffline = true`, and choose `nameEn` vs `name` by language. `SearchText.kt` in `:offline-valhalla` includes diacritic-folded `de`, `fr`, `es`, `it`, `nl` keywords plus native-script `ja`, `ko`, `ta`, and `hi` category keywords. `FirebaseAuthRestClient` sends `X-Firebase-Locale` on `accounts:sendOobCode` requests.
- **Trip sharing and dropped-pin round-trip**: `OutgoingShare.destinationIn` and `TripStops.samePlace` support both prefix-based titles (`en`, `de`, `fr`, `es`, `it`, `nl`) and suffix-based SOV titles with parenthesized via clauses (`ja`, `ko`, `ta`, `hi`), plus all 10 dropped-pin sentinels. `SharedLocationParser` filters localized map-app placeholder names across all 10 languages.
- **Shared theme previews (`:core:hud`)**: `CachedPicture` reads `LocalLayoutDirection` and `LocalLocaleList`, and `HudPicture` accepts `HudSampleLabels` inside its cache key so previews redraw immediately on locale or unit changes.
- **RTL readiness**: `RideHudIcons` enables `autoMirror = true` only on directional UI icons (`Back`, `ChevronRight`, `LogOut`, `Skip`, `Send`, `Directions`) and never on physical turn arrows or map glyphs.

## Layout Rules for Long Labels

A label can be twice as long in Tamil or German as in English. Every language uses the same rules, so a screen changes its arrangement but never cuts, squeezes or breaks a label.

- **Buttons and choices (`ui/components/FitRow.kt`)**: `FitRow` places its items side by side at equal width while every label fits on one line. Otherwise it stacks them at full width, with the main action on top. Items are at least 48 dp high. `ChoiceGroup` uses the same rule for a choice out of a few and replaces Material's segmented buttons, which cut long labels. `TileGrid` picks one to three columns by the longest word. Chips, and buttons in a dialog's button area, wrap with `FlowRow`. Only rows that can grow without limit, such as saved lists and place categories, scroll sideways.
- **Lists and settings (`ui/components/M3Blocks.kt`)**: titles and subtitles have no line limit. A control moves below the text when it would leave the text too little room. The text of a dialog scrolls (`DialogText`).
- **Text read at a glance (`GlanceText` on both devices)**: distances, speeds and watch faces have a fixed space, so their text shrinks to fit. `WholeWordSize` in `:core:hud` skips sizes that break a word, which Compose's own auto-size does not. It stops at half the size, so shorten a watch text that gets smaller than 9.5 dp. Do not use it for labels in lists or on phone buttons: those wrap.
- **Typography (`ui/theme/Type.kt`, `wear/.../theme/Type.kt`)**: Tamil, Hindi, Japanese and Korean have no extra letter spacing. Tamil and Hindi have taller lines for their vowel signs.
- **Short phones**: fixed parts must leave room for the part that scrolls. In Theme Studio the picture scrolls with the themes when the screen is short or the text is large.
- **Map search bar**: the text is only "Search places", so it takes one line at normal text size and hides little of the map. Large text may take two.
- **Watch ride screen**: STOP always stays on the turn-only face. A status such as "Rerouting" takes the place of the speed and arrival line, and with large text also of the road name. The arrow gives up height first. Arrival times leave out AM and PM.
- **New screens**: use `heightIn(min = ...)` instead of a fixed height around text, avoid `maxLines` on translated text, and add the screen to `ScreenCatalog.kt` or `WatchScreens.kt`.

## Non-Translatable Terms

Never translate `RideHud`, `RideHud Pro`, `PRO`, `Google`, `Google Play`, `Wear OS`, `Firebase`, `Android`, `Bluetooth`, `Chase Radar`, `GPS`, `GPX`, `PMTiles`, `.pmtiles`, `XYZ`, `TileJSON`, `OLED`, `HUD`, `TTS`, `Wi-Fi`, `5G`, `SHA-256`, built-in theme proper names (`Atlas Day`, `Atlas Night`, `Dusk Slate`, `Phosphor`, `Voltage`, `Synthwave`, `Wireframe`, `Pit Lane`, `Lapis`, `Deep Sweep`, `Wet Asphalt`, `Moonless`), or license/attribution identifiers (`OpenFreeMap (c) OpenMapTiles Data from OpenStreetMap`, `OpenStreetMap`, `OpenMapTiles`, `OpenTopoMap`, `Protomaps`, `MapLibre`, `Ferrostar`, `Valhalla`, `Pelias`, `Noto Sans`, `ODbL`, `BSD-2-Clause`, `BSD-3-Clause`, `SIL Open Font License 1.1`, `CC-BY-SA`). Built-in theme inspiration taglines are localized via `SettingsLabels.kt`.

## Adding Future Languages (Wave 3 and RTL)

To add another language (for example Portuguese `pt`, additional Indic scripts, or RTL locales such as Arabic `ar`):

1. Add the BCP-47 tag to `localeFilters` in `app/build.gradle.kts` and `wear/build.gradle.kts`, and add entries to `AppLanguage` (`AppLocales.kt`) and `WatchLocales.SUPPORTED_TAGS` (`WatchLocales.kt`).
2. Add matching `values-<lang>/` copies of all `:app` `strings*.xml` files and `:wear`'s `strings.xml`, omitting `translatable="false"` entries and matching CLDR plural quantities.
3. Add trip-share patterns, dropped-pin sentinels, placeholder names (`TripShare.kt`, `TripStops.kt`, `SharedLocationParser.kt`), and offline category keywords (`SearchText.kt`).
4. For additional complex scripts, bundle SIL OFL TrueType fonts under `app/src/main/assets/fonts/` and add `font-faces` entries with matching `unicode-range` blocks in `OfflineMapStyleBuilder.kt`.
5. For RTL locales, test full layout mirroring (`RideHudIcons` already restricts `autoMirror = true` to directional UI icons and keeps turn arrows unmirrored).
6. Extend `TranslationParityTest`, `AppLocalesTest`, `WatchLocalesTest`, and `SearchTextTest`, add the tag to `WatchTextFitTest` and `WatchTextFitDeviceTest`, then run unit tests and `lint`. `TextFitTest` fails for every label that does not fit.

## Testing

Gradle caches the API 32 and 36 Robolectric runtimes via `gradle/robolectric.gradle.kts` so tests run offline. `LocaleLifecycleTest` and `WatchLocaleLifecycleTest` exercise system language changes with a running process. The phone tests also cover preference migration, speech fallback and default units.

- `app/src/test/java/net/techbuz/ridehud/i18n/TranslationParityTest.kt` verifies 100% key parity, `translatable="false"` exclusion, non-empty values, CLDR plural quantities (including `many` for `es`/`fr`/`it` and only `other` for `ja`/`ko`), and identical positional format specifiers across all 10 locales for both `:app` and `:wear`.
- `app/src/test/java/net/techbuz/ridehud/i18n/AppLocalesTest.kt` exercises `AppLanguage`, `RideHudFormat`, `VoiceCueFormatter`, `NavNotificationFormatter` (including `< 7` char Live Update chips across all 10 languages), `OfflineMapStyleBuilder`, `MapTap`, `RegionCatalogModels`, `SqliteGeocoder`, `TripShare` (localized messages with named and unnamed destinations and parenthesized stop names), `SharedLocationParser`, `StadiaPeliasGeocoder`, `FirebaseAuthRestClient`, and `TripStops`.
- `app/src/test/java/net/techbuz/ridehud/map/OfflineMapStyleBuilderTest.kt` checks bundled glyph PBF ranges and `font-faces` Devanagari/Tamil TrueType assets.
- `wear/src/test/java/net/techbuz/ridehud/i18n/WatchLocalesTest.kt` covers `WatchLocales` (all 10 tags), `HudFormatters`, `WatchScreenMode`, `ThemeButton`, and `WatchNavigationService` status specs on pure JVM.
- `offline-valhalla/src/test/java/net/techbuz/ridehud/offline/valhalla/search/SearchTextTest.kt` verifies diacritic-folded Latin (`de`, `fr`, `es`, `it`, `nl`) and native-script (`ja`, `ko`, `ta`, `hi`) category keywords.

### Text fit

`TextFitTest` (`:app`) and `WatchTextFitTest` (`:wear`) draw the screens of `ScreenCatalog.kt` and `WatchScreens.kt` in all 10 languages, at normal and large text size. The phone is 360 dp wide, once tall enough for every row and once 560 dp high. Watch faces are drawn on a 192 dp round watch, and watch lists on a taller one. They fail when a text is cut, cropped, split inside a word or pushed off the screen, or when a scrolling part has no room. On a watch face they also fail when a text reaches past the round edge, is too small, or is under the clock. Both run with the unit tests.

`TextFitDeviceTest` and `WatchTextFitDeviceTest` repeat the check with the fonts and dialog sizes of a real device, without the watch lists, so run them before a release and after changing a dialog. They have found squeezed dialog buttons that the unit tests missed. For example, on an emulator with the app and test APKs installed:

```bash
adb shell settings put system font_scale 1.3
adb shell am instrument -w -e pictures true -e class 'net.techbuz.ridehud.layout.TextFitDeviceTest#everyLabelIsReadable[ta]' net.techbuz.ridehud.test/androidx.test.runner.AndroidJUnitRunner
```

With `pictures true` they also save a picture of each screen under the app's external files, in `layouts/<language>/`.
