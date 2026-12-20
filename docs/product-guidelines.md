# Radr Product Guidelines

This document preserves Radr's core product architecture, HUD visual design rules, and development workflows (migrated from the legacy `.agent/` folder when the repository moved to the shared `.agents/` setup).

## Core Architecture

- **Pattern**: Layered architecture (Presentation / UI -> Domain / Logic -> Data).
- **Wearable integration (the Sidecar pattern)**:
  - The phone app is the brain; the watch app is the glanceable display.
  - Keep heavy routing and navigation computation off the watch.
  - The phone calculates route/position updates and transmits compact polyline and turn-instruction payloads to the watch to preserve watch battery life.
  - Fail gracefully when the phone-to-watch link drops: show a clear "Reconnecting..." state (Neon Red/Orange) rather than crashing.

## UI Design and Aesthetics

- **Safety and glanceability**: The HUD must stay readable at a glance while riding.
- **High contrast on OLED**: Absolute Black (`#000000`) background for OLED power saving, paired with high-contrast neon accents.
- **Primary accent**: The HUD accent comes from the active theme (default Phosphor, Neon Green `#39FF14` on black), chosen from 10 built-in neon HUD themes or a custom Theme Studio theme, and applies immediately on phone and watch. The phone app chrome itself uses Material 3 with a Dark or Light scheme and one of four seed colors.
- **Error / disconnected state**: Neon Red/Orange for "Reconnecting..." and critical alerts.
- **Stateless UI components**: Drive views from immutable state objects and keep widgets/composables small, reusable, and preview-friendly (mobile and both round and square watch shapes).

## Existing Android and Wear OS Scaffolding

- `app/` holds the initial Kotlin / Jetpack Compose phone scaffolding and the MapLibre Native dependency. Maps come from offline PMTiles files and turn-by-turn navigation is planned on Ferrostar; see [map-stack.md](map-stack.md).
- `wear/` holds the initial Kotlin / Compose for Wear OS companion scaffolding and Wearable Data Layer listener stub.
- Gradle, AGP, Kotlin and SDK levels for both modules, and why `targetSdk` trails `compileSdk`, are in [build-toolchain.md](build-toolchain.md).
- For Flutter development, follow the installed `flutter-*` and `dart-*` skills under `.agents/skills/` (layered UI/Logic/Data architecture, widget/integration tests, declarative routing, responsive layouts, and Dart static analysis).

## Feature and Debugging Checklists

### Implementing a feature

1. **Domain / model layer**: Define data models and repository interfaces (and the phone-to-watch sync payload if the watch displays it).
2. **Data layer**: Implement the phone-side data source/repository and compact sync transmission.
3. **Presentation / UI layer**: Expose immutable state, build glanceable neon-on-black components, and add previews and tests.

### Debugging issues

1. Identify whether the fault sits in phone-side logic/state, phone-to-watch transmission, or watch-side rendering.
2. Keep fixes within watch battery constraints and preserve the Sidecar boundary.
