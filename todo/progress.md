# Progress and Pending Tasks

Track deferred, follow-up, or pending tasks here (Rule 12 in `.agents/rules/agent-instructions.md`).

## Open

- [ ] Install Flutter SDK on the development machine so `dart mcp-server`, `flutter analyze`, and `flutter test` can run locally.
- [ ] Integrate Ferrostar (`com.stadiamaps.ferrostar`) for route progress and turn instructions, and choose a Valhalla routing source (hosted or self-hosted). See `docs/map-stack.md`.
- [ ] Build the PMTiles pipeline: regional extracts of the Protomaps basemap (`pmtiles extract`), hosting, and an on-device download into app storage. Bundle glyphs and the sprite with the HUD style so labels render offline. See `docs/map-stack.md`.
- [ ] Choose an address search (geocoding) provider to replace Mapbox Search.
- [ ] Benchmark the HUD map style on a mid-range phone (frame time, cold start, memory) once the first map screen exists.
- [ ] Replace the deprecated `window.statusBarColor` in `app/src/main/java/com/radr/app/ui/theme/Theme.kt:63` with edge-to-edge handling (`enableEdgeToEdge()` plus insets). Apps targeting API 35+ get edge-to-edge enforced, so the call does nothing on Android 15+ devices.

## Done

- [x] Made `gradlew` executable: regenerating the wrapper for Gradle 9.9.4 set mode 100755, which git records on the next commit (2026-12-19).
- [x] Aligned Kotlin for Ferrostar: the project now builds with Kotlin 2.5.0, newer than the 2.3.20 Ferrostar is built with (2026-12-19).
