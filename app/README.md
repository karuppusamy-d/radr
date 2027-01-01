# app

## Overview
Android phone application Gradle module configured in `build.gradle.kts` (`[build.gradle.kts:android]`) with namespace and `applicationId` `net.techbuz.ridehud`, `minSdk = 25`, `targetSdk = 36`, `compileSdk` release 37 (`minorApiLevel = 2`), Java 11 with core library desugaring, Jetpack Compose, `BuildConfig`, and `distribution` product flavors (`foss` without Play Billing, `play` with Play Billing enabled). `BuildConfig.STADIA_MAPS_API_KEY` is read from `STADIA_MAPS_API_KEY` in the root `local.properties` for `debug` builds only and forced empty in `release` builds; release builds are minified and resource-shrunk. Dependencies include the shared `:core:protocol` Sidecar module, Material 3 Compose, Lifecycle Compose, DataStore Preferences, kotlinx coroutines and serialization, Play Services Wearable and Location, MapLibre Android SDK (`libs.maplibre.android.sdk`), Ferrostar core (`libs.ferrostar.core`), OkHttp, and Google Tink for group ride encryption (`libs.tink.android`) (`[build.gradle.kts:dependencies]`). Verify unit tests with `./gradlew :app:testFossDebugUnitTest :app:testPlayDebugUnitTest`.

## Subdirectories & Boundaries
- src: [./src/README.md](./src/README.md) - Android source sets containing the `main` manifest and Kotlin packages.
