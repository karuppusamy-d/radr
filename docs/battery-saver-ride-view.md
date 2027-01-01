# Battery Saver Ride View

Battery Saver Ride View is an ordinary full-screen ride view on a pure `#000000` background with thin dim grey roads, the active route, rider position, next turn arrow, distance, speed, remaining distance, and arrival time. It removes filled cards, 3D buildings, labels, water fills, and POI layers while riding, lowers window brightness between maneuvers, and restores system brightness before each turn.

## Layouts

All three layouts are selectable in `Settings > Navigation & Rider > Screen During Rides` and in the one-time first-ride setup popup:

- **Wireframe Map (default):** Full-width `#000000` wireframe MapLibre style with thin grey roads, route line, rider marker, borderless top maneuver header, borderless bottom telemetry, and OpenStreetMap attribution.
- **Turn-Only Minimal:** Pure `#000000` surface with no map drawn, an oversized maneuver glyph, large tabular distance, maneuver label, road name, and bottom telemetry.
- **Corridor Strip:** Split top cockpit header (next turn on the left, oversized speed on the right) over a centered wireframe corridor framed by pure `#000000` side masks, with remaining distance, ETA, and OpenStreetMap attribution at the bottom.

When a custom raster tile server or external MapLibre Style JSON basemap is active, Wireframe Map and Corridor Strip render a pure `#000000` route-only vector canvas instead of showing raster imagery.

## Entry, Auto-Dim, Brightening, and Wake

- **Manual trigger:** `Dim view` is in the ride options behind the arrow on the ride bar (`RideBar`), and a compact `Dim` button sits beside `Unlock` on `LockedRideScreen`. It stays available even when automatic dimming is set to `Off`.
- **Auto-dim delay:** Configurable as `Off` (default), `15 s`, `30 s`, or `60 s`. Any touch resets the idle countdown. Auto-dim pauses while search, sheets, dialogs, or other tabs are open.
- **First-ride setup popup:** Shown once on the first ride while unlocked and stationary (`BatterySaverPromptDialog`), displaying miniature visual previews of all three layouts and delay options (`15 s`, `30 s`, `60 s`) with a "Best on OLED screens" note. Choosing `Turn on` or `Not now` (or changing the delay in Settings) marks the prompt complete so it never repeats.
- **Brightness between turns:** `DimViewBrightness` follows the phone's light sensor: about 8% at night (as before), 38% at 1,000 lux and 65% at 5,000 lux. In direct sun (10,000 lux and up) it hands over to the phone's own brightness, which can use its extra sunlight boost. It brightens within about a second and dims over several, so tree shade and street lamps do not make it flicker. With adaptive brightness off, it never goes above the brightness set by hand. A phone without a light sensor stays at 8%.
- **Pre-turn brightening:** `BatterySaverPolicy` raises the view to high-contrast colors on `#000000` and restores system/adaptive brightness (`BRIGHTNESS_OVERRIDE_NONE`) before turns using speed-scaled lead distance (180-450 m for motorcycle, 100-220 m for bicycle, 200 m for arrival) with 50 m hysteresis on the same maneuver. Rerouting (`OFF_ROUTE` / `REROUTING`) brightens in Neon Red/Orange (`#FF6B4A`), and `GPS_UNAVAILABLE` brightens in warm amber (`#FFB77C`).
- **Tap to return:** Tapping anywhere (or pressing Back) exits Battery Saver and returns to the normal ride view (or `LockedRideScreen` when locked).
- **Hidden system bars:** The status bar and the navigation pill are hidden while the dim view is showing, also above the lock screen, and return with the normal ride view. A swipe from the top or bottom edge shows them for a moment without leaving the dim view. The layouts keep the bars' space, so the turn header stays clear of the camera and nothing jumps. Banners from other apps still appear, because RideHud does not ask for Do Not Disturb access. The first time any app on the phone hides the navigation bar, Android shows its own "Viewing full screen" panel, which covers the turn header until the rider taps Got it.
- **Map movement between turns:** `Settings > Navigation & Rider > Screen During Rides > Map movement between turns` sets how often the dim map redraws: `Smooth`, `10 a second` (default) or `Once a second`. Fewer redraws save drawing work and let phones with an adaptive screen slow it down; Android decides the real refresh rate. Near a turn, off route and without GPS the map always glides. Measured on the emulator: 60 redraws a second for Smooth (its limit), about 11 for 10 a second, and about 2 for Once a second, because the rider marker and the map are drawn one after the other. The other riders of a group ride move at most twice a second for 10 a second and once a second for Once a second, without gliding, so they add few redraws. The route-only canvas used with custom raster or Style JSON maps already draws once per GPS position, and in a group ride also when another rider moves, so the setting does not change it.
- **OLED burn-in shift:** HUD text and glyphs shift smoothly every 60 seconds through a 9-point loop within `+/- 6 dp`.

