# Region Catalog and Resumable Download Manager (Milestone 4)

This document describes RideHud's offline regional pack catalog, entitlement-gated download policy, atomic pack storage, resumable WorkManager downloader, offline Valhalla and SQLite wiring, and Offline Maps UI implemented for Milestone 4 of the v1 open-core architecture (`docs/v1-open-core-architecture.md`).

## Pack Manifest Contract and Catalog Client

Region catalog and manifest models live in `app/src/main/java/net/techbuz/ridehud/data/map/catalog/RegionCatalogModels.kt` and align with the M2 schemas in `tools/region-builder/schemas/catalog.schema.json` and `tools/region-builder/schemas/manifest.schema.json`:

- `RegionCatalogEntry` (summary entries from `GET /v1/regions/catalog`): `region_id`, `display_name`, `country_code`, `subdivision_codes`, `bbox` (`[minLon, minLat, maxLon, maxLat]`), `build_id`, `build_date` (ISO-8601 UTC timestamp or `YYYY-MM-DD`), `osm_timestamp`, `download_bytes`, `install_bytes`, `tier`, optional `claimed`, optional `available_on_tier`, and optional inline `files`. The Worker omits the private `manifest_key`.
- `RegionPackManifest` (from `GET /v1/regions/<regionId>/manifest`): `schema_version` (`1`), `region_id`, `display_name`, `country_code`, `subdivision_codes`, `build_id`, `build_date`, `bbox`, `osm_timestamp`, `attribution`, and `files`.
- `RegionPackFile`: `filename`, `role` (`map`, `routing`, `search`), `sha256`, `uncompressed_sha256` (required when `compression == "zstd"`), `compressed_bytes`, `uncompressed_bytes`, and `compression` (`none`, `zstd`). Every v1 pack manifest declares `map.pmtiles`, `valhalla_tiles.tar.zst`, and `places.sqlite.zst`.
- `RegionCatalog`: `schema_version`, `generated_at`, and `regions`, with country grouping (`groupedByCountry()`) for the in-app country/state browser.

The Milestone 5 backend proxy client lives in `app/src/main/java/net/techbuz/ridehud/data/map/catalog/RegionCatalogClient.kt`:

