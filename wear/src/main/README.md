# main

## Overview
Primary Android source set for the Wear OS module, declaring `AndroidManifest.xml` (watch hardware feature; `WAKE_LOCK`, `VIBRATE`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, and `POST_NOTIFICATIONS` permissions; `com.google.android.wearable.standalone = false`; exported `DataLayerListenerService` filtering `DATA_CHANGED` and `MESSAGE_RECEIVED` on `wear://*/ridehud/v1/` and `CAPABILITY_CHANGED` on `/ridehud_phone_v1`; non-exported `sidecar.WatchNavigationService` with `foregroundServiceType="dataSync"`; and launcher `presentation.MainActivity` using the `MainActivityTheme.Starting` splash theme), resources under `res/`, and Kotlin sources under `java/`.

## Subdirectories & Boundaries
- `java`: [./java/README.md](./java/README.md) - Kotlin source tree for `net.techbuz.ridehud`: Data Layer listener, Sidecar runtime, radar math, and the Wear Compose presentation layer.
