# Progress and Pending Tasks

Track deferred, follow-up, or pending tasks here (Rule 12 in `.agents/rules/agent-instructions.md`).

## Open

- [ ] Install Flutter SDK on the development machine so `dart mcp-server`, `flutter analyze`, and `flutter test` can run locally.
- [ ] Mark `gradlew` executable in git (`git update-index --chmod=+x gradlew`) if the Gradle modules stay active.
- [ ] Integrate Ferrostar (`com.stadiamaps.ferrostar`) for route progress and turn instructions, and choose a Valhalla routing source (hosted or self-hosted). Ferrostar is built with Kotlin 2.3.20 and this project pins the Kotlin Compose plugin at 2.0.21 (`gradle/libs.versions.toml`), so align Kotlin versions first. See `docs/map-stack.md`.
- [ ] Build the PMTiles pipeline: regional extracts of the Protomaps basemap (`pmtiles extract`), hosting, and an on-device download into app storage. Bundle glyphs and the sprite with the HUD style so labels render offline. See `docs/map-stack.md`.
- [ ] Choose an address search (geocoding) provider to replace Mapbox Search.
- [ ] Benchmark the HUD map style on a mid-range phone (frame time, cold start, memory) once the first map screen exists.

## Done

