# main

## Overview
Main Android source set for the phone application module. `AndroidManifest.xml` declares `ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION`, and `POST_NOTIFICATIONS` permissions (`[AndroidManifest.xml:uses-permission]`), sets the application class to `.RideHudApplication`, registers exported launcher activity `.MainActivity` with `MAIN`/`LAUNCHER` intent filters, `Theme.RideHud`, and `windowSoftInputMode="adjustResize"` (`[AndroidManifest.xml:activity]`), and registers the non-exported `.navigation.NavigationService` with `foregroundServiceType="location"` (`[AndroidManifest.xml:service]`).

## Subdirectories & Boundaries
- java: [./java/README.md](./java/README.md) - Kotlin source root containing the `net.techbuz.ridehud` package hierarchy.
- assets/glyphs: [./assets/glyphs/README.md](./assets/glyphs/README.md) - Bundled Noto Sans MapLibre glyph PBFs served to the offline map style as `asset://glyphs/{fontstack}/{range}.pbf`.
