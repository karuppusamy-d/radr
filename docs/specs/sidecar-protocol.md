# Sidecar Phone-to-Watch Protocol Specification (v1)

Status: Approved baseline (2026-12-19, validated via multi-model council review). Extended 2026-12-19 with the Chase Radar HUD additions (rider pose, route polyline, corridor geometry, theme tokens, HUD style); every addition is optional on the wire, so v1 peers built before it keep working.

All wire DTOs, path constants, capability names, and serialization codecs defined here live in the pure Kotlin/JVM `:core:protocol` Gradle module shared by `:app` and `:wear`.

## 1. Transport Split (Wearable Data Layer)

Do **not** stream 1 Hz navigation updates over `DataClient`. `DataClient` persists every write to SQLite on both devices, replicates asynchronously, and wakes `WearableListenerService`, causing flash churn, BLE lag, and battery drain. Split traffic by durability:

| Path | Transport | Direction | Trigger / Cadence | Notes |
|---|---|---|---|---|
| `/ridehud/v1/route` | `DataClient` (`setUrgent()`) | Phone -> Watch | Route start or reroute only | Route metadata (`routeId`, `routeRevision`, `destinationLabel`, `riderProfile`, `totalDistanceMeters`) plus the optional simplified `poly` route line (section 4.3); keep well under 100 KB limit |
| `/ridehud/v1/session` | `DataClient` (`setUrgent()`) | Phone -> Watch | Session lifecycle transition | Authoritative state (`IDLE`, `NAVIGATING`, `FREE_ROAM`, `OFF_ROUTE`, `REROUTING`, `ARRIVED`) and active `sessionId` |
| `/ridehud/v1/nav_snapshot` | `DataClient` (`setUrgent()`) | Phone -> Watch | Maneuver change or state change only | Low-rate recovery snapshot so a reconnecting or restarted watch immediately renders current turn without waiting |
| `/ridehud/v1/settings` | `DataClient` | Phone -> Watch | User changes theme, units, haptic, language or HUD prefs (debounced 260 ms) | Durable preferences (`themeId`, `unitSystem`, `hapticsEnabled`, `riderProfile`, `hudStyle`, `mirrorHazards`, `showBuildings`, optional `freeRoam`, optional `lang` BCP-47 tag where null follows watch system locale) |
| `/ridehud/v1/corridor` | `DataClient` (`setUrgent()`) | Phone -> Watch | Session start, then each time the rider moves 250 m from the last corridor origin | Nearby roads, water, buildings and hazards in origin-relative meters (section 4.4) so `:wear` never decodes map tiles |
| `/ridehud/v1/theme_tokens` | `DataClient` (`setUrgent()`) | Phone -> Watch | Theme Studio change (debounced 260 ms) or forced resync | Active theme key, its 12 per-layer tokens, and every built-in plus saved custom theme (section 4.5) |
| `/ridehud/v1/nav` | `MessageClient` | Phone -> Watch | Adaptive during `NAVIGATING` or `FREE_ROAM`: up to 1 Hz on change, plus mandatory 2-3s heartbeat when unchanged | Ephemeral, self-contained live maneuver + progress tick (or pose + speed tick in `FREE_ROAM`) sent to the watch node discovered via `CapabilityClient` |
| `/ridehud/v1/riders` | `MessageClient` | Phone -> Watch | Right after each `/ridehud/v1/nav` tick, only during the directions of a group ride with live positions | The other riders for the radar (section 4.6). Never a data item, so that no place is stored |
| `/ridehud/v1/cmd` | `MessageClient` | Watch -> Phone | User tap on watch | Idempotent commands (`SET_THEME`, `STOP_NAV`, `REQUEST_SYNC`, `SET_HUD_STYLE`, `SET_PREFS`) |
| `/ridehud/v1/ack` | `MessageClient` | Phone -> Watch | Immediately after handling `/ridehud/v1/cmd` | Acknowledges `commandId` with `accepted` / `reason` |
| `/ridehud/v1/sync` | `MessageClient` | Phone -> Watch | Response to `REQUEST_SYNC` | Full current session + maneuver snapshot, plus the latest `tokens` and `corridor` when known |

