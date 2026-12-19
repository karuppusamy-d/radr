# Sidecar Phone-to-Watch Protocol Specification (v1)

Status: Approved baseline (2026-12-19, validated via multi-model council review).

All wire DTOs, path constants, capability names, and serialization codecs defined here live in the pure Kotlin/JVM `:core:protocol` Gradle module shared by `:app` and `:wear`.

## 1. Transport Split (Wearable Data Layer)

Do **not** stream 1 Hz navigation updates over `DataClient`. `DataClient` persists every write to SQLite on both devices, replicates asynchronously, and wakes `WearableListenerService`, causing flash churn, BLE lag, and battery drain. Split traffic by durability:

| Path | Transport | Direction | Trigger / Cadence | Notes |
|---|---|---|---|---|
| `/radr/v1/route` | `DataClient` (`setUrgent()`) | Phone -> Watch | Route start or reroute only | Route metadata (`routeId`, `routeRevision`, `destinationLabel`, `riderProfile`, `totalDistanceMeters`); keep well under 100 KB limit |
| `/radr/v1/session` | `DataClient` (`setUrgent()`) | Phone -> Watch | Session lifecycle transition | Authoritative state (`IDLE`, `NAVIGATING`, `OFF_ROUTE`, `REROUTING`, `ARRIVED`) and active `sessionId` |
| `/radr/v1/nav_snapshot` | `DataClient` (`setUrgent()`) | Phone -> Watch | Maneuver change or state change only | Low-rate recovery snapshot so a reconnecting or restarted watch immediately renders current turn without waiting |
| `/radr/v1/settings` | `DataClient` | Phone -> Watch | User changes theme, units, or haptic prefs | Durable preferences (`themeId`, `unitSystem`, `hapticsEnabled`) |
| `/radr/v1/nav` | `MessageClient` | Phone -> Watch | Adaptive during `NAVIGATING`: up to 1 Hz on change, plus mandatory 2-3s heartbeat when unchanged | Ephemeral, self-contained live maneuver + progress tick sent to the watch node discovered via `CapabilityClient` |
| `/radr/v1/cmd` | `MessageClient` | Watch -> Phone | User tap on watch | Idempotent commands (`SET_THEME`, `STOP_NAV`, `REQUEST_SYNC`) |
| `/radr/v1/ack` | `MessageClient` | Phone -> Watch | Immediately after handling `/radr/v1/cmd` | Acknowledges `commandId` with `accepted` / `reason` |
| `/radr/v1/sync` | `MessageClient` | Phone -> Watch | Response to `REQUEST_SYNC` | Full current session + maneuver snapshot |

## 2. Capabilities and Manifest Configuration

- **Capabilities (`res/values/wear.xml`)**:
  - `:app` advertises `radr_phone_v1`.
  - `:wear` advertises `radr_watch_v1`.
  - Both sides discover peers via `CapabilityClient.getCapability(..., FILTER_REACHABLE)` and observe `CAPABILITY_CHANGED`. Never assume only one node is connected; prefer the nearby (`isNearby`) reachable node advertising the matching versioned capability.
- **Watch manifest (`wear/src/main/AndroidManifest.xml`)**:
  - Set `com.google.android.wearable.standalone` to `false`.
  - Bind `DataLayerListenerService` with `DATA_CHANGED`, `MESSAGE_RECEIVED`, and `CAPABILITY_CHANGED` intent filters using `android:scheme="wear"`, `android:host="*"`, and `android:pathPrefix="/radr/v1/"` (do not use glob wildcards like `/radr/*`).
  - While the watch HUD or watch foreground service is active, prefer lifecycle-bound `MessageClient.OnMessageReceivedListener` / `DataClient.OnDataChangedListener` registration to minimize cold service wakeups. Always copy/freeze `DataEventBuffer` data before dispatching off the callback thread.

## 3. Serialization and Versioning

