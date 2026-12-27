# RideHud Product Requirements (v1)

Status: Approved baseline (2026-12-19, validated via multi-model council review).

## 1. Product Vision

RideHud is an Android phone and Wear OS watch rider navigation HUD built around the Sidecar pattern defined in [product-guidelines.md](product-guidelines.md). The phone handles maps, GPS, routing, and maneuver calculation inside a pocket or tank bag, while the watch displays a high-contrast OLED turn-by-turn HUD and delivers speed-aware haptic alerts on the rider's wrist.

## 2. Target Users and Rider Profiles

- **v1 rider profiles (user-selectable)**: RideHud supports both **Motorcycles / Scooters** and **Bicycles / E-bikes** in v1 via a selectable rider profile stored on the phone and applied per route.
- **Routing costing**: Selecting Motorcycle maps to Valhalla `motorcycle` costing; selecting Bicycle maps to Valhalla `bicycle` costing (bike lanes, highway avoidance). Both profiles share the same `RoutingProvider` interface and must be validated across the test matrix.
- **Ergonomics**: All primary ride controls must be large, high-contrast, and operable with riding gloves. Distracting controls (search, places, nearby lists, stop edits, Save, Share and Map layers) lock during active navigation at 8 km/h or more with a per-ride "I'm a passenger" unlock option and a first-run rider-distraction notice; outside navigation they stay unlocked so passengers and bus riders are not blocked.
- **Units**: Default distance and speed units (km/h vs mph) from device `Locale`, with an explicit user override in settings synced to the watch.

## 3. Offline Guarantee

- **v1 offline promise**: Offline map rendering from local `.pmtiles` files plus **continued turn-by-turn maneuver guidance along an already-calculated active route** when cellular signal drops. Internet connectivity is required to calculate a new route, search addresses, or recalculate after going off-route.
- **Offline off-route degradation**: If the rider leaves the active route without connectivity, RideHud suspends stale maneuver instructions and haptics, displays `Off route - waiting for signal` with current position and original route on the map (and conservative status on the watch), and automatically resumes rerouting once connectivity returns.
- **v2+ roadmap**: Full offline route calculation and offline rerouting via on-device Valhalla routing tiles is explicitly deferred to a future version.
- **Delivered early (2026-12-19)**: A simpler on-device router built from the installed `.pmtiles` road layer now plans routes, searches places and reroutes without signal when no Stadia key is set or Stadia fails. It has no turn restrictions or traffic and is limited to regional trips, so the Valhalla items above still stand; see [offline-routing-and-search.md](offline-routing-and-search.md).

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
- **Theme Switching**: Immediate switching between 10 built-in neon HUD themes (default Phosphor, `#39FF14` on black) and rider-saved custom themes edited per layer in Theme Studio, persisted in `DataStore` and synced to the watch over `/ridehud/v1/theme_tokens` (M3; the theme ids were renamed to match the theme names on 2026-12-20 without a migration, so a saved pre-rename id falls back to Phosphor).
- **Optional Voice Prompts**: Opt-in phone-side Android `TextToSpeech` toggle (default off) for helmet Bluetooth intercoms, using `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` and `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`.
- **Map Manager (v1)**: Import `.pmtiles` via SAF, validate header and copy atomically (`.part` then rename) into app storage, list installed files with sizes, select active region, and delete files to reclaim storage.

### 5.2 Watch App (`:wear`)

- **Glanceable OLED HUD**: Pure black `#000000` canvas showing current maneuver icon, distance to maneuver (with local speed-based interpolation between ticks while `LIVE`), truncated street/road name, current speed and ETA, and the active theme. Supports round and square Wear OS form factors.
- **Chase Radar (M3)**: After the M1 maneuver arrow + distance HUD, M3 adds a heading-up Chase Radar (2D or 3D perspective) drawn from a phone-supplied route line and corridor geometry, with Turn-Only kept as the minimal battery-saving HUD. Hardware battery and readability checks are still pending.
- **Wear OS Lifecycle**: Maintain an Ongoing Activity + watch foreground service while navigating, with `AmbientLifecycleObserver` rendering a burn-in-safe low-bit ambient HUD (no large solid fills) between turns so Wear OS does not evict the HUD back to the watch face.
- **Speed-Aware Haptics**: Fire watch vibration alerts from the watch service (so they work in ambient mode) at speed-aware time-to-maneuver thresholds (starting target: ~8s advance cue and ~3s imminent cue, bounded for low/high speeds), with distinct left/right/off-route patterns and strict deduplication by `maneuverId`.
- **Conservative Failure Display**: Separate transport, freshness, and GPS states (`LIVE`, `DELAYED`, `STALE`, `DISCONNECTED`, `GPS_UNAVAILABLE`, `OFF_ROUTE`, `REROUTING`). Display `Reconnecting...` in Neon Red/Orange when stale or disconnected, immediately suppress haptics, and clear actionable turn distances after a bounded grace period so a moving rider never acts on an obsolete turn.
- **Watch Controls**: Idempotent `SET_THEME`, `SET_HUD_STYLE`, `REQUEST_SYNC`, and confirmation-guarded `STOP_NAV` (controls an already-running phone session; never cold-starts phone location tracking).

## 6. Out of Scope for v1 (Deferred to v2+)

- User accounts, login, and cloud sync.
- Full on-device offline Valhalla routing and offline rerouting (a basic PMTiles-based router and rerouting exist; see [offline-routing-and-search.md](offline-routing-and-search.md)).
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
| M3 - HUD Prototype | Material 3 phone UI (Explore, Saved, Studio, Settings), Theme Studio with 10 built-in and custom themes, saved pins, ride log and GPX, local-first account, additive Sidecar pose/route/corridor/theme-token extensions, watch Chase Radar 2D/3D ([m3-hud-prototype-implementation.md](m3-hud-prototype-implementation.md)) | Unit tests, lint and release builds pass; paired-emulator visual check done; real-hardware validation pending |
