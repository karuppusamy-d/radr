# Theme previews and switching

Every place that offers a theme shows a picture of it in use, so a rider can tell how it will look before using it. The approved prototype is [design/theme-picker-prototype.html](design/theme-picker-prototype.html); open it in a browser.

## The pictures

- Every picture shows the same made-up moment: 120 m before a right turn onto Lake Road, with a lake, a park, a cycleway, two hazards and three stops (`SampleRide.kt`). Only the theme changes, so themes are easy to compare.
- Watch pictures are drawn by the code that draws the watch HUD. It lives in `:core:hud`, which both apps use, so a preview cannot drift from the watch.
- Phone pictures take each colour, width and opacity from `MapTokenPaint`, the same values the real map style uses.
- Small pictures are drawn once off the main thread and kept in a 16 MB cache (`CachedPicture.kt`).
- The watch picture follows the rider's HUD style. On the phone it is always round, because the watch does not tell the phone its shape. The watch itself uses its real shape.

## Theme Studio

- Two tabs, Phone map and Watch HUD, each with a large sample and a grid of pictures.
- A tap only previews. **Use on phone** or **Use on watch** applies the theme, and **Compare with current** switches the sample back and forth.
- The menu has **Use on phone and watch** and **Delete this theme**.
- The status line says what the watch really shows: on your watch now, waiting for your watch, out of range, or no watch connected yet. A theme picked while the watch is away is sent when it returns.
- Before a watch has ever been connected, a watch theme can still be chosen for later.
- A quick preset such as Daylight draws the map in its own colours. The theme then no longer counts as in use, and **Use on phone** brings its colours back.
- Looking and picking are free. Only **Edit colours** shows the RideHud Pro prompt, which can be skipped.

### Editing colours

- Edits stay in a draft until they are saved, so the phone and the watch do not change while a rider tries colours.
- Each colour has six quick picks, sliders for hue, strength and brightness, and a colour code field.
- **Save changes** updates a rider's own theme on every device that uses it. **Save as new theme** keeps the original.
- RideHud keeps 12 saved themes. A full list asks the rider to delete or replace one; it used to drop the oldest without asking. Names in any alphabet are kept apart, where two names in Tamil used to replace each other.

## Map layers

In this order: Show on map, Phone map, Watch theme, More map settings. One tap on a theme changes the phone or the watch at once. **All** opens every theme in a grid. The sheet stays below 540 dp, so the map stays in view.

## On the watch

- Open **Watch theme** from Ride controls or Preferences, or tap the theme button on the Turn HUD.
- Swipe or turn the crown to look, and tap the picture or **Use** to pick. The name at the top opens a list of all themes.
- The phone owns the theme, so the watch changes only when the phone answers. After 4 s without an answer it says "Phone did not reply" and offers **Retry**.
- It closes without changing anything at 8 km/h or when the screen dims, like the other watch menus.

## Two-finger tilt

- Drag two fingers up for the 3D view and down for the flat view. The map follows the fingers and settles once the drag is about a third of the way; a shorter drag springs back.
- It changes the same setting as **3D view** in Map layers, and does not stop the map from following the rider.
- Pinching, turning and moving the map with two fingers work as before. MapLibre's own tilt is off, because it moved the map first and did not change the setting.
- It is off in the dim view and on the lock screen.

## One look

Corner sizes come from `RideHudShapes` in the app theme: 14 dp for fields and tiles, 18 dp for cards, 24 dp for sheets and dialogs. Screens no longer set their own, so text fields look the same everywhere.

## Files

- Shared drawing: `core/hud/src/main/java/net/techbuz/ridehud/core/hud/`
- Phone: `app/src/main/java/net/techbuz/ridehud/ui/studio/`, `app/src/main/java/net/techbuz/ridehud/ui/explore/MapLayersSheet.kt`, `app/src/main/java/net/techbuz/ridehud/map/TwoFingerTilt.kt`, `app/src/main/java/net/techbuz/ridehud/map/TiltTouchListener.kt`, `app/src/main/java/net/techbuz/ridehud/data/settings/ThemeStudioRepository.kt`
- Watch: `wear/src/main/java/net/techbuz/ridehud/presentation/ThemeSwitcher.kt`
- Tests: `SampleRideTest`, `ThemeStudioAndWireSettingsTest`, `GalleryViewTest`, `ThemeEditingTest`, `TwoFingerTiltTest`, `ThemeSwitcherTest`, `WatchSidecarStoreTest`