## Lock Screen Privacy

Above the lock screen (`LockedRideScreen`), Battery Saver follows the same privacy rules as the locked ride view: destination names are stripped via `RideHudFormat.publicRoadName`, saved pins and search stay hidden, and the first-ride setup dialog never opens above the keyguard. Tapping anywhere wakes `LockedRideScreen`; the outlined `Unlock` button requests the phone keyguard unlock. With Keep Screen On, the screen also stays on above the lock screen while the phone is in the open; in a pocket its normal timeout applies ([ride-notifications-and-shared-places.md](ride-notifications-and-shared-places.md#screen-and-lock-screen)).

## Group rides

During a [group ride](group-rides-positions.md) the dim view shows one line under the turn, in amber and in all three layouts, and only for these two cases:

- "No signal. Riders as of 4 min ago", or "Not connected. Riders as of 4 min ago"
- "Regroup at Hill Cafe, 1.9 km", from 2 km before the stop, also in a ride without live positions

Above the lock screen the line is never there, because it can name a place. `BatterySaverRideOverlay` leaves it out when `locked` is true, whatever it is given. While this phone shares its position, a round sign with a pin stands at the top right, also above the lock screen, where the notification says the same.

The two layouts with a map show the other riders by their initials, dimmed like the rest and [in the look that the rider chose](group-rides-positions.md#the-pins-on-the-map), also above the lock screen. Turn-Only shows nobody.

## Files

- Settings and DataStore: `app/src/main/java/net/techbuz/ridehud/data/settings/BatterySaverSettings.kt`, `app/src/main/java/net/techbuz/ridehud/data/settings/RideHudPreferencesRepository.kt`
- Policy and UI: `app/src/main/java/net/techbuz/ridehud/ui/ride/BatterySaverPolicy.kt`, `app/src/main/java/net/techbuz/ridehud/ui/ride/BatterySaverRideView.kt`, `app/src/main/java/net/techbuz/ridehud/ui/ride/ImmersiveBars.kt`, `app/src/main/java/net/techbuz/ridehud/ui/ride/DimViewBrightness.kt`, `app/src/main/java/net/techbuz/ridehud/ui/ride/PocketSensor.kt`, `app/src/main/java/net/techbuz/ridehud/map/MapLibreHudView.kt` (map movement)
- Integration: `app/src/main/java/net/techbuz/ridehud/MainActivity.kt`, `app/src/main/java/net/techbuz/ridehud/ui/RideHudApp.kt`, `app/src/main/java/net/techbuz/ridehud/ui/RideHudAppViewModel.kt`, `app/src/main/java/net/techbuz/ridehud/ui/explore/ExploreScreen.kt`, `app/src/main/java/net/techbuz/ridehud/ui/ride/LockedRideScreen.kt`, `app/src/main/java/net/techbuz/ridehud/ui/settings/SettingsScreens.kt`
- Mockup: `docs/design/battery-saver-ride-view.html`
- Tests: `app/src/test/java/net/techbuz/ridehud/ui/ride/BatterySaverPolicyTest.kt`, `app/src/test/java/net/techbuz/ridehud/ui/ride/ImmersiveBarsTest.kt`, `app/src/test/java/net/techbuz/ridehud/ui/ride/DimViewBrightnessTest.kt`, `app/src/test/java/net/techbuz/ridehud/ui/ride/DimViewGroupTest.kt`, `app/src/test/java/net/techbuz/ridehud/map/FollowMotionTest.kt`
