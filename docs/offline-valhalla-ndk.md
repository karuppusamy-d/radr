# Offline Valhalla NDK, SQLite FTS5 Search, and Zstd Decompression

The `:offline-valhalla` Android library module packages on-device Valhalla turn-by-turn routing, bundled SQLite FTS5 place search, and atomic Zstandard archive decompression for RideHud's offline region packs.

## 1. Module Overview and Zero Play Services Guarantee

`:offline-valhalla` (`net.techbuz.ridehud.offline.valhalla`) is an Android library module (`minSdk 25`, `compileSdk 37.2`, Java 11 bytecode) built with Gradle `9.9.4`, Android Gradle Plugin `9.5.3`, and Kotlin `2.5.0`.

Runtime dependencies are intentionally minimal and carry zero Google Play Services (`com.google.android.gms`) or Play-specific artifacts, so the module runs identically on AOSP, GrapheneOS, LineageOS, microG, and fully offline devices:

| Dependency | Version | Scope | Role |
|---|---|---|---|
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` | `1.11.0` | `implementation` | Structured concurrency, cancellation, and IO dispatchers |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | `1.13.0` | `implementation` | Valhalla config overlays and `/route` request serialization |
| `androidx.sqlite:sqlite` | `2.7.1` | `api` | Cross-platform `SQLiteDriver` contract exposed by `SqlitePlaceSearch` |
| `androidx.sqlite:sqlite-bundled` | `2.7.1` | `implementation` | Self-contained SQLite with FTS5 (`libsqliteJni.so`), consistent across Android API 25+ |
| `androidx.sqlite:sqlite-bundled-jvm` | `2.7.1` | `testImplementation` | Host-JVM SQLite binaries so FTS5 unit tests run without a device |
| `com.github.luben:zstd-jni` | `1.6.0-2` | `implementation` (`.aar`), `testImplementation` (`.jar`) | Streaming Zstandard decompression for `.tar.zst` and `.sqlite.zst` region packs |

## 2. NDK Build Setup and Pinned Toolchain

All native versions, ABIs, URLs, commits, and SHA-256 checksums live in one file, [versions.properties](../offline-valhalla/native/versions.properties), read by both [build.gradle.kts](../offline-valhalla/build.gradle.kts) and [build-android-deps.sh](../offline-valhalla/native/build-android-deps.sh):

| Component | Pinned Version / Target | Source Pin |
|---|---|---|
| Android NDK | `28.2.13676358` | `ndkVersion` |
| CMake | `3.31.6` | `cmakeVersion` |
| Android platform | `android-25` (`minSdk 25`) | `androidPlatform` |
| Target ABIs | `arm64-v8a`, `armeabi-v7a`, `x86_64` | `abis` (32-bit `x86` is omitted; `ValhallaNativeEngine.isAvailable` reports `false` there) |
| Valhalla | `3.9.3` | Commit `5c7f918e61306521d79cc4496d40c19c5305fa4b` |
| Protobuf | `3.21.12` (`libprotobuf-lite.a`) | SHA-256 `4eab9b524aa5913c6fffb20b2a8abf5ef7f95a80bc0701f3a6dbb4c607f73460` |
| Boost (headers only) | `1.93.0` | SHA-256 `1baff5ff15cf3a36b09711761b2487bab4ad8a32b752419e60ea0c99ee04320f` |

Protobuf `3.21.12` is pinned as the last release without Abseil (matching Valhalla's own Docker runtime), and only the runtime Valhalla submodules are checked out (`third_party/rapidjson`, `third_party/date`, `third_party/tz`, `third_party/unordered_dense`, `third_party/cpp-statsd-client`, `third_party/vtzero`, `third_party/protozero`, `third_party/flatbush`).

### Prebuilt scripts and cache sharing

- [build-android-deps.sh](../offline-valhalla/native/build-android-deps.sh) (wrapped by `./gradlew :offline-valhalla:buildValhallaPrebuilts`) verifies archive checksums, applies any patches in `offline-valhalla/native/patches/valhalla/*.patch`, compiles a host `protoc` (injected during cross-compilation via [host-protoc.cmake](../offline-valhalla/native/cmake/host-protoc.cmake)), and cross-compiles `libprotobuf-lite.a` and `libvalhalla.a` for each ABI with `-DANDROID_STL=c++_static`, `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`, `-ffunction-sections -fdata-sections -fvisibility=hidden -fvisibility-inlines-hidden`, `-O2 -DNDEBUG -g0`, `ENABLE_TOOLS=OFF`, `ENABLE_DATA_TOOLS=OFF`, `ENABLE_SERVICES=OFF`, `ENABLE_HTTP=OFF`, `ENABLE_GEOTIFF=OFF`, `ENABLE_LZ4=OFF`, and `LOGGING_LEVEL=WARN`. It generates a minimal `zlib.pc` pointing at the NDK sysroot `-lz`.
- [generate-config-template.sh](../offline-valhalla/native/generate-config-template.sh) runs `python3 -I` on the pinned Valhalla `scripts/valhalla_build_config` to regenerate `offline-valhalla/src/main/resources/net/techbuz/ridehud/offline/valhalla/valhalla-defaults.json` whenever `valhallaVersion` changes.
- [build-smoke-tiles.sh](../offline-valhalla/native/build-smoke-tiles.sh) builds the deterministic 1,085-byte test fixture `offline-valhalla/src/androidTest/assets/smoke/valhalla_tiles.tar.zst` (decompressed `valhalla_tiles.tar` is 20,480 bytes, SHA-256 `e2d40eba6139421216cf59cd84684383436afa760a25be75a14e8494f5831e9b`) via `uv` (`osmium` 4.2.0), the locally cached `ghcr.io/valhalla/valhalla:3.9.3` Docker image, and host `zstd`.
- Prebuilt static archives are git-ignored and default to `offline-valhalla/native/prebuilt`. Multiple git worktrees can share one prebuilt cache by setting `-Pridehud.valhalla.prebuiltDir=<dir>` or the `RIDEHUD_VALHALLA_PREBUILT_DIR` environment variable (`RIDEHUD_VALHALLA_WORK_DIR` and `JOBS` tune the build script).

### Gradle native modes (`-Pridehud.valhalla.native`)

- `auto` (default): enables CMake and compiles `libridehud_valhalla.so` for whichever supported ABIs have `libvalhalla.a` present; skips native compilation when no prebuilts exist.
- `off`: compiles Kotlin code only, omitting `externalNativeBuild`.
- `required`: fails Gradle configuration unless every ABI listed in `versions.properties` (`arm64-v8a`, `armeabi-v7a`, `x86_64`) has prebuilts present; required for CI and release builds.

## 3. JNI and C++ Contract

The JNI bridge consists of [ValhallaJni.kt](../offline-valhalla/src/main/java/net/techbuz/ridehud/offline/valhalla/ValhallaJni.kt), [ridehud_valhalla_jni.cpp](../offline-valhalla/src/main/cpp/ridehud_valhalla_jni.cpp), and [CMakeLists.txt](../offline-valhalla/src/main/cpp/CMakeLists.txt) (C++20).

- **Symbol binding and visibility**: `ValhallaJni` is an `internal object` whose `@JvmStatic external` methods (`nativeCreate`, `nativeRoute`, `nativeStatus`, `nativeInterrupt`, `nativeDestroy`, `nativeVersion`) remain public so Kotlin does not mangle their JNI names. [consumer-rules.pro](../offline-valhalla/consumer-rules.pro) preserves `ValhallaJni` native method names and `ValhallaNativeException.<init>(int, int, byte[])` under R8 minification.
- **UTF-8 `ByteArray` wire boundary**: configuration JSON, route/status requests, responses, and exception messages cross JNI as raw UTF-8 `ByteArray` (`jbyteArray`) rather than `String` (`jstring`). JNI `NewStringUTF` expects Modified UTF-8 and rejects non-BMP Unicode code points that appear in place names and road labels. `to_bytes` checks against `std::numeric_limits<jsize>::max()` (throwing `OutOfMemoryError` on overflow) and checks `env->ExceptionCheck()` after `SetByteArrayRegion`.
- **Error mapping and negative `CODE_*` constants**: C++ wraps every JNI call in `guarded(...)`, translating `valhalla::valhalla_exception_t` (preserving Valhalla's `code` and `http_code`), `interrupted_error` (`kCodeInterrupted = -2`, HTTP `499`), `std::bad_alloc` and other C++ exceptions (`kCodeNativeFailure = -1`, HTTP `500`), and closed/null handles (`kCodeInvalidHandle = -3` / `ValhallaNativeException.CODE_CLOSED`, HTTP `500`) into `ValhallaNativeException` via constructor `(II[B)V`. `to_bytes` and `throw_engine_error` accept `std::string_view` to avoid extra allocations inside `std::bad_alloc` handling, and `throw_engine_error` returns immediately if `GetMethodID` fails.
- **Cooperative interrupt lifetime**: the C++ `Engine` struct owns `valhalla::tyr::actor_t actor(config, reader, /*auto_cleanup=*/true)`, `std::atomic<bool> interrupted{false}`, and `const std::function<void()> interrupt`. Because Valhalla workers retain a pointer to the interrupt callback between requests, the `std::function` lives for the entire lifetime of `Engine`. `nativeRoute` and `nativeStatus` clear `interrupted` before invoking the actor; `nativeInterrupt` sets it atomically from any thread without waiting on `callLock` (synchronized against `close()` via `handleLock` in Kotlin).
- **Linker flags**: `libridehud_valhalla.so` compiles with `-fvisibility=hidden -fvisibility-inlines-hidden -ffunction-sections -fdata-sections` and links `valhalla_static`, `protobuf_lite_static`, `z`, and Android `log` (with `c++_static`, needed by protobuf-lite and Valhalla `__android_log_*` calls) using `-Wl,-z,max-page-size=16384` (for all ABIs including `armeabi-v7a`), `-Wl,--gc-sections`, `-Wl,--exclude-libs,ALL`, and `-Wl,--no-undefined`.

## 4. Kotlin Routing and `:app` Adapter Contract

### Core `:offline-valhalla` classes

- **`ValhallaNativeEngine`** ([ValhallaEngine.kt](../offline-valhalla/src/main/java/net/techbuz/ridehud/offline/valhalla/ValhallaEngine.kt)): loads `libridehud_valhalla.so` lazily, exposes `isAvailable`, `unavailableReason`, `valhallaVersion()`, and `open(configJson)`. Serializes `route` and `status` under `callLock` while keeping `interrupt` and `close` coordinated under `handleLock` so cancellation never blocks behind an active route search.
- **`OfflineValhallaRouter`** ([OfflineValhallaRouter.kt](../offline-valhalla/src/main/java/net/techbuz/ridehud/offline/valhalla/OfflineValhallaRouter.kt)): maintains one open `ValhallaEngine` per tile fingerprint (`absolutePath|length|lastModified`), closes and reloads automatically when a tile extract is replaced in place, guards publication against concurrent `close()` via a `stateEpoch` counter, serializes calls through a coroutine `Mutex` on `Dispatchers.IO`, registers `engine.interrupt()` with `job.invokeOnCompletion(onCancelling = true)` so cancellation stops Valhalla even on single-threaded or saturated dispatchers, ends each call under a small lock so that a late interrupt never reaches the next one, and converts native failures into `OfflineRoutingException`. Verbose `/status` tile fields (`has_tiles`, `bbox`) require `service_limits.status.allow_verbose = true`, left off by default because Valhalla 3.9.3 caches the first verbose tile scan statically.
- **`ValhallaConfig` and `ValhallaTileSource`** ([ValhallaConfig.kt](../offline-valhalla/src/main/java/net/techbuz/ridehud/offline/valhalla/ValhallaConfig.kt)): accepts a memory-mapped `valhalla_tiles.tar` (`ValhallaTileSource.extract`) or an unpacked directory (`ValhallaTileSource.directory`), loading `/net/techbuz/ridehud/offline/valhalla/valhalla-defaults.json` by absolute classpath path (safe under R8 class repackaging) and overlaying phone-sized limits: `tileCacheBytes = 64 MiB`, `reservedLabels = 100_000` (validated `1..(Int.MAX_VALUE / 4)`, scaled 2x for `astar`, 4x for `dijkstras`, 2x for `bidir_dijkstras`), `thor.clear_reserved_memory = true`, optional finite positive `maxRouteDistanceMeters`, and empty strings for unused server/build-time paths (`traffic_extract`, `admin`, `landmarks`, `timezone`, `transit_dir`, `transit_feeds_dir`, `additional_data.elevation`).
- **`ValhallaRouteRequest` and costing options** ([ValhallaRouteRequest.kt](../offline-valhalla/src/main/java/net/techbuz/ridehud/offline/valhalla/ValhallaRouteRequest.kt)): serializes two-point `/route` requests with `ValhallaCosting.MOTORCYCLE` (`"motorcycle"`) or `ValhallaCosting.BICYCLE` (`"bicycle"`), optional `originHeadingDegrees` normalized via `((roundToInt() % 360) + 360) % 360` on the origin location only, optional `headingToleranceDegrees` (`0..180`), and typed `MotorcycleCostingOptions` (`useHighways`, `useTolls`, `useTrails`, `useTracks`, `useFerry`, `useLivingStreets`, `excludeUnpaved`, `shortest`, `topSpeedKmh`, plus `RideStyle.FASTEST`, `BALANCED`, and `CURVY` presets) or `BicycleCostingOptions` (`bicycleType`, `cyclingSpeedKmh`, `useRoads`, `useHills`, `avoidBadSurfaces`, `useFerry`, `useLivingStreets`, `shortest`). With no costing options set, the request wire JSON matches `ValhallaRouteCodec.buildRequestJson`.

### Error code mapping (`OfflineRoutingException`)

| Valhalla / Native Code | Kotlin Exception Type | Meaning and Caller Action |
|---|---|---|
| Load error / missing ABI | `OfflineRoutingException.EngineUnavailable` | `libridehud_valhalla.so` is absent on this build or ABI; fall back to another router |
| Missing or empty tile source | `OfflineRoutingException.TilesNotInstalled` | No tiles installed for the active region |
| `open()` failure on existing tiles | `OfflineRoutingException.TilesUnreadable` | The graph reader found no tiles in the extract or directory, or initialization failed |
| `171` | `OfflineRoutingException.NoRoadNearLocation` | Origin or destination is too far from a road usable by the profile |
| `170`, `441`, `442` | `OfflineRoutingException.NoRoute` | Points snap to roads but no valid path connects them |
| `154`, `166` | `OfflineRoutingException.TooFar` | Trip exceeds Valhalla's `service_limits.<costing>.max_distance` |
| `100..169` (other than `154`, `166`) | `OfflineRoutingException.InvalidRequest` | Malformed request payload (caller bug) |
| `-2` (`CODE_INTERRUPTED`) | `kotlinx.coroutines.CancellationException` | Propagated as structured coroutine cancellation, never wrapped in `Result.failure` |
| `-1`, `-3`, or other codes | `OfflineRoutingException.EngineFailure` | Native failure, closed handle, or unmapped Valhalla error |

### `:app` routing adapter (`ValhallaNativeRoutingProvider`)

[ValhallaNativeRoutingProvider.kt](../app/src/main/java/net/techbuz/ridehud/data/navigation/ValhallaNativeRoutingProvider.kt) implements `RoutingProvider` by mapping `RiderProfile.BICYCLE` to `ValhallaCosting.BICYCLE` (with `bicycleOptions()`) and `RiderProfile.MOTORCYCLE` / `RiderProfile.UNKNOWN` to `ValhallaCosting.MOTORCYCLE` (with `motorcycleOptions()`), delegating to `OfflineValhallaRouter.route(request)`, and parsing the returned Valhalla JSON through `ValhallaRouteCodec.parseValhallaResponse`. Because the parsed `NavigationRoute` uses the exact same codec as `StadiaValhallaRoutingProvider`, Ferrostar and the Wear OS Sidecar HUD consume offline Valhalla routes identically without any downstream protocol changes.

## 5. SQLite FTS5 and R-Tree `places.sqlite` v1 Schema Contract

The schema in [places-v1.sql](../offline-valhalla/schema/places-v1.sql) is a verbatim copy of Milestone 2's [places.sql](../tools/region-builder/schemas/places.sql), keeping `tools/region-builder/` (writer) and `SqlitePlaceSearch` (reader) locked to one contract.

### Schema requirements (`PlacesSchema.SCHEMA_VERSION = 1`, `APPLICATION_ID = 1380009042`)

- `PRAGMA application_id = 1380009042;` (`"RADR"` in ASCII) is checked first on open; any other value fails with `PlaceSearchException.InvalidDatabase`.
- `PRAGMA user_version = 1;` is checked second on open; any other version fails with `PlaceSearchException.UnsupportedSchema(found)`.
- `meta` (`WITHOUT ROWID`, `key TEXT PRIMARY KEY NOT NULL`, `value TEXT NOT NULL`) stores build metadata: `schema_version`, `region_id`, `build_id`, `osm_timestamp`, `generator`, `tokenizer`, `sqlite_version`, `row_count`, `bbox`, `name_languages`, and `categories_version`.
- `categories` (`WITHOUT ROWID`, `category TEXT PRIMARY KEY NOT NULL`, `label TEXT NOT NULL`, `keywords TEXT NOT NULL`) maps each search category to space-separated lowercase keywords that riders may type.
- `places` stores `id INTEGER PRIMARY KEY`, `name TEXT NOT NULL`, `name_en TEXT`, `alt_names TEXT` (delimited by `PlacesSchema.ALT_NAME_SEPARATOR = ";"`), `category TEXT NOT NULL`, `kind TEXT NOT NULL`, `lat REAL NOT NULL`, `lon REAL NOT NULL`, `importance REAL NOT NULL`, `context TEXT`, `is_generic_name INTEGER NOT NULL DEFAULT 0`, `osm_type TEXT NOT NULL CHECK (osm_type IN ('n', 'w', 'r'))`, and `osm_id INTEGER NOT NULL`. Index `places_lat_lon ON places (lat, lon)` backs spatial lookups when R-Tree is unavailable.
- `places_fts` is an external-content FTS5 virtual table (`content = 'places'`, `content_rowid = 'id'`) indexing `(name, name_en, alt_names)` with `tokenize = "unicode61 remove_diacritics 2 categories 'L* N* Co M*'"` and `prefix = '2 3'`. `category` is intentionally not an FTS column. Including `M*` keeps Tamil and other Indic combining vowel signs attached to their base letters instead of splitting words mid-syllable.
- `places_rtree` is an R-Tree virtual table `(id, min_lat, max_lat, min_lon, max_lon)` storing each place as a zero-size box. If `places_rtree` or the SQLite R-Tree module is absent at open time, `SqlitePlaceSearch` records `hasRtree = false` and falls back to `places_lat_lon`.

### Querying, ranking, category lookup, and errors

- **FTS5 autocomplete query**: `SearchText.matchExpression` splits NFC-normalized input into up to 6 `L* N* Co M*` tokens, escapes embedded quotes, and emits quoted prefix terms joined by spaces (for example `"Anna"* "nag"*`). `SqlitePlaceSearch` executes a `bm25(places_fts, 10.0, 10.0, 4.0)` query aligned with [places.py](../tools/region-builder/ridehud_region_builder/places.py) (`SEARCH_SQL`, pool size `max(200, 4 * limit)`), passing NFC-normalized single-spaced input as `:name` and guarding against `best.bm == 0.0`.
- **Ranking and deduplication** ([PlaceRanking.kt](../offline-valhalla/src/main/java/net/techbuz/ridehud/offline/valhalla/search/PlaceRanking.kt)): `nameMatch` is `1.0` when the Latin-diacritic-folded lowercase typed text equals `name`, `name_en`, or any `;`-delimited alt name, and `0.5` when it starts one (so `"ooty"` ranks `Udhagamandalam` above `"Gudallur-Ooty Road"`). FTS score is `0.30 * max(bmQuality, nameMatch) + 0.30 * nameMatch + 0.25 * importance + 0.15 * distTerm`, where `distTerm = 10.0 / (distKm + 10.0)` (`0.0` when `focus` is null). Split `street` rows sharing `(normalized name, kind)` collapse to the highest-scoring segment; non-street rows sharing `(normalized name, category)` within 250 m also collapse.
- **Category-keyword spatial lookup and `nearby()`**: `SqlitePlaceSearch` loads `categories.keywords` (excluding `settlement` and `street`) and merges it with built-in rider shorthand (`petrol`/`gas`/`diesel`/`bunk`/`fuel` -> `fuel`; `ev`/`charger`/`charging` -> `charging`; `mechanic`/`garage`/`repair`/`puncture` -> `vehicle_service`; `food`/`coffee`/`tea`/`chai`/`cafe`/`restaurant` -> `food`; `lodge`/`stay` -> `lodging`; `hotel` -> `lodging`, `food`; `restroom`/`toilet`/`toilets` -> `toilets`). When every query token matches a category keyword, `SqlitePlaceSearch` runs expanding spatial queries (10 km, 50 km, 250 km, with full-category fallback if needed) via `places_rtree` (falling back to `places_lat_lon`) and scores them with `0.35 + 0.10 * importance + 0.40 * distTerm` (or `0.35 + 0.25 * importance` without focus). `nearby(focus, radiusKm, category, limit)` uses the spatial index for a bounding box, then filters and orders by haversine distance before applying the limit. A bounded heap retains the nearest rows with ties broken by ID. Closing the search retires an active connection after its query finishes. The next call opens a fresh connection.
- **Exceptions and `:app` adapter**: `PlaceSearchException` distinguishes `NotInstalled`, `UnsupportedSchema(found)`, and `InvalidDatabase(path, cause)`. [SqliteGeocoder.kt](../app/src/main/java/net/techbuz/ridehud/data/navigation/SqliteGeocoder.kt) adapts `SqlitePlaceSearch` to the app `Geocoder` interface, short-circuiting queries under 2 trimmed characters to an empty list, mapping IDs as `sqlite:<id>`, formatting pure-ASCII subtitles from `category`/`kind`, `context`, `isGenericName`, and `distanceMeters` (for example `"Fuel - 1.2 km (offline)"`, `"City, Tamil Nadu - 12 km (offline)"`, `"Anna Nagar, Chennai - 0.2 km (offline)"` for generic POIs, `"Street, Chennai - 0.8 km (offline)"`, `"Cafe (offline)"`), and propagating `PlaceSearchException` failures cleanly.

## 6. Zstd Atomic Decompression Contract

`net.techbuz.ridehud.offline.valhalla.archive.ZstdDecompressor` decompresses downloaded `.tar.zst` and `.sqlite.zst` region artifacts safely on-device without leaving half-written files behind.

- **Streaming safety**: uses `ZstdInputStream` with `continuous = false` so truncated or incomplete Zstd frames fail with `ZstdDecompressionException` (subclass of `IOException`) instead of ending silently at EOF. Default buffer size is `DEFAULT_BUFFER_BYTES = 64 * 1024` (64 KiB).
- **Decompression bomb guard**: enforces `maxOutputBytes` (default `DEFAULT_MAX_OUTPUT_BYTES = 4 GiB`, `4L * 1024L * 1024L * 1024L`) while streaming, aborting and deleting the temporary output if exceeded.
- **Atomic install pipeline**: writes to a sibling `.part` file in `destination.parentFile`, calls `fsync` (`FileOutputStream.fd.sync()`), verifies optional `expectedOutputSha256Hex`, invokes the caller's `validate: (File) -> Unit` hook (`requireValidSqliteHeader` checks >= 100 bytes and the 16-byte `"SQLite format 3\u0000"` magic; `requireValidTarHeader` checks >= 512 bytes, non-zero first block, and the octal header checksum at offset 148), and atomically publishes via `renameTo(destination)`. An input with no Zstandard frame fails, while a valid frame with an empty payload can be decoded. Any failure or coroutine cancellation deletes the `.part` file, and `decompressStream` leaves the caller's `InputStream` open.
- **`minSdk 25` compatibility**: uses `java.io.File`, `FileOutputStream.fd.sync()`, and `File.renameTo` instead of `java.nio.file.Files.move` because `java.nio.file` requires API 26 and `:offline-valhalla` does not enable core library desugaring.

## 7. Binary Sizes per ABI and 16 KB ELF/APK Alignment Check

Google Play requires native libraries on 64-bit devices to have all `PT_LOAD` segments aligned to at least 16 KB (`2**14` = `16384` bytes), and APKs must pass `zipalign -c -P 16 4`. [check-16kb-alignment.sh](../offline-valhalla/native/check-16kb-alignment.sh) (also wired into `./gradlew :offline-valhalla:checkNative16KbAlignment`, depending on `bundleReleaseAar`) runs NDK `llvm-readelf -lW` over every `.so` inside `.so`/`.aar`/`.apk` targets and runs `zipalign -c -P 16 4` on `.apk` targets.

### Measured static archive sizes and packaged shared library sizes

`libridehud_valhalla.so` ships inside `offline-valhalla-release.aar` (compressed AAR size of `6,367,702` bytes, with `19,036,992` bytes of stripped libraries across all three ABIs). `libsqliteJni.so` and `libzstd-jni-1.6.0-2.so` come from the transitive `androidx.sqlite:sqlite-bundled:2.7.1` and `com.github.luben:zstd-jni:1.6.0-2` AARs and are packaged into `:app` (`app-debug.apk`, stripped sizes shown below; 32-bit `x86` has `libsqliteJni.so` at `1,038,064` bytes and `libzstd-jni-1.6.0-2.so` at `571,416` bytes, while `libridehud_valhalla.so` omits `x86`).

| Artifact | `arm64-v8a` | `armeabi-v7a` | `x86_64` |
|---|---|---|---|
| `libvalhalla.a` (static prebuilt) | `27,184,658` bytes (25.93 MiB) | `25,001,288` bytes (23.84 MiB) | `27,061,578` bytes (25.81 MiB) |
| `libprotobuf-lite.a` (static prebuilt) | `1,455,768` bytes (1.39 MiB) | `1,424,920` bytes (1.36 MiB) | `1,376,524` bytes (1.31 MiB) |
| `libridehud_valhalla.so` (release AAR, stripped) | `6,678,176` bytes (6.37 MiB) | `5,371,200` bytes (5.12 MiB) | `6,987,616` bytes (6.66 MiB) |
| `libsqliteJni.so` (`app-debug.apk`, stripped) | `1,065,408` bytes (1.02 MiB) | `1,068,000` bytes (1.02 MiB) | `1,064,080` bytes (1.01 MiB) |
| `libzstd-jni-1.6.0-2.so` (`app-debug.apk`, stripped) | `494,488` bytes (0.47 MiB) | `376,812` bytes (0.36 MiB) | `564,264` bytes (0.54 MiB) |

### Alignment verification output

- `checkNative16KbAlignment` on `offline-valhalla-release.aar`: passed `3` shared libraries with `0` failures (`arm64-v8a`, `armeabi-v7a`, and `x86_64` `libridehud_valhalla.so` all `2**14`).
- `check-16kb-alignment.sh app/build/outputs/apk/foss/debug/app-foss-debug.apk`: `zipalign -c -P 16 4` passed (`OK`). All `arm64-v8a` and `x86_64` libraries passed `2**14`, and all `libridehud_valhalla.so`, `libsqliteJni.so`, and `libzstd-jni-1.6.0-2.so` entries across every ABI (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`) passed `2**14`. Pre-existing 32-bit `armeabi-v7a` and `x86` builds of upstream `libferrostar.so` and `libmaplibre.so` report `2**12` (Google Play's 16 KB requirement applies to 64-bit ABIs; `4` warnings out of `31` `.so` entries in the multi-ABI debug APK).

### Verified test results

- `./gradlew :offline-valhalla:connectedDebugAndroidTest` passed all nine tests on both Pixel 10 and Wear OS Large Round Android 17 emulators, including the aligned SQLite schema and empty tile sources.
- `./gradlew :offline-valhalla:testDebugUnitTest :app:testFossDebugUnitTest :app:testPlayDebugUnitTest :wear:testDebugUnitTest`: passed across `:offline-valhalla` (`70` tests, `0` failures), `:app` `fossDebug` (`149` tests, `0` failures, `1` skipped, including `ValhallaNativeRoutingProviderTest`), `:app` `playDebug` (`149` tests, `0` failures, `1` skipped), and `:wear` (`42` tests, `0` failures).
- `./gradlew :offline-valhalla:lint :app:lintFossDebug :app:lintPlayDebug`: passed with `0` errors (`1` non-error `ChromeOsAbiSupport` advisory in `:offline-valhalla`).
- `./gradlew :offline-valhalla:dependencies --configuration releaseRuntimeClasspath`: zero `com.google.android.gms`, Play Services, or Firebase dependencies.

## 8. Verification Steps

Run the following commands from the repository root once prebuilts are built (or with `-Pridehud.valhalla.prebuiltDir=<shared-cache>`):

1. Build native prebuilts for all three ABIs (first time or after bumping `versions.properties`):

```bash
./gradlew :offline-valhalla:buildValhallaPrebuilts
```

2. Run `:offline-valhalla` JVM unit tests (routing config/request/error mapping, SQLite FTS5 via `sqlite-bundled-jvm`, and Zstd atomic decompression):

```bash
./gradlew :offline-valhalla:testDebugUnitTest
```

3. Build the release AAR with all ABIs enforced and verify 16 KB `PT_LOAD` alignment on every packaged `.so`:

```bash
./gradlew -Pridehud.valhalla.native=required :offline-valhalla:checkNative16KbAlignment
```

4. Generate minimal test routing tiles and run the on-device/emulator native JNI smoke test (`ValhallaNativeSmokeTest`):

```bash
offline-valhalla/native/build-smoke-tiles.sh
./gradlew :offline-valhalla:connectedDebugAndroidTest
```

5. Run the full unit test and lint suites across `:offline-valhalla`, `:app` (`foss` and `play`), and `:wear` (including `ValhallaNativeRoutingProviderTest` covering `ValhallaNativeRoutingProvider` and `SqliteGeocoder`):

```bash
./gradlew :offline-valhalla:testDebugUnitTest :app:testFossDebugUnitTest :app:testPlayDebugUnitTest :wear:testDebugUnitTest
./gradlew :offline-valhalla:lint :app:lintFossDebug :app:lintPlayDebug
```

6. Verify 16 KB alignment and `zipalign -c -P 16 4` on the assembled `:app` APK:

```bash
offline-valhalla/native/test-16kb-alignment.sh
offline-valhalla/native/check-16kb-alignment.sh app/build/outputs/apk/foss/debug/app-foss-debug.apk
```
