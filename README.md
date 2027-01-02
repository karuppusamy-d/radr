# RideHud

RideHud is an offline-first navigation HUD for motorcycle and bicycle riders on Android and Wear OS. It follows a Sidecar pattern: the phone does the routing and map work, and the watch shows a glanceable, high-contrast turn display on a pure black OLED screen.

## Features

- Offline vector maps from regional `.pmtiles` files rendered with MapLibre Native.
- On-device turn-by-turn routing with Valhalla compiled through the Android NDK, plus SQLite FTS5 place search, so a ride keeps working with no signal.
- Ferrostar-based navigation with live GPS rerouting and route recovery after a restart.
- A Wear OS companion that shows maneuver arrows, a Chase Radar view and directional haptics, and keeps working through Bluetooth drops and always-on display.
- Theme Studio for HUD themes that apply to phone and watch at once.

## Repository layout

| Path | What it holds |
|---|---|
| [`app/`](app/) | Android phone app (Jetpack Compose, MapLibre, Ferrostar) |
| [`wear/`](wear/) | Wear OS watch app (Compose for Wear OS Material 3) |
| [`core/protocol/`](core/protocol/) | Phone-to-watch Sidecar v1 protocol, pure Kotlin/JVM ([spec](docs/specs/sidecar-protocol.md)) |
| [`core/hud/`](core/hud/) | Watch HUD drawing shared with the phone's theme previews ([docs](docs/theme-previews.md)) |
| [`offline-valhalla/`](offline-valhalla/) | Android library with native Valhalla routing and SQLite place search ([docs](docs/offline-valhalla-ndk.md)) |
| [`tools/region-builder/`](tools/region-builder/) | Dockerized pipeline that builds regional map, routing and search packs ([docs](docs/region-builder-pipeline.md)) |
| [`web/invite/`](web/invite/) | Static page behind group ride invite links, served by a small Worker ([docs](docs/group-rides-invite-page.md)) |
| [`web/delete-account/`](web/delete-account/) | Static page that tells riders how to delete their account, served by the same Worker ([docs](docs/account-deletion.md)) |
| [`web/privacy/`](web/privacy/) | Privacy policy, served by the same Worker ([docs](docs/privacy-policy.md)) |
| [`docs/`](docs/) | Architecture, product guidelines and feature documentation |

## Building

You need JDK 17 or newer and the Android SDK (set `ANDROID_HOME`, or `sdk.dir` in `local.properties`). [`local.properties.example`](local.properties.example) lists every build setting; all of them are optional. Gradle, AGP and Kotlin versions are pinned; [docs/build-toolchain.md](docs/build-toolchain.md) explains them. The native Valhalla libraries need the Android NDK version pinned in [`offline-valhalla/native/versions.properties`](offline-valhalla/native/versions.properties); see [docs/offline-valhalla-ndk.md](docs/offline-valhalla-ndk.md).

```bash
./gradlew :app:assembleFossDebug     # phone app, open-source flavor
./gradlew :wear:assembleDebug        # watch app
./gradlew testDebugUnitTest :app:testFossDebugUnitTest :app:testPlayDebugUnitTest :core:protocol:test   # unit tests for every module
```

The phone app has two distribution flavors. `foss` leaves out Google Play Billing and Pro entitlement checks. `play` is the official Google Play build. Both flavors currently use Google Play Services for location and for the Wear OS Data Layer link to the watch. Online search and routing in debug builds use a Stadia Maps key from `STADIA_MAPS_API_KEY` in your git-ignored `local.properties`; release builds never embed a key. Offline maps, routing and search need no key.

To try the app without online services, import a `.pmtiles` region from the app's offline region screen.

## Contributing

Contributions are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) first, and open pull requests against the `development` branch; contributions are accepted under the [Contributor License Agreement](CLA.md). Report security issues privately as described in [SECURITY.md](SECURITY.md). Release notes are in [CHANGELOG.md](CHANGELOG.md), and [docs/release-process.md](docs/release-process.md) explains how releases are cut.

## License and trademark

The Android, Wear OS, and tooling source code is licensed under [GPL-3.0-only](LICENSE). The backend proxy in `backend/worker/` is licensed under [AGPL-3.0-only](backend/worker/LICENSE); operators of modified versions must prominently offer users interacting with those versions remotely over a network an opportunity to obtain the Corresponding Source, as required by the AGPL.

The Maintainer distributes official Google Play builds (`play` flavor) incorporating proprietary platform libraries under separate licensing permissions. The public `GPL-3.0-only` license provides no Section 7 linking exception for proprietary Google Play SDKs, so third parties wishing to distribute builds incorporating those SDKs must independently hold all necessary permissions; the `foss` flavor is available for redistribution under `GPL-3.0-only`.

RideHud trademarks (the RideHud name, logos, and official branding) are governed by [TRADEMARK.md](TRADEMARK.md). Unmodified `foss` releases may be built, signed, and redistributed by F-Droid and comparable FOSS repositories under the RideHud name; modified public forks must use distinct branding and are strongly encouraged to change `applicationId`.

Map data comes from OpenStreetMap contributors under the ODbL. Third-party notices and attribution requirements are listed in [docs/attribution-and-licensing.md](docs/attribution-and-licensing.md).
