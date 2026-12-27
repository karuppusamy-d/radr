# wear

## Overview
Wear OS watch application Gradle module (`namespace = "net.techbuz.ridehud"`, `applicationId = "net.techbuz.ridehud"`, `minSdk = 30`, `targetSdk = 36`, `compileSdk` release 37, Java 11, minified release builds, and `useLibrary("wear-sdk")` configured in `build.gradle.kts`). Dependencies include the shared `:core:protocol` Sidecar module, Wear Compose Material 3 and Compose Foundation, Play Services Wearable, kotlinx coroutines (with the Play Services bridge), DataStore Preferences, `androidx.wear` and `wear-ongoing`, and Core SplashScreen. Lint disables `ActivityIconColor` to work around an AGP crash on the Wear mipmap webp icons. Verify unit tests with `./gradlew :wear:testDebugUnitTest`.

## Subdirectories & Boundaries
- `src`: [./src/README.md](./src/README.md) - Wear OS source sets containing the Android manifest, Data Layer listener service, Sidecar runtime, chase radar HUD UI, and token-driven theme.
