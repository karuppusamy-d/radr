# Battery Saver Ride View

Battery Saver Ride View is an ordinary full-screen ride view on a pure `#000000` background with thin dim grey roads, the active route, rider position, next turn arrow, distance, speed, remaining distance, and arrival time. It removes filled cards, 3D buildings, labels, water fills, and POI layers while riding, lowers window brightness between maneuvers, and restores system brightness before each turn.

## Layouts

All three layouts are selectable in `Settings > Navigation & Rider > Screen During Rides` and in the one-time first-ride setup popup:

- **Wireframe Map (default):** Full-width `#000000` wireframe MapLibre style with thin grey roads, route line, rider marker, borderless top maneuver header, borderless bottom telemetry, and OpenStreetMap attribution.
- **Turn-Only Minimal:** Pure `#000000` surface with no map drawn, an oversized maneuver glyph, large tabular distance, maneuver label, road name, and bottom telemetry.
- **Corridor Strip:** Split top cockpit header (next turn on the left, oversized speed on the right) over a centered wireframe corridor framed by pure `#000000` side masks, with remaining distance, ETA, and OpenStreetMap attribution at the bottom.

When a custom raster tile server or external MapLibre Style JSON basemap is active, Wireframe Map and Corridor Strip render a pure `#000000` route-only vector canvas instead of showing raster imagery.

## Entry, Auto-Dim, Brightening, and Wake

- **Manual trigger:** A `Dim view` tonal pill sits in the bottom-right slot above `ActiveNavSheet` on the active ride screen (and a compact `Dim` button sits beside `Unlock` on `LockedRideScreen`). It stays available even when automatic dimming is set to `Off`.
- **Auto-dim delay:** Configurable as `Off` (default), `15 s`, `30 s`, or `60 s`. Any touch resets the idle countdown. Auto-dim pauses while search, map options, dialogs, or other tabs are open.
- **First-ride setup popup:** Shown once on the first ride while unlocked and stationary (`BatterySaverPromptDialog`), displaying miniature visual previews of all three layouts and delay options (`15 s`, `30 s`, `60 s`) with a "Best on OLED screens" note. Choosing `Turn on` or `Not now` (or changing the delay in Settings) marks the prompt complete so it never repeats.
- **Pre-turn brightening:** `BatterySaverPolicy` raises the view to high-contrast colors on `#000000` and restores system/adaptive brightness (`BRIGHTNESS_OVERRIDE_NONE`) before turns using speed-scaled lead distance (180-450 m for motorcycle, 100-220 m for bicycle, 200 m for arrival) with 50 m hysteresis on the same maneuver. Rerouting (`OFF_ROUTE` / `REROUTING`) brightens in Neon Red/Orange (`#FF6B4A`), and `GPS_UNAVAILABLE` brightens in warm amber (`#FFB77C`).
- **Tap to return:** Tapping anywhere (or pressing Back) exits Battery Saver and returns to the normal ride view (or `LockedRideScreen` when locked).
- **Hidden system bars:** The status bar and the navigation pill are hidden while the dim view is showing, also above the lock screen, and return with the normal ride view. A swipe from the top or bottom edge shows them for a moment without leaving the dim view. The layouts keep the bars' space, so the turn header stays clear of the camera and nothing jumps. Banners from other apps still appear, because Radr does not ask for Do Not Disturb access. The first time any app on the phone hides the navigation bar, Android shows its own "Viewing full screen" panel, which covers the turn header until the rider taps Got it.
- **OLED burn-in shift:** HUD text and glyphs shift smoothly every 60 seconds through a 9-point loop within `+/- 6 dp`.

## Lock Screen Privacy

Above the lock screen (`LockedRideScreen`), Battery Saver follows the same privacy rules as the locked ride view: destination names are stripped via `RadrFormat.publicRoadName`, saved pins and search stay hidden, and the first-ride setup dialog never opens above the keyguard. Tapping anywhere wakes `LockedRideScreen`; the outlined `Unlock` button requests the phone keyguard unlock. Above the lock screen, `FLAG_KEEP_SCREEN_ON` stays off so the phone's normal timeout still applies in a pocket.

## Files

- Settings and DataStore: `app/src/main/java/com/radr/app/data/settings/BatterySaverSettings.kt`, `app/src/main/java/com/radr/app/data/settings/RadrPreferencesRepository.kt`
- Policy and UI: `app/src/main/java/com/radr/app/ui/ride/BatterySaverPolicy.kt`, `app/src/main/java/com/radr/app/ui/ride/BatterySaverRideView.kt`, `app/src/main/java/com/radr/app/ui/ride/ImmersiveBars.kt`
- Integration: `app/src/main/java/com/radr/app/MainActivity.kt`, `app/src/main/java/com/radr/app/ui/RadrApp.kt`, `app/src/main/java/com/radr/app/ui/RadrAppViewModel.kt`, `app/src/main/java/com/radr/app/ui/explore/ExploreScreen.kt`, `app/src/main/java/com/radr/app/ui/ride/LockedRideScreen.kt`, `app/src/main/java/com/radr/app/ui/settings/SettingsScreens.kt`
- Mockup: `docs/design/battery-saver-ride-view.html`
- Tests: `app/src/test/java/com/radr/app/ui/ride/BatterySaverPolicyTest.kt`, `app/src/test/java/com/radr/app/ui/ride/ImmersiveBarsTest.kt`
