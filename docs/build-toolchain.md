# Build Toolchain

The Android build toolchain for the phone (`app/`) and watch (`wear/`) modules, and the reasons behind each version. Versions live in `gradle/libs.versions.toml`, `gradle/wrapper/gradle-wrapper.properties` and each module's `build.gradle.kts`; this page explains them. Last updated 2026-12-19.

## Versions

| Piece | Version | Where it is set |
|---|---|---|
| Gradle | 9.9.4 | `gradle/wrapper/gradle-wrapper.properties` |
| Android Gradle plugin (AGP) | 9.5.3 | `agp` in `gradle/libs.versions.toml` |
| Kotlin and the Compose compiler | 2.5.0 | `kotlin` in `gradle/libs.versions.toml` |
| Compose BOM | 2026.12.00 | `composeBom` in `gradle/libs.versions.toml` |
| Core library desugaring (`:app`) | `desugar_jdk_libs` 2.1.5 | `desugarJdkLibs` in `gradle/libs.versions.toml` |
| `compileSdk` | 37.2 (both modules) | `compileSdk { version = release(37) { minorApiLevel = 2 } }` |
| `targetSdk` | 36 (both modules) | `defaultConfig` |
| `minSdk` | 25 phone, 30 watch | `defaultConfig` (phone raised from 24 to 25 for Ferrostar 0.61.0) |

## How the versions depend on each other

- **compileSdk 37 needs an AGP that supports API 37.** AGP 9.5 lists API 37 as its maximum, so this project moved from 9.0.1 to 9.5.3.
- **AGP 9.5 needs Gradle 9.6.0 or newer.** Older Gradle fails at configuration with "Minimum supported Gradle version is 9.6.0".
- **AGP compiles Kotlin itself** (built-in Kotlin), so no module applies `org.jetbrains.kotlin.android`. AGP 9.0 to 9.5 silently raise an older Kotlin Gradle plugin to their own minimum (2.2.10), which is why the old `kotlin = "2.0.21"` entry actually compiled with 2.2.10. The `kotlin` entry sets the Compose compiler plugin, and that pulls the Kotlin Gradle plugin up to the same version. Check what really resolves with `./gradlew buildEnvironment | grep kotlin-gradle-plugin`, and recheck after moving to AGP 9.6, whose release notes change this auto-upgrade.

## Why targetSdk stays at 36

`compileSdk` only decides which APIs the code can call, so raising it is safe. `targetSdk` opts the app into a release's runtime behavior changes. Google Play requires new apps and updates to target API 36 from 2026-08-31, so 36 is compliant. Raise `targetSdk` to 37 as its own change, after testing Android 17 behavior changes on a device.

## Upgrading Gradle

The wrapper pins `distributionSha256Sum`, so a Gradle version change also needs its published checksum, or the wrapper refuses the download. Fetch it with redirects followed, then let the wrapper rewrite its own files:

```bash
v=9.9.4
sum=$(curl -sL "https://services.gradle.org/distributions/gradle-$v-bin.zip.sha256")
./gradlew wrapper --gradle-version "$v" --distribution-type bin --gradle-distribution-sha256-sum "$sum"
```

If the current wrapper cannot start the build (for example after an AGP bump that needs newer Gradle), edit `distributionUrl` and `distributionSha256Sum` by hand first, then run the command above to regenerate `gradlew`, `gradlew.bat` and `gradle-wrapper.jar`.

## Android SDK location

Point the build at the SDK with `ANDROID_HOME` (for example `~/Library/Android/sdk`) or a git-ignored `local.properties` with `sdk.dir`. AGP downloads a missing SDK platform, such as `platforms;android-37.2`, on the first build when its license is already accepted.
