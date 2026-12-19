# app

## Overview
Android phone application Gradle module configured in `build.gradle.kts` (`[build.gradle.kts:android]`) with namespace and `applicationId` `com.radr.app`, `minSdk = 24`, `targetSdk = 36`, `compileSdk` release 37 (`minorApiLevel = 2`), Java 11, and Jetpack Compose enabled. Dependencies include Material 3 Compose, Google Play Services Wearable Data Layer (`libs.play.services.wearable`), and MapLibre Android SDK (`libs.maplibre.android.sdk`) (`[build.gradle.kts:dependencies]`). Verify unit tests with `./gradlew :app:testDebugUnitTest`.

## Subdirectories & Boundaries
- src: [./src/README.md](./src/README.md) - Android source sets containing the `main` manifest and Kotlin packages.