## 2. Capabilities and Manifest Configuration

- **Capabilities (`res/values/wear.xml`)**:
  - `:app` advertises `ridehud_phone_v1`.
  - `:wear` advertises `ridehud_watch_v1`.
  - Both sides discover peers via `CapabilityClient.getCapability(..., FILTER_REACHABLE)` and observe `CAPABILITY_CHANGED`. Never assume only one node is connected; prefer the nearby (`isNearby`) reachable node advertising the matching versioned capability.
  - GMS capability replication can lag on emulators and right after install, so the phone falls back to `NodeClient.connectedNodes` (nearby first) for `/ridehud/v1/nav` messages. The Settings watch card shows such a node as "Paired" rather than "Connected" until the `ridehud_watch_v1` capability is visible.
- **Watch manifest (`wear/src/main/AndroidManifest.xml`)**:
  - Set `com.google.android.wearable.standalone` to `false`.
  - Bind `DataLayerListenerService` with `DATA_CHANGED`, `MESSAGE_RECEIVED`, and `CAPABILITY_CHANGED` intent filters using `android:scheme="wear"`, `android:host="*"`, and `android:pathPrefix="/ridehud/v1/"` (do not use glob wildcards like `/ridehud/*`).
  - While the watch HUD or watch foreground service is active, prefer lifecycle-bound `MessageClient.OnMessageReceivedListener` / `DataClient.OnDataChangedListener` registration to minimize cold service wakeups. Always copy/freeze `DataEventBuffer` data before dispatching off the callback thread.

## 3. Serialization and Versioning

- **Format**: `kotlinx.serialization` compact JSON (`Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }`) for v1 simplicity, small payload footprint (~200-300 bytes per tick), and readable `adb logcat` diagnostics. Revisit Protobuf/CBOR only if hardware profiling shows serialization or BLE payload bottlenecks.
- **Version safety**: Every envelope carries `protocolVersion: Int = 1`. Unknown enum values (such as a future maneuver type) must deserialize safely to an `UNKNOWN` fallback rather than throwing. Maintain golden JSON fixture tests in `:core:protocol`.
- **Module purity**: `:core:protocol` uses plain enums (`ThemeId`, `RiderProfile`, `WatchHudStyle`, `CorridorRoadClass`, ...), `#RRGGBB` hex strings for colors, and integer or encoded-string geometry only -- never Android `Color`, Compose types, or GMS Wearable types.
- **Additive rule**: New fields are always optional with a safe default, new enum values always have an `UNKNOWN` fallback, and nothing already on the wire is renamed or removed. A watch that predates a field simply ignores it; a phone that predates a field leaves it absent and the watch falls back (for example to the Turn-Only HUD when no pose or route arrives).

## 4. Wire Payloads

### 4.1 Live Navigation Tick (`/ridehud/v1/nav` and `/ridehud/v1/nav_snapshot`)

Every tick is self-contained so the watch can render without depending on earlier live messages:

```json
{
  "v": 1,
  "sid": "session-uuid",
  "rev": 2,
  "seq": 148,
  "ts": 1797672000000,
  "state": "NAVIGATING",
  "mid": "m-04",
  "mtype": "TURN_RIGHT",
  "mmod": "SHARP_RIGHT",
  "distM": 185,
  "road": "MG Road",
  "spdKmh": 46,
  "remM": 6420,
  "etaSec": 1797672620,
  "cue": "ADVANCE",
  "theme": "PHOSPHOR",
  "units": "METRIC",
  "lat": 13.058012,
  "lon": 80.254031,
  "hdg": 0,
  "legM": 1145
}
```

