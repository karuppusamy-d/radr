# RideHud v1 architecture

The phone handles routing, search and region storage. The watch renders navigation updates over the [Sidecar protocol](specs/sidecar-protocol.md).

## Routing, search and maps

- **Rendering (Offline First)**: MapLibre Native Android reading local state/metro-sized stripped `.pmtiles` files (Protomaps schema built via Planetiler, `maxzoom=14`, dropping z15 individual building footprints to reduce regional size by ~70-80% to ~150-350 MB per state/region).
- **Primary Offline Routing (v1)**: Standalone `:offline-valhalla` Android library module compiling C++ Valhalla + Boost + Protobuf via Android NDK (`arm64-v8a`, `armeabi-v7a`, `x86_64`, strictly 16 KB ELF page-aligned) behind a thin JNI bridge. Implements RideHud's `RoutingProvider` and reuses `ValhallaRouteCodec` so Ferrostar and the Sidecar watch HUD consume offline Valhalla routes identically to online Stadia Valhalla.
- **Primary Offline Search (v1)**: `SqlitePlaceSearch` inside `:offline-valhalla` querying a per-region SQLite FTS5 `places.sqlite` database (prefix/word-prefix matching, category weighting, and distance-from-rider ranking).
- **Emergency Fallback**: Keep `PmtilesRoutingProvider` and `PmtilesPlaceSearch` for riders who manually import a standalone `.pmtiles` file without bundled Valhalla/SQLite files.
- **Online routing and search** use Stadia Maps Valhalla and Pelias through the [backend proxy](backend-proxy.md). Both routing paths use the same Valhalla JSON codec.

## Licensing and distribution

The [Android, Wear OS, and tooling code](../LICENSE) uses `GPL-3.0-only`. The [backend worker](../backend/worker/LICENSE) uses `AGPL-3.0-only`. See the [contributor agreement](../CLA.md) and [trademark policy](../TRADEMARK.md).

Both app flavors use `EntitlementRepository`. The `foss` flavor disables Play Billing and uses `FossEntitlementRepository`. The `play` flavor isolates Google Play integration in `PlayEntitlementRepository`. The `:offline-valhalla` module has no Play Services, Firebase or Billing dependencies.

Because the root `LICENSE` is unmodified `GPL-3.0-only` without a Section 7 linking exception for proprietary Google Play libraries, third parties wishing to distribute builds incorporating those SDKs must independently hold all necessary permissions. The Maintainer distributes official `play` builds under separate licensing permissions, and the `foss` flavor is available for redistribution under `GPL-3.0-only` (F-Droid and comparable FOSS repositories may build, sign, and redistribute unmodified `foss` releases under `TRADEMARK.md`). Both `foss` and `play` use `net.techbuz.ridehud` with different signing certificates, so builds from different release channels cannot update one another in place.

Release builds leave `BuildConfig.STADIA_MAPS_API_KEY` empty. Local debug builds can read the key from the git-ignored `local.properties`.

## Region builds and downloads

The [region builder](region-builder-pipeline.md) produces a map, routing tiles, a search database and a manifest for each region. `monthly-build.sh` runs on a temporary GCP or Hetzner VM, publishes to a private R2 bucket and deletes the VM and disk. A [monthly GitHub Actions workflow](github-workflows-infra.md#monthly-region-builds) builds the same packs on free runners and publishes them to staging.

The worker checks access and returns short-lived download URLs. The [region downloader](region-catalog-downloader.md) resumes interrupted transfers, verifies checksums and unpacks compressed files before moving the completed region into place.
