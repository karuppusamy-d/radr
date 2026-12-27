# M2 Closed-Beta MVP

Implemented and verified on 2026-12-19.

## What Was Built

- **Stadia Maps Pelias Address Search + Safety Guards**: Added `Geocoder` interface, `StadiaPeliasGeocoder` (parsing Pelias GeoJSON `/geocoding/v1/search` with a local Chennai POI fallback when `STADIA_MAPS_API_KEY` is blank), `RiderSafetyPolicy` locking free-text destination entry whenever riding speed is >= 8 km/h, and a first-run `RiderSafetyNoticeDialog` persisted in `DataStore`.
- **Optional Phone-Side Android TTS with Audio Ducking**: Added `VoiceGuidanceController` and `VoiceCueFormatter` (default OFF in `RideHudPreferencesRepository`, toggleable in Settings), requesting `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` with `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` for helmet Bluetooth intercoms, deduplicated by `(sessionId, routeRevision, maneuverId, cueStage)`, and releasing audio focus cleanly on utterance completion or service stop.
- **Edge-to-Edge Status Bar Cleanup**: Removed deprecated `window.statusBarColor` from `app/src/main/java/net/techbuz/ridehud/ui/theme/Theme.kt`, switched `MainActivity` to `enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(...), navigationBarStyle = SystemBarStyle.dark(...))`, and added `android:windowSoftInputMode="adjustResize"` for search IME handling (zero Kotlin compiler deprecation warnings across the entire repo).
- **Attribution & Licensing Checklist**: Added in-app `AttributionDialog` reachable from Settings and documented compliance and privacy checks in [attribution-and-licensing.md](attribution-and-licensing.md).

## Remaining Field Validation

- Mid-range phone HUD map benchmark (frame time, cold start, memory) and closed-beta physical ride checks remain tracked in [progress.md](../todo/progress.md).