- `sid` (`sessionId`), `rev` (`routeRevision`), `seq` (`sequenceNumber`): Monotonically increasing ordering keys per session. The watch **must reject** messages with an older `sid` (once superseded by a newer `session`), lower `rev`, or `seq <= lastAppliedSeq` within the same `(sid, rev)` so a delayed `DataItem` can never resurrect an obsolete turn.
- `road`: Truncated on the phone (max 48 UTF-8 characters) to keep payloads bounded and legible on small watch screens.
- `cue`: Optional haptic cue stage computed on the phone (`NONE`, `ADVANCE`, `IMMINENT`, `OFF_ROUTE`, `ARRIVED`), deduplicated on the watch by `(sid, rev, mid, cue)`.
- `lat`, `lon` (optional): Rider pose quantized to 6 decimals (about 0.1 m) so identical fixes serialize identically. The watch keeps the previous pose of the same session when a tick omits it, so a GPS gap does not blank the radar.
- `hdg` (optional): Course over ground in whole degrees, normalized to `0..359` (359.7 rounds to 0). The Chase Radar is heading-up, so the map rotates by `-hdg`.
- `legM` (optional): Length in meters of the leg that ends at the current maneuver. The watch draws the next-turn perimeter bar as `1 - distM / legM`, clamped to `0..1`, and hides it when `legM` is absent or not positive.
- `mtype` values: `DEPART`, `TURN_LEFT`, `TURN_RIGHT`, `SLIGHT_LEFT`, `SLIGHT_RIGHT`, `SHARP_LEFT`, `SHARP_RIGHT`, `STRAIGHT`, `UTURN`, `MERGE`, `FORK`, `ROUNDABOUT`, `EXIT_ROUNDABOUT`, `ARRIVE`, with `UNKNOWN` as the decode fallback. `ARRIVE` also stands for a stop on the way: it is one when `remM - distM` is more than 30 (`arrivesAtStop`).

### 4.2 Watch Commands (`/ridehud/v1/cmd`)

All commands are idempotent and carry `commandId` (UUID):

- `SET_THEME(commandId, themeId, tid?)`: Absolute theme selection (never relative `CYCLE_THEME`, which double-advances on retry). When `tid` (a theme key from `/ridehud/v1/theme_tokens`, built-in or `CUSTOM_*`) is present and known to the phone it wins; otherwise the phone falls back to `themeId`. Unknown keys and `themeId` values of `UNKNOWN` or `CUSTOM` without a valid `tid` are rejected with `invalid_theme`.
- `STOP_NAV(commandId, sessionId)`: Stops only the specified `sessionId`; ignored if `sessionId` does not match the active phone session. Confirmation-guarded on the watch UI to prevent accidental gloved taps.
- `REQUEST_SYNC(commandId, knownSessionId, knownRevision)`: Requests `/ridehud/v1/sync` snapshot from the phone.
- `SET_HUD_STYLE(commandId, hud)`: Absolute HUD style (`CHASE_RADAR_2D`, `CHASE_RADAR_3D`, `TURN_ONLY`). The phone persists it and republishes `/ridehud/v1/settings`; a missing or `UNKNOWN` value is rejected with `invalid_hud_style`.
- `SET_PREFS(commandId, units?, haptics?, hazards?, freeRoam?)`: Bidirectional watch preference patch. Any subset of non-null fields is persisted on the phone (`RideHudPreferencesRepository`), echoed back via `/ridehud/v1/settings`, and starts or stops the phone `FREE_ROAM` session when `freeRoam` changes; an all-null payload is rejected with `empty_prefs`. When no ride is active, `SidecarStatePublisher` handles `SET_THEME`, `SET_HUD_STYLE`, `SET_PREFS`, and `REQUEST_SYNC` so watch preferences work while idle.

### 4.2.1 Free-Roam Watch Minimap (`SessionState.FREE_ROAM`)

