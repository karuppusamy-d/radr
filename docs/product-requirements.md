# Radr Product Requirements (v1)

Status: Approved baseline (2026-12-19, validated via multi-model council review).

## 1. Product Vision

Radr is an Android phone and Wear OS watch rider navigation HUD built around the Sidecar pattern defined in [product-guidelines.md](product-guidelines.md). The phone handles maps, GPS, routing, and maneuver calculation inside a pocket or tank bag, while the watch displays a high-contrast OLED turn-by-turn HUD and delivers speed-aware haptic alerts on the rider's wrist.

## 2. Target Users and Rider Profiles

- **v1 rider profiles (user-selectable)**: Radr supports both **Motorcycles / Scooters** and **Bicycles / E-bikes** in v1 via a selectable rider profile stored on the phone and applied per route.
- **Routing costing**: Selecting Motorcycle maps to Valhalla `motorcycle` costing; selecting Bicycle maps to Valhalla `bicycle` costing (bike lanes, highway avoidance). Both profiles share the same `RoutingProvider` interface and must be validated across the test matrix.
- **Ergonomics**: All primary ride controls must be large, high-contrast, and operable with riding gloves. Free-text destination entry is locked out while the rider is in motion (pin-drop or stop-to-search safety guard), with a first-run rider-distraction notice.
- **Units**: Default distance and speed units (km/h vs mph) from device `Locale`, with an explicit user override in settings synced to the watch.

## 3. Offline Guarantee

- **v1 offline promise**: Offline map rendering from local `.pmtiles` files plus **continued turn-by-turn maneuver guidance along an already-calculated active route** when cellular signal drops. Internet connectivity is required to calculate a new route, search addresses, or recalculate after going off-route.
- **Offline off-route degradation**: If the rider leaves the active route without connectivity, Radr suspends stale maneuver instructions and haptics, displays `Off route - waiting for signal` with current position and original route on the map (and conservative status on the watch), and automatically resumes rerouting once connectivity returns.
- **v2+ roadmap**: Full offline route calculation and offline rerouting via on-device Valhalla routing tiles is explicitly deferred to a future version.

## 4. Launch Scope and Backend Posture (v1)

- **Distribution target**: Personal and closed-beta MVP first (zero or minimal monthly infrastructure cost; no public Play Store rollout or self-hosted CDN catalog in v1).
- **Offline map intake**: Manual local `.pmtiles` import via Android Storage Access Framework (SAF), copied atomically into app-private storage (`context.filesDir/maps/`) so MapLibre can read `pmtiles://file://<absolute path>`. A hosted regional catalog (`R2`/`S3` + resumable `WorkManager` downloads) is deferred until public launch.
- **Routing and geocoding**: Dev-tier hosted **Stadia Maps** (`Valhalla` routing + `Pelias` address search) behind narrow `RoutingProvider` and `Geocoder` interfaces, paired with map long-press pin-drop so routing works even without search. Local/recorded route fixtures support deterministic offline testing without burning API quota.
- **Privacy and telemetry**: No third-party analytics, crash-reporting, or location-telemetry SDK in v1. Precise coordinates and raw destination queries must not be logged in release builds.

## 5. Functional Requirements

### 5.1 Phone App (`:app`)

- **Offline OLED Map**: Render local `.pmtiles` maps with a flat 2D neon-on-black MapLibre style (`#000000` background), bundled offline glyphs and sprite (`asset://` or `file://`), and visible `OpenStreetMap contributors` attribution (plus any required Stadia Maps attribution when using hosted routing/search).
- **Destination Selection**: Support map long-press pin-drop (M1) and Stadia Maps Pelias address search (M2), with rider profile selection (`Motorcycle` / `Bicycle`) and route preview (distance, ETA, route polyline) before starting navigation.
- **Active Navigation Session**: Run turn-by-turn progression on Ferrostar inside an Android `location` Foreground Service (`NavigationService`) with a persistent notification and stop action so navigation continues reliably with the phone screen off or locked.
- **Active Route Persistence**: Persist the active route payload (geometry, maneuvers, costing profile, session metadata) so guidance survives temporary UI backgrounding and can be cleanly restored or stopped on restart.
- **Theme Switching**: Immediate switching between `GREEN_CRT` (`#39FF14`), `VECTOR` (`#00FFFF`), and `RACE_TRACK` (`#FF9900`), persisted in `DataStore` and synced to the watch.
- **Optional Voice Prompts**: Opt-in phone-side Android `TextToSpeech` toggle (default off) for helmet Bluetooth intercoms, using `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` and `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`.
- **Map Manager (v1)**: Import `.pmtiles` via SAF, validate header and copy atomically (`.part` then rename) into app storage, list installed files with sizes, select active region, and delete files to reclaim storage.

