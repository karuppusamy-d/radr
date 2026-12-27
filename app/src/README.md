# src

## Overview
Source sets directory for the RideHud Android phone application module.

## Subdirectories & Boundaries
- main: [./main/README.md](./main/README.md) - Main Android source set with `AndroidManifest.xml`, bundled assets, and the Kotlin source tree.
- test (no README) - JVM unit tests for data stores, codecs, PMTiles corridor extraction, map style building, navigation, and formatters (`./gradlew :app:testDebugUnitTest`).
- androidTest (no README) - Instrumented test scaffold (`ExampleInstrumentedTest`).
