# main

## Overview
Main Android source set for the phone application module. `AndroidManifest.xml` declares `android.permission.ACCESS_COARSE_LOCATION` and `android.permission.ACCESS_FINE_LOCATION` permissions (`[AndroidManifest.xml:uses-permission]`) and registers exported launcher activity `.MainActivity` with `MAIN`/`LAUNCHER` intent filters and `Theme.Radr` (`[AndroidManifest.xml:activity]`).

## Subdirectories & Boundaries
- java: [./java/README.md](./java/README.md) - Kotlin source root containing the `com.radr.app` package hierarchy.