### 5.2 Watch App (`:wear`)

- **Glanceable OLED HUD**: Pure black `#000000` canvas showing current maneuver icon, distance to maneuver (with local speed-based interpolation between ticks while `LIVE`), truncated street/road name, current speed and ETA, and active neon theme. Supports round and square Wear OS form factors.
- **Defer Mini-Polyline**: Prioritize the maneuver arrow + distance HUD in M1; defer miniature polyline rendering until M1 hardware battery and readability tests pass.
- **Wear OS Lifecycle**: Maintain an Ongoing Activity + watch foreground service while navigating, with `AmbientLifecycleObserver` rendering a burn-in-safe low-bit ambient HUD (no large solid fills) between turns so Wear OS does not evict the HUD back to the watch face.
- **Speed-Aware Haptics**: Fire watch vibration alerts from the watch service (so they work in ambient mode) at speed-aware time-to-maneuver thresholds (starting target: ~8s advance cue and ~3s imminent cue, bounded for low/high speeds), with distinct left/right/off-route patterns and strict deduplication by `maneuverId`.
- **Conservative Failure Display**: Separate transport, freshness, and GPS states (`LIVE`, `DELAYED`, `STALE`, `DISCONNECTED`, `GPS_UNAVAILABLE`, `OFF_ROUTE`, `REROUTING`). Display `Reconnecting...` in Neon Red/Orange when stale or disconnected, immediately suppress haptics, and clear actionable turn distances after a bounded grace period so a moving rider never acts on an obsolete turn.
- **Watch Controls**: Idempotent `SET_THEME`, `REQUEST_SYNC`, and confirmation-guarded `STOP_NAV` (controls an already-running phone session; never cold-starts phone location tracking).

## 6. Out of Scope for v1 (Deferred to v2+)

- User accounts, login, and cloud sync.
- Full on-device offline Valhalla routing and offline rerouting.
- Hosted regional PMTiles catalog and CDN distribution (`R2`/`S3`).
- Ride history, trip logging, and GPX import/export.
- Live traffic routing and crowdsourced hazard alerts.
- iOS and Apple Watch apps.
- Analytics, telemetry, and crash-reporting SDKs.

## 7. Delivery Milestones

| Milestone | Scope | Exit Gate |
|---|---|---|
| M0 - Feasibility Spike | Upgrade `compose-bom`, add `:core:protocol`, verify Ferrostar + MapLibre + `pmtiles://file://` build/ABIs/16 KB alignment, prove GPS replay progression, screen-off `NavigationService`, and real paired watch `MessageClient` + `OngoingActivity` + `AmbientLifecycleObserver` | Feasibility gates G1-G6 pass on real paired phone + watch (see [architecture.md](architecture.md)) |
| M1 - Riding Prototype | SAF `.pmtiles` import, OLED map style + bundled glyphs/sprite, pin-drop destination, `Motorcycle`/`Bicycle` costing via Stadia Maps Valhalla, active `NavigationService`, watch maneuver HUD, speed-aware haptics, theme/units sync, offline continuation + stale/off-route degradation | Gates G7-G10 pass on real paired hardware across both rider profiles |
| M2 - Closed-Beta MVP | Stadia Maps Pelias address search, map manager polish, optional phone TTS with audio ducking, rider-distraction guard, fix `Theme.kt` edge-to-edge status bar, attribution and license compliance checklist | Unit/widget tests, `./gradlew lint`, and closed-beta field ride validation pass |
