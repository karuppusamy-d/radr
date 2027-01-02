# Mobile UX Revamp, Custom Basemaps, Auth & Watch Preferences

This document captures the implemented mobile app revamp, independent phone/watch theming, custom basemaps, Firebase Email/Password + Guest authentication, categorized saved places, and bidirectional Wear OS preferences + free-roam minimap.

## 1. Navigation & Explore Revamp

- **3-Tab Bottom Navigation (`RideHudApp.kt`)**: Streamlined from four tabs to **Explore**, **Saved**, and **Settings**. Offline Maps and Theme Studio now live under Settings.
- **Center on Current Location at Load (`RideHudAppViewModel.kt`, `MapLibreHudView.kt`)**: Once location permission is granted, `RideHudAppViewModel.currentFix` emits `FusedLocationProviderAdapter.lastKnownLocation()` immediately before streaming live updates so the map centers on the rider right away.
- **Google Maps Pan & Recenter Behavior (`MapLibreHudView.kt`, `ExploreScreen.kt`)**: User drag gestures (`REASON_API_GESTURE`) pause auto-follow during active navigation (`followRider = false`) and reveal a floating **Recenter** pill above the telemetry sheet. The camera stays where the rider panned until **Recenter** is tapped.
- **Map-Aware Status Bar Contrast (`SystemBarPolarity.kt`, `MainActivity.kt`, `RideHudApp.kt`)**: On Explore, status-bar icon polarity automatically follows the active phone map brightness (for example, dark status-bar icons over `Atlas Day`, `Day Contrast`, or curated light tile servers even when the app chrome is in Dark mode), while non-Explore screens, the inline search overlay, and the bottom navigation bar follow the app theme.
- **Auto / Light / Dark App Theme & Softer Light Palette (`RideHudAppTheme.kt`, `RideHudPreferencesRepository.kt`, `SettingsScreens.kt`)**: Added `AppThemeMode` (`AUTO`, `LIGHT`, `DARK`) so the app can follow Android's system Dark/Light mode and automatically sync `Atlas Day` / `Atlas Night`, alongside a calmer, lower-chroma Light mode palette.
- **Protomaps v4 Waterway Rendering Fix (`OfflineMapStyleBuilder.kt`, `RideHudMapLayers.kt`, `MapTokenPaint.kt`)**: Filtered `earth`, `landuse`, and `water` fill layers to `Polygon` geometries and added a `water-lines` line layer for `LineString` rivers, streams, and canals so linear waterways in regional `.pmtiles` archives never close into filled water wedges over land.
- **Map layers (`MapLayersSheet.kt`)**: One **Map layers** button, a compass that shows when the map is turned, and a **Locate Me** button replace the previous 4-FAB stack. See [map-controls-revamp.md](map-controls-revamp.md#map-buttons-and-layers).
- **Inline Full-Screen Search (`ExploreSheets.kt`)**: Tapping the Explore search pill expands `InlineSearchOverlay` directly from the search bar with autofocus, Clear button, one-tap **Home** and **Work** shortcuts, search results, and saved places. During active navigation at 8 km/h or more, tapping Search shows the "Locked while riding" card with an "I'm a passenger" unlock button instead of opening search; outside navigation, search stays unlocked at any speed.
- **Guided Offline Map Download (`MapDownloadPromptCard.kt`, `OfflineMapsScreen.kt`)**: Offline Maps is hosted under `Settings -> Offline Maps`. Where no downloaded region covers the rider, Explore offers the map for that place, with **Not now** and **Don't remind me**. See [region-catalog-downloader.md](region-catalog-downloader.md#download-prompt-on-the-map).
- **Developer Options Replay Gate (`SettingsScreens.kt`, `ExploreScreen.kt`)**: The **Replay** button in the route summary (`TripSummary`) is hidden by default and only shown when `Settings -> Developer Options -> Enable Route Replay` is toggled on.

## 2. Independent Phone & Watch Themes and Studio Honor Gate

- **Separate Phone & Watch Themes (`SidecarThemes.kt`, `ThemeStudioRepository.kt`, `StudioScreen.kt`)**: `ThemeStudioState` persists independent selections for `ThemeTarget.PHONE` (defaulting to beginner-friendly `ATLAS_NIGHT` / `ATLAS_DAY` and auto-syncing with app Dark/Light mode while on Atlas) and `ThemeTarget.WATCH` (defaulting to OLED `PHOSPHOR`). `StudioScreen` provides a **Phone Map | Watch HUD** segmented toggle and a **Use on phone and watch** action.
- **Cashew-Style Soft Paywall (`StudioScreen.kt`, `RideHudApp.kt`, `RideHudPreferencesRepository.kt`)**: Tapping Edit colours in Theme Studio on the Free tier presents `StudioUpgradeDialog` inviting the rider to upgrade to RideHud Pro alongside an explicit **Continue without upgrading** button that sets `studioHonorUnlocked` and opens the editor immediately.

## 3. Custom Basemaps (`CustomBasemapsScreen.kt`, `OfflineMapStyleBuilder.kt`, `MapStyleRuntime.kt`)

- Supports three basemap modes via `CustomBasemapConfig`: **Automatic** (`AUTOMATIC`, every downloaded region together with OpenFreeMap everywhere else; see [map-stack.md](map-stack.md#regions-and-the-online-map-together)), **Custom `.pmtiles`** (`CUSTOM_PMTILES` via local file import or remote URL), and **Custom Tile Server** (`TILE_SERVER` supporting MapLibre Style JSON URLs, vector `{z}/{x}/{y}` tile templates, and XYZ raster tiles).
- Ships curated presets (`OpenFreeMap Liberty`, `OpenStreetMap Standard`, `OpenTopoMap`) alongside custom URL and attribution inputs.
- For external Style JSON URLs, `MapLibreHudView` loads via `Style.Builder().fromUri(...)` and attaches RideHud's GeoJSON route, saved pin, destination, and rider layers via `MapStyleRuntime.ensureExternalOverlayLayers(...)`.
- Online tile servers require network connectivity and do not feed `PmtilesCorridorExtractor` (the watch Chase Radar uses an installed local pack or falls back to the route ribbon), and raster tile servers disable per-layer Theme Studio recoloring.

## 4. Firebase Email/Password & Google Sign-In + Guest Mode (`FirebaseAuthRestClient.kt`, `GoogleSignInHelper.kt`, `AuthActionLinkParser.kt`, `AccountRepository.kt`, `AccountScreen.kt`)

- Uses a pure OkHttp client against the Firebase Identity Toolkit REST API (`accounts:signInWithPassword`, `accounts:signUp`, `accounts:signInWithIdp`, `accounts:lookup`, `accounts:update`, `accounts:sendOobCode`, `accounts:resetPassword`) keyed by `BuildConfig.FIREBASE_WEB_API_KEY`, paired with AndroidX Credential Manager (`GetSignInWithGoogleOption`) using `BuildConfig.FIREBASE_GOOGLE_WEB_CLIENT_ID` and a SHA-256 bound nonce. Both `foss` and `play` flavors work without `google-services.json` (see [firebase-setup.md](firebase-setup.md)).
- Email/password sign-up enforces email verification (`VERIFY_EMAIL` + `accounts:lookup` check) before activating a session, and password resets run end-to-end inside the app via deep-link capture (`https://<RIDEHUD_FIREBASE_AUTH_DOMAIN>/__/auth/action` and `ridehud://auth/action`) or pasted reset links/codes (`accounts:resetPassword`).
- Fresh installs present `AuthGateScreen` once after the Rider Safety Notice with **Continue with Google**, an animated **Sign In / Create Account** email form with leading icons, password confirmation, eye visibility toggle, in-app **Verify your email** and **Reset your password** cards, and one-tap **Skip for now** / **Continue as Guest** actions. All offline maps, routing, saved places, and Watch Sidecar features work in Guest mode without an account.

## 5. Categorized Saved Places & Home/Work Pins (`SavedPinsStore.kt`, `SavedScreen.kt`, `ExploreSheets.kt`)

- `SavedPinsStore` persists places with a `listId` and `role` (`NONE`, `HOME`, `WORK`) alongside built-in lists (`Favorites`, `Weekend Rides`, `Pit Stops`) and user-created custom lists. Deleting a custom list moves its places back to `Favorites`.
- `SavedScreen` focuses on two tabs (**Places** and **Ride Log**), featuring pinned **Home** & **Work** shortcut cards, list filter chips, list creation/deletion, and a per-place management dialog. Saving a destination from Explore opens `SavePlaceDialog` to pick a list or pin directly as Home or Work.

## 6. Bidirectional Watch Preferences & Free-Roam Minimap (`WatchHudApp.kt`, `WatchSidecarRuntime.kt`, `NavigationService.kt`, `SidecarStatePublisher.kt`)

- Added a Wear Compose M3 `WatchPreferencesScreen` accessible from both `IdleHud` (**PREFS**) and `HudControlsScreen` (**Preferences**) to control **Free-roam map**, **Watch theme**, **HUD style**, **Wrist haptics**, **Units**, **Mirror hazards**, and **Screen on rides** ([watch-ride-screen.md](watch-ride-screen.md)).
- Watch edits apply optimistically, persist locally via `WatchPreferencesRepository`, and send `CommandType.SET_PREFS` over `/ridehud/v1/cmd`. The phone handles commands both during active sessions (`NavigationSessionCoordinator`) and while idle (`SidecarStatePublisher`), persisting changes to `RideHudPreferencesRepository` and echoing them via `/ridehud/v1/settings`.
- Enabling **Free-roam map** from either device starts `NavigationService` in `SessionState.FREE_ROAM` when idle, streaming 1 Hz pose + speed ticks and 250 m corridors to the watch radar without a route or turn haptics.