When `freeRoam` is enabled without active route navigation, the phone runs `NavigationService` in `SessionState.FREE_ROAM` and streams 1 Hz rider pose + speed ticks on `/ridehud/v1/nav` alongside 250 m road corridors on `/ridehud/v1/corridor`, with no `/ridehud/v1/route` polyline or turn maneuvers. `SessionState.FREE_ROAM.isActiveSession()` is `true` so watch freshness and `WatchNavigationService` stay active, while `WatchFreshnessEvaluator` limits `allowHaptics` to `SessionState.NAVIGATING` in both `LIVE` and `DELAYED` states (suppressing turn haptics during `FREE_ROAM`, `OFF_ROUTE`, `REROUTING`, and `ARRIVED`). Older watch builds that do not recognize `FREE_ROAM` decode it to `SessionState.UNKNOWN`, which is non-active and falls back to the idle ready screen with haptics suppressed. If the phone cannot start the foreground service (for example while backgrounded on Android 12+ or missing precise location), the phone rejects `SET_PREFS(freeRoam=true)` with `accepted=false` and republishes authoritative `/ridehud/v1/settings` so the watch reconciles back to off.

```json
{ "v": 1, "cid": "cmd-uuid", "type": "SET_THEME", "theme": "CUSTOM", "tid": "CUSTOM_DUSK_RUN", "ts": 1797672000000 }
```

The phone remains authoritative: the watch displays a subtle pending indicator until `/ridehud/v1/ack` or updated state arrives, and the phone deduplicates recently processed `commandId` values.

### 4.3 Route Polyline (`poly` on `/ridehud/v1/route`)

- Encoding: Google encoded-polyline algorithm, `lat,lon` order, precision 5 (about 1.1 m), implemented by `SidecarPolyline` in `:core:protocol`.
- Simplification: Douglas-Peucker in local meters starting at a 2 m tolerance, raised until the line fits `MAX_ROUTE_POLYLINE_POINTS` (1,500), which keeps the DataItem well under the 100 KB limit.
- The watch decodes it once per `(sid, rev)` into a local metric plane and draws the remaining route ribbon ahead of the rider. A route that arrives before its `session` is held as pending and applied when the matching session lands.

### 4.4 Corridor Geometry (`/ridehud/v1/corridor`)

The phone reads the active `.pmtiles` region (Protomaps v4 vector tiles), clips features to a 700 m radius around the rider, and sends compact geometry so the watch never parses MVT or MapLibre tiles:

```json
{
  "v": 1,
  "sid": "session-uuid",
  "seq": 3,
  "lat": 13.0580,
  "lon": 80.2540,
  "r": 700,
  "roads": [{ "c": "MAJOR", "p": "<encoded meter pairs>" }],
  "water": ["<encoded meter ring>"],
  "bldg": [{ "p": "<encoded meter ring>", "h": 12 }],
  "haz": "<encoded meter points>",
  "ts": 1797672000000
}
```