- `HttpRegionCatalogClient` calls `GET $baseUrl/v1/regions/catalog`, `GET $baseUrl/v1/regions/$regionId/manifest`, and `POST $baseUrl/v1/regions/$regionId/download-urls` with body `{"files": [...], "channel": "quarterly"|"monthly"}` using OkHttp, forwarding auth headers via `RegionAuthHeadersProvider` from the shared `BackendProxyConfig.authProvider` on every request.
- `RegionDownloadGrant` decodes `{ region_id, build_id?, build_date?, channel?, tier?, expires_in_seconds?, expires_at?, files: [{ filename, url, role?, sha256?, uncompressed_sha256?, compressed_bytes?, uncompressed_bytes?, compression?, expires_at?, headers? }] }`.
- The Worker returns HTTP 403 with `REGION_QUOTA_EXCEEDED` or `PRO_REQUIRED_FOR_MONTHLY_UPDATES` for terminal entitlement denials. WorkManager retries HTTP failures only for 408, 429 and 500 through 599. A storage 403 can still trigger one signed URL refresh within a transfer.
- `BuildConfig.BACKEND_PROXY_URL` (read from Gradle property `RIDEHUD_BACKEND_PROXY_URL` or git-ignored `local.properties`, default empty) provides the single shared backend URL for M4 and M5.
- `CachingRegionCatalogClient` caches the last valid remote catalog to `filesDir/regions/catalog_cache.json` and falls back to the cache or `BundledRegionCatalog` (covering M2's 7 South India launch regions plus international previews) when offline or unconfigured. Bundled previews contain size estimates only. Downloads from summaries require a successful remote manifest fetch. If the server is unconfigured or the request fails, the error reaches the caller before any work is scheduled.

## Structured Region Storage, SHA-256 Verification, and Zstd Decompression

`app/src/main/java/net/techbuz/ridehud/data/map/OfflineRegionStore.kt` preserves manual SAF `.pmtiles` imports under `filesDir/maps/` while managing structured region packs under `filesDir/regions/<regionId>/`:

- Pack layout: `filesDir/regions/<regionId>/manifest.json`, `map.pmtiles`, `valhalla_tiles.tar` (indexed Valhalla tar extract memory-mapped directly by `:offline-valhalla` via `ValhallaTileSource.extract(file)`), and `places.sqlite` (SQLite FTS5 + R-Tree database).
- Staging layout: `filesDir/regions/.staging/<regionId>/` holds `manifest.json`, in-progress `<filename>.part` files, and verified `<filename>` files until all artifacts pass verification. Changing builds discards only artifacts whose hashes changed or whose filenames disappeared. The verified map stays in staging through both decompressions so an extraction failure can be retried without downloading it again.
- Compressed checksum verification (`RegionPackCrypto.kt`): streams every downloaded file in 64 KB chunks through `MessageDigest("SHA-256")` with constant-time hex comparison; mismatches delete the corrupt `.part` file and fail cleanly without touching any already-installed pack.
- Zstd decompression via `:offline-valhalla` (`ZstdDecompressor.decompressFile(...)`, reusing `:offline-valhalla`'s `zstd-jni` `1.6.0-2` dependency):
  - `valhalla_tiles.tar.zst` -> `valhalla_tiles.tar` checking `uncompressed_sha256`, output size budget, and `ZstdDecompressor::requireValidTarHeader`.
  - `places.sqlite.zst` -> `places.sqlite` checking `uncompressed_sha256`, output size budget, and `ZstdDecompressor::requireValidSqliteHeader`.
- Atomic install and update swap: packs unpack into a temporary sibling directory, validate the PMTiles v3 magic header on `map.pmtiles`, write `manifest.json`, and swap into `filesDir/regions/<regionId>/` using a backup rename so a failed update preserves the previous pack.
- Storage budgeting: `checkStorageBudget(...)` verifies available device storage covers remaining compressed download bytes, decompressed archive sizes, and a 64 MiB safety headroom before starting downloads. Space that other queued or running downloads will still use does not count as free. The check credits space that replacing the staging manifest will reclaim. Rejected updates leave the existing files intact.
- `listRegions()` returns both structured region packs and manual `.pmtiles` imports so MapLibre rendering and `NavigationService` corridor extraction pick up downloaded packs automatically.

## Offline Valhalla and SQLite Wiring in AppContainer

`app/src/main/java/net/techbuz/ridehud/di/AppContainer.kt` wires `:offline-valhalla`'s native routing and SQLite FTS5 place search into the app's fallback chains:

- `InstalledRegions` is the single list of what is downloaded, and everything offline reads from it. All regions are used together; there is no active region.
- `ValhallaNativeRoutingProvider` receives the `valhalla_tiles.tar` of each region that covers both ends of the trip, through `ValhallaTileSource.extract(file)`.
- `InstalledPlacesSearch` searches the `places.sqlite` of every region and merges the results.
- Routing chain: online Stadia (with a debug API key or a configured backend proxy) -> `ValhallaNativeRoutingProvider` -> `PmtilesRoutingProvider` across all region files, when no single Valhalla pack covers the trip, the native engine is unavailable, or routing fails (preserving manual `.pmtiles` support).
- Search chain: online Stadia (when configured) -> `ChainedOfflineGeocoder(SqliteGeocoder(InstalledPlacesSearch), PmtilesPlaceSearch)` merged with bundled fallback POIs.
- `AppContainer.reloadInstalledRegions()` rereads the list and closes the router, search and tile readers after a download completes, an import, or a delete, so replaced packs load cleanly.

## Entitlement Gating and Update Cadence

`app/src/main/java/net/techbuz/ridehud/data/map/catalog/RegionEntitlementPolicy.kt` enforces `EntitlementState` rules across the UI and download manager:

- `FREE` tier: allows up to `freeRegionQuota` (2) downloaded regional packs (counting installed packs plus active or paused new downloads) and quarterly updates (`installedUtcDate + 3 months <= availableUtcDate`). Manual SAF `.pmtiles` imports remain unrestricted and do not count toward the regional pack quota.
- `PRO_SUBSCRIPTION` and `PRO_LIFETIME`: unlock `ProFeature.UNLIMITED_REGION_DOWNLOADS` and `ProFeature.MONTHLY_MAP_UPDATES` so every newer build timestamp or date is immediately eligible for update.
- Updating an already-installed region pack never consumes an extra Free quota slot; it only checks the update cadence rule.

## Resumable WorkManager Downloader

Background transfer components live in `app/src/main/java/net/techbuz/ridehud/data/map/download/`:

- `ResumableFileDownloader`: uses OkHttp with `Range: bytes=<offset>-` to append onto existing `.part` files on HTTP `206 Partial Content`, falls back to byte 0 when a server returns `200 OK` or stale `416 Range Not Satisfiable`, and preserves partial bytes on coroutine cancellation. A missing or mismatched 206 range start fails before opening the output file. Grant URLs require HTTPS except on loopback, and grant headers cannot override Host or Range.
- `RegionPackDownloadEngine`: checks storage budget, skips already-verified files in staging, requests presigned URLs for remaining files with the rider's `channel` (`quarterly` or `monthly`), verifies compressed SHA-256 per file, rejects conflicting grant identities and hashes, refreshes the remaining signed URLs once per file on a storage HTTP 403, and delegates Zstd decompression, `uncompressed_sha256` verification, and atomic swap to `OfflineRegionStore.installPackFromStaging(...)`.
- `RegionDownloadWorker`: runs as a `CoroutineWorker` with exponential backoff retries (up to 3 attempts) for transient network failures and retryable HTTP statuses, failing fast for checksum mismatch, Zstd decompression errors, insufficient storage, quota denial, monthly-update Pro denial, or unconfigured backend errors.
- `RegionDownloadManager`: owns `downloads: StateFlow<Map<String, RegionDownloadProgress>>`, persists `wifiOnlyDownloads` in `RideHudPreferencesRepository` (`NetworkType.UNMETERED` when enabled, `NetworkType.CONNECTED` when disabled), reconciles staged downloads with WorkManager by request ID after restart, resolves summary catalog entries via `fetchManifest`, and exposes `enqueueCatalogEntry`, `enqueueDownload`, `pauseDownload`, `resumeOrRetry`, and `cancelDownload`. Changing the network preference replaces queued or transferring work while preserving partial files. Retry after failure fetches a fresh manifest when configured, and Resume refreshes when the catalog shows a newer build. Cancellation invalidates pending manifest requests for that region. Failed transfers show the bytes remaining in staging after cleanup.

## SavedScreen Offline Maps UI

`app/src/main/java/net/techbuz/ridehud/ui/saved/SavedScreen.kt` (wired through `AppContainer`, `RideHudAppViewModel`, and `RideHudApp`) updates the Offline Maps tab with:

- Offline storage bar, Free vs. Pro regional pack quota and update cadence status, and the persisted `Wi-Fi only downloads` switch.
- Active Downloads section showing per-region progress bar, byte counters, transfer phase (`Downloading`, `Verifying SHA-256`, `Extracting`, `Paused`, `Failed`), and Pause, Resume, Retry, and Cancel controls.
- Installed Regions list showing both structured region packs and manual `.pmtiles` imports, update badges (`Update` or `Pro Update`), and delete confirmation.
- Country/state Regional Catalog browser with text filtering, country filter chips, refresh button, per-region download/update/quota states using `download_bytes`/`install_bytes`, and the preserved manual `Import .pmtiles Region` SAF action.

## Download Prompt on the Map

When the rider is somewhere no downloaded region covers, Explore offers the map for that place. When a planned route has parts without a map, it offers the regions for those. `MapDownloadPromptPolicy` in `app/src/main/java/net/techbuz/ridehud/data/map/download/MapDownloadPrompt.kt` holds the rules, and `MapDownloadPromptCard` draws the card.

- **Offer**: names the region with its download and installed size. Where several regions' boxes contain the rider, the card lists them and the rider picks one.
- **Not now** hides it for 7 days. **Don't remind me** turns it off for every region. `Settings -> Offline Maps -> Suggest maps for my area` turns it back on and shows the next reminder date.
- **Guests** are asked to sign in first, because the download server needs an account. The download starts once they have signed in.
- **Free limit reached**: the card offers to manage maps or compare plans instead of a download that would fail.
- **In progress**: the same card shows the download, and can be hidden. A paused or failed download is shown only while suggestions are on.
- **Never shown** without a location fix, while riding, while a fresh GPS fix shows 8 km/h or more, with a custom basemap, or in builds with no download server. The `foss` flavor has none, so it never asks. New offers also need signal.
- Guests cannot load the server's catalog, so they are offered `BundledRegionCatalog.downloadableRegions`: the bundled regions that the region builder really builds. Keep `PREVIEW_ONLY_IDS` in step with `tools/region-builder/config/regions.json`.

### Offline Maps along a Planned Route

While a planned route is shown, the prompt is about the route and not about where the rider is. The rider's own position counts again once the route is closed. The rules above still apply, except that the route needs no location fix, because it can start somewhere else.

- **Where it shows**: a line in the trip card says that part of the route has no offline map, or which download is running. Tapping it opens the card in place of the trip card. Close, Back or a started download leads back, so **Start** is always within reach.
- **What it offers**: every region that is the only likely one for some stretch, all with one button. Installed regions and regions on their way are left out. A guest signs in once for all of them.
- **When the app cannot tell**: the boxes of neighbouring regions overlap, so for some stretches two or three regions are possible. The card then lists those too, not ticked, and asks the rider to tick the ones the route runs through. The regions that are certain are ticked from the start. The button is off while nothing is ticked.
- **Free limit**: the regions that cover the most of the route come first, as many as the plan has room for, and the card names the ones that are still missing. Where the rider ticks, the card says how many the plan has room for, and says so when the route needs more. With no room at all, the card opens with **Manage maps** and **See RideHud Pro**, and names the missing regions only if it is sure of them. If a region that is already downloading may turn out to be enough, the card says only that the plan is full.
- **Running downloads**: a download for one part of the route does not hide the offer for another part. Its progress shows once nothing can be offered. Where the app cannot tell the region, a queued, paused or failed download answers for the stretch only if the rider picked it on the card of this route, also when they had to sign in first. A download started for another reason does not, so its neighbours are still listed, and the card names that download with its state above them. It also says what a queued one waits for and why a failed one stopped. A paused or failed one can be resumed there, and the rider's ticks stay as far as the plan still has room. The same happens after a change to the trip, because a new route starts without picks. Picks are kept in memory and are forgotten when the download is cancelled.
- **Several regions at once**: they start one after another in the order of the card, with one message for all of them.
- **Nothing to offer**: parts of the route that no catalog region covers never open a card on their own.

`LineMapGaps` in `app/src/main/java/net/techbuz/ridehud/data/map/LineMapGaps.kt` does the work and needs no Android classes. `LineMapGaps.atPlaces` is for [group rides](group-rides-route.md#planning) and looks only at the places themselves. `LineMapGaps.along(line, isCovered)` finds the stretches without a map (`gaps`), and `regionsFor(regions, onTheWay, settling)` sorts the regions for them into `needed` and `possible`. The `settling` ones are known to be right for the route, because the rider picked them or they have just arrived. A line can have gaps for which no region exists.

- It checks a point every 2 km, or every tenth of a trip under 20 km. A gap under 5 km is ignored as the edge of a map, unless it is at least half of the trip. With a point every 2 km, a gap of up to 6 km can go unseen. A region that would add less than that is left out too.
- The catalog knows only the box around a region. After a download the route is checked again against the real map, so a region that the boxes hid is offered next.
- A small pack in a big box is skipped where another pack is at least 3 times larger and more than 4 times denser. Puducherry is four towns far apart, and its box spans most of southern India.
- `routeMapCheck` in `RideHudAppViewModel.kt` runs the check on a background thread, and again after each download. A new route cancels it. While the same route is checked again, the last answer stays.
- Every answer carries the route and the installed regions it was made for. The map screen shows it only on that route, and a region that finished downloading since then is neither offered again nor replaced by its neighbour.

## Verification

Verified with:

```bash
ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew :offline-valhalla:testDebugUnitTest :app:testFossDebugUnitTest :app:testPlayDebugUnitTest :wear:testDebugUnitTest
ANDROID_HOME=$HOME/Library/Android/sdk ./gradlew :app:lintFossDebug :app:lintPlayDebug :offline-valhalla:lint
```

Unit test coverage:

- `app/src/test/java/net/techbuz/ridehud/data/map/catalog/RegionCatalogModelsTest.kt`: M2 manifest/catalog schema parsing (ISO-8601 UTC timestamps, `uncompressed_sha256`, summary catalog without inline `files[]`), bundled launch regions, HTTP `/v1/regions/catalog`, `/manifest`, and `/download-urls` contract, auth header forwarding, quota and Pro-monthly 403 mapping, and offline catalog cache fallback.
- `app/src/test/java/net/techbuz/ridehud/data/map/catalog/RegionEntitlementPolicyTest.kt`: Free 2-region quota (including active downloads), Pro subscription and lifetime unlimited downloads, and quarterly vs. monthly update gating across ISO-8601 UTC timestamps and `YYYY-MM-DD` dates.
- `app/src/test/java/net/techbuz/ridehud/data/map/catalog/RegionPackStoreAndCryptoTest.kt`: compressed SHA-256 and `uncompressed_sha256` verification, `ZstdDecompressor` -> `valhalla_tiles.tar` + `places.sqlite` header validation, atomic pack installation and update swap alongside manual `.pmtiles` imports, and storage budgeting.
- `app/src/test/java/net/techbuz/ridehud/data/map/download/ResumableDownloadTest.kt`: HTTP `Range` 206 resume, 200 fallback, 416 recovery, end-to-end engine download with mid-file resume and `channel` forwarding, SHA-256 failure cleanup and retained progress, storage checks across builds, cancellation during manifest resolution, and `RegionDownloadManager` quota/pause/resume/cancel/Wi-Fi toggle transitions.
- `app/src/test/java/net/techbuz/ridehud/data/navigation/FallbackProvidersTest.kt`: offline Valhalla -> PMTiles routing fallback and `ChainedOfflineGeocoder` SQLite -> PMTiles search fallback.