- **Format**: `kotlinx.serialization` compact JSON (`Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }`) for v1 simplicity, small payload footprint (~200-300 bytes per tick), and readable `adb logcat` diagnostics. Revisit Protobuf/CBOR only if hardware profiling shows serialization or BLE payload bottlenecks.
- **Version safety**: Every envelope carries `protocolVersion: Int = 1`. Unknown enum values (such as a future maneuver type) must deserialize safely to an `UNKNOWN` fallback rather than throwing. Maintain golden JSON fixture tests in `:core:protocol`.
- **Module purity**: `:core:protocol` uses `ThemeId` (`GREEN_CRT`, `VECTOR`, `RACE_TRACK`) and `RiderProfile` (`MOTORCYCLE`, `BICYCLE`) enums only -- never Android `Color`, Compose types, or GMS Wearable types.

## 4. Wire Payloads

### 4.1 Live Navigation Tick (`/radr/v1/nav` and `/radr/v1/nav_snapshot`)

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
  "theme": "GREEN_CRT",
  "units": "METRIC"
}
```

- `sid` (`sessionId`), `rev` (`routeRevision`), `seq` (`sequenceNumber`): Monotonically increasing ordering keys per session. The watch **must reject** messages with an older `sid` (once superseded by a newer `session`), lower `rev`, or `seq <= lastAppliedSeq` within the same `(sid, rev)` so a delayed `DataItem` can never resurrect an obsolete turn.
- `road`: Truncated on the phone (max 48 UTF-8 characters) to keep payloads bounded and legible on small watch screens.
- `cue`: Optional haptic cue stage computed on the phone (`NONE`, `ADVANCE`, `IMMINENT`, `OFF_ROUTE`, `ARRIVED`), deduplicated on the watch by `(sid, rev, mid, cue)`.

### 4.2 Watch Commands (`/radr/v1/cmd`)

All commands are idempotent and carry `commandId` (UUID):

- `SET_THEME(commandId, themeId)`: Absolute theme selection (never relative `CYCLE_THEME`, which double-advances on retry).
- `STOP_NAV(commandId, sessionId)`: Stops only the specified `sessionId`; ignored if `sessionId` does not match the active phone session. Confirmation-guarded on the watch UI to prevent accidental gloved taps.
- `REQUEST_SYNC(commandId, knownSessionId, knownRevision)`: Requests `/radr/v1/sync` snapshot from the phone.

The phone remains authoritative: the watch displays a subtle pending indicator until `/radr/v1/ack` or updated state arrives, and the phone deduplicates recently processed `commandId` values.

## 5. Heartbeat, Freshness, and Failure State Machine

Never subtract `ts` generated on the phone from the watch's wall clock (device clocks can skew). Measure freshness exclusively using the **watch's monotonic `SystemClock.elapsedRealtime()`** at packet receipt:

- **Heartbeat**: While `state` is `NAVIGATING`, `OFF_ROUTE`, or `REROUTING`, the phone sends `/radr/v1/nav` at least every **2.5 seconds** even when speed and distance are unchanged (for example, stopped at a traffic light or cruising on a long straight road).
- **Watch freshness states**:
  - `LIVE`: Valid tick received within `<= 4s` on the watch monotonic clock; local distance countdown may interpolate smoothly using `spdKmh` between ticks.
  - `DELAYED`: `4s < age <= 7s` (or `CapabilityClient` node still reachable with missed tick): freeze distance interpolation and show subtle latency warning.
  - `STALE` / `DISCONNECTED`: `age > 7s` or reachable phone node lost:
    1. Immediately suppress all turn haptics.
    2. Show `Reconnecting...` in Neon Red/Orange.
    3. Stop displaying distance as live and visually dim the last maneuver; after an additional bounded grace window (e.g. `15s` total age), clear actionable turn instructions so a moving rider is never guided by a passed junction.
    4. On node reconnect, send `REQUEST_SYNC` and converge strictly to the phone's authoritative `/radr/v1/session` + `/radr/v1/nav_snapshot`.
  - `GPS_UNAVAILABLE`: Reported explicitly by the phone when location accuracy degrades or GPS fix is lost; watch displays `GPS lost` without firing haptics.
  - `OFF_ROUTE` / `REROUTING`: Reported by the phone; if offline, displays `Off route - waiting for signal` and suspends obsolete maneuver instructions.