- Coordinates: Every `p`, `water` ring and `haz` string is an encoded-polyline stream of integer `(east, north)` meter pairs relative to the corridor origin `lat,lon`, delta-encoded per component. Malformed strings decode to an empty array instead of throwing on the watch render path.
- Road classes (`c`): `MAJOR` (highway, major_road), `MEDIUM` (major_road whose `kind_detail` is secondary or tertiary, including `_link`, because Protomaps v4 emits no medium_road kind; a legacy medium_road kind also maps here), `MINOR` (minor_road, other), `PATH` (path), with `UNKNOWN` as the decode fallback. Roads are listed minor-first so a painter's-order renderer draws major roads on top.
- Buildings: Footprint ring plus height `h` in meters (default 8, clamped to 3..250), capped at 260 buildings nearest the rider. The watch extrudes them in the 3D chase camera and sorts them far-to-near (painter's algorithm).
- Hazards: Point features of kind `speed_camera`, `traffic_signals`, `level_crossing` or `railway_crossing`. The watch draws them only when `settings.hazards` is true.
- Budget: Until the JSON fits `MAX_CORRIDOR_PAYLOAD_BYTES` (48,000) the phone drops, farthest or smallest first, buildings, then paths, minor roads, water, medium roads, major roads, and finally hazards. If it still cannot fit, no corridor is sent and the watch keeps drawing the route ribbon alone.
- Refresh: A new corridor (`seq` + 1) is sent once the rider is 250 m from the last origin. The watch accepts a corridor only for the active `sid` and holds an early one as pending, like the route.

### 4.5 Theme Tokens (`/ridehud/v1/theme_tokens`)

```json
{
  "v": 1,
  "active": "PHOSPHOR",
  "tokens": {
    "id": "PHOSPHOR", "label": "Phosphor", "inspo": "Green CRT Terminal Glow",
    "hud": "#39FF14", "bg": "#000000",
    "major": { "c": "#39FF14", "w": 4.5, "o": 1.0 },
    "med": { "c": "#15803D", "w": 2.6, "o": 1.0 },
    "minor": { "c": "#0C2B17", "w": 1.4, "o": 1.0 },
    "glow": { "c": "#39FF14", "w": 5.6, "o": 1.0 },
    "route": { "c": "#FFFFFF", "w": 5.6, "o": 1.0 },
    "water": { "c": "#03150B", "w": 1.0, "o": 1.0 },
    "bldg": { "c": "#0B120E", "w": 1.0, "o": 1.0 },
    "labels": { "c": "#D1FAE5", "w": 1.0, "o": 0.8 },
    "bike": { "c": "#22D3EE", "w": 2.4, "o": 1.0 },
    "haz": { "c": "#FF6B00", "w": 1.0, "o": 1.0 }
  },
  "themes": [ "...every built-in theme, then saved CUSTOM_* themes..." ],
  "ts": 1797672000000
}
```

- Layer tokens: Each of the 10 layers (`major`, `med`, `minor`, `glow`, `route`, `water`, `bldg`, `labels`, `bike`, `haz`) carries color `c` (`#RRGGBB`), width `w` and opacity `o`; together with `hud` (HUD accent) and `bg` (background) they are the 12 per-layer tokens edited in the phone Theme Studio. The exact built-in values live in `ThemeCatalog` and the JSON above is illustrative.
- Sanitizing: Receivers call `ThemeTokens.sanitized()`, which replaces invalid hex colors with the fallback theme's color, clamps `w` to `0.1..12` and `o` to `0..1`, and trims `id` to 40 and `label` / `inspo` to 32 characters.
- Built-in keys: `DUSK_SLATE` (Dusk Slate), `PHOSPHOR` (Phosphor, the default), `VOLTAGE` (Voltage), `SYNTHWAVE` (Synthwave), `WIREFRAME` (Wireframe), `PIT_LANE` (Pit Lane), `LAPIS` (Lapis), `DEEP_SWEEP` (Deep Sweep), `WET_ASPHALT` (Wet Asphalt), `MOONLESS` (Moonless). Keys equal the `ThemeId` enum names, so older peers that only understand `theme` on ticks and settings still render a matching built-in. Peers decode unrecognized wire keys as `UNKNOWN`. Saved keys outside the catalog fall back to `PHOSPHOR`. Update the phone and watch together to keep their catalogs in sync. Phone-first map themes (`ATLAS_DAY`, `ATLAS_NIGHT`) also exist in `ThemeCatalog.PHONE_BUILT_IN` for the independent phone map renderer while `ThemeCatalog.BUILT_IN` preserves the 10 OLED watch themes.
- Custom keys: Saved custom themes use `CUSTOM_<SLUG>` (rider name upper-cased, non-alphanumerics folded to `_`, at most 24 characters, for example `CUSTOM_DUSK_RUN`); colours an older phone app edited without saving use the key `CUSTOM`, and a name whose slug is taken or empty gets a number. Both map to `ThemeId.CUSTOM` on ticks and settings, so a peer without theme tokens keeps its current colors.
- The watch shows `themes` in its theme switcher and sends `SET_THEME` with `tid`; the phone applies it and republishes this path. The watch keeps its theme until that answer arrives.

### 4.6 Riders of a group (`/ridehud/v1/riders`)

```json
{
  "v": 1,
  "sid": "session-uuid",
  "seq": 7,
  "col": false,
  "r": [{ "n": 3, "lat": 13.058012, "lon": 80.254031, "m": "J", "hdg": 90, "old": false }]
}
```

- `sid`, `seq`: The session of the ticks, and a count of its own. The watch ignores another session and a `seq` that is not higher than the last one. After a lost message the next tick brings everybody again, so `REQUEST_SYNC` does not carry them.
- `r`: All the others with a known place, at most 19. An empty list takes them off the watch, and is sent once.
- `n`: The number of the rider in the ride, which tells them apart. `m`: An initial, never a name; absent for a dot. `hdg`: Only when the rider chose the look with a direction. `old`: The place is old. `col`: One color for each rider, by `n`.
- The watch draws everybody as old after 5.5 seconds without a message (`RIDERS_OLD_MS`) and removes them after 7 (`RIDERS_GONE_MS`), also while ticks still come.
- Neither side writes a place to a log: the payloads print only their name, and the watch leaves out the error of a message that it cannot read.

## 5. Heartbeat, Freshness, and Failure State Machine

Never subtract `ts` generated on the phone from the watch's wall clock (device clocks can skew). Measure freshness exclusively using the **watch's monotonic `SystemClock.elapsedRealtime()`** at packet receipt:

- **Heartbeat**: While `state` is `NAVIGATING`, `OFF_ROUTE`, or `REROUTING`, the phone sends `/ridehud/v1/nav` at least every **2.5 seconds** even when speed and distance are unchanged (for example, stopped at a traffic light or cruising on a long straight road). It only fills silence: 2.5 seconds after the last tick, never between two new positions, because repeating an old position would make the watch's countdown jump back.
- **Watch freshness states**:
  - `LIVE`: Valid tick received within `<= 4s` on the watch monotonic clock; local distance countdown may interpolate smoothly using `spdKmh` between ticks. A tick for the same turn that is only a little behind the countdown (at most 4s of riding) holds the shown distance until the rider catches up, so it never counts back up.
  - `DELAYED`: `4s < age <= 7s` (or `CapabilityClient` node still reachable with missed tick): freeze distance interpolation and show subtle latency warning.
  - `STALE` / `DISCONNECTED`: `age > 7s` or reachable phone node lost:
    1. Immediately suppress all turn haptics.
    2. Show `Reconnecting...` in Neon Red/Orange.
    3. Stop displaying distance as live and visually dim the last maneuver; after an additional bounded grace window (e.g. `15s` total age), clear actionable turn instructions so a moving rider is never guided by a passed junction.
    4. On node reconnect, send `REQUEST_SYNC` and converge strictly to the phone's authoritative `/ridehud/v1/session` + `/ridehud/v1/nav_snapshot`.
  - `GPS_UNAVAILABLE`: Reported explicitly by the phone when location accuracy degrades, or in the heartbeat once no position has come for 30 s (with speed 0; a `FREE_ROAM` heartbeat keeps its state and only drops the speed); watch displays `GPS lost` without firing haptics.
  - `OFF_ROUTE` / `REROUTING`: Reported by the phone; if offline, displays `Off route - waiting for signal` and suspends obsolete maneuver instructions.
- **Chase Radar under degraded freshness**: The next-turn perimeter bar is drawn only while `LIVE`. The radar map dims when guidance is dimmed (stale or disconnected), when GPS is lost, or when the rider is off route, and once the 15 s grace window passes the radar is replaced by a signal-lost screen so a stale map never guides a moving rider.
