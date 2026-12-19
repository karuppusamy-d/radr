# wear

## Overview
Wear OS watch application Gradle module (`namespace = "com.radr.app"`, `applicationId = "com.radr.app"`, `minSdk = 30`, `targetSdk = 36`, Wear Compose Material 3, Play Services Wearable, and `wear-sdk` configured in `build.gradle.kts`). Verify unit tests with `./gradlew :wear:testDebugUnitTest`.

## Subdirectories & Boundaries
- `src`: [./src/README.md](./src/README.md) - Wear OS source sets containing the Android manifest, Data Layer listener service, Compose presentation UI, and neon themes.
