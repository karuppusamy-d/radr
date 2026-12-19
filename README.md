# Radr Blueprint

## System Overview
Radr is a multi-module Android phone (`:app`) and Wear OS watch (`:wear`) rider navigation HUD workspace configured in `settings.gradle.kts` (`[settings.gradle.kts:include]`) with Gradle 9.9.4, AGP 9.5.3, and Kotlin 2.5.0. Both modules currently provide Jetpack Compose / Wear Compose Material 3 OLED neon-on-black theme scaffolding, MapLibre Native Android SDK integration on the phone (`[app/build.gradle.kts:dependencies]`), and a Wearable Data Layer listener stub on the watch (`[wear/src/main/java/com/radr/app/DataLayerListenerService.kt:DataLayerListenerService]`).

## Subdirectories & System Boundaries
- `app`: [./app/README.md](./app/README.md) - Android phone application module (`com.radr.app`, `minSdk 24`, `targetSdk 36`, Compose Material 3, Play Services Wearable, MapLibre Native SDK) with launcher `MainActivity` and neon theme selector scaffolding.
- `wear`: [./wear/README.md](./wear/README.md) - Wear OS watch companion module (`com.radr.app`, `minSdk 30`, `targetSdk 36`, Wear Compose Material 3, Play Services Wearable) with `DataLayerListenerService`, launcher `MainActivity`, and neon themes.

## Global Invariants
- `[app/build.gradle.kts:android]` and `[wear/build.gradle.kts:android]` share `applicationId = "com.radr.app"`, `compileSdk` release 37 (`minorApiLevel = 2`), `targetSdk = 36`, and `play-services-wearable:19.0.0` so Wearable Data Layer sync targets the same package identity across phone and watch.
- `[app/src/main/java/com/radr/app/ui/theme/Theme.kt:RadrTheme]` and `[wear/src/main/java/com/radr/app/presentation/theme/Theme.kt:RadrTheme]` define matching `RadrColorTheme` variants (`GREEN_CRT`, `VECTOR`, `RACE_TRACK`) with pure `#000000` (`Black`) OLED backgrounds.

## Global Side Effects
- `[app/src/main/java/com/radr/app/ui/theme/Theme.kt:RadrTheme]` mutates the phone `Activity` window status bar color and light-status-bar appearance outside edit mode.
- `[wear/src/main/java/com/radr/app/DataLayerListenerService.kt:DataLayerListenerService]` starts the watch `MainActivity` on `"/start_activity"` messages and logs received `"/my_path/user_info"` data items via `Log.d`.

## System Verification
- Run: `./gradlew testDebugUnitTest`
