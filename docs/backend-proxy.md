# RideHud Backend Proxy (Cloudflare Worker + Private R2 + Stadia Maps)

This document specifies the architecture, deployment setup, Cloudflare bindings, secrets, privacy rules, and HTTP API contract for the backend proxy under `backend/worker/` and the Android client proxy seam under `app/src/main/java/net/techbuz/ridehud/data/navigation/`.

## Architecture Overview

RideHud ships zero Stadia Maps API keys in release APKs (`BuildConfig.STADIA_MAPS_API_KEY` is always empty in `release` builds) and stores regional offline packs (`map.pmtiles`, `valhalla_tiles.tar.zst`, `places.sqlite.zst`, `manifest.json`) in a private Cloudflare R2 bucket. The Cloudflare Worker in `backend/worker/` sits in front of both R2 and Stadia Maps to enforce client attestation, Google Play Billing entitlements, tier quotas, rate limits, and privacy-safe logging.

- **Attestation and entitlement middleware**: Requires a verified Firebase ID token and one app attestation (Firebase App Check or raw Play Integrity) alongside optional Google Play Billing receipts (`X-Play-Purchase-Token`), caching verified tiers in `ENTITLEMENT_KV` with a short TTL (default 300 seconds).
- **Private R2 presigning**: Serves `GET /v1/regions/catalog`, `GET /v1/regions/:regionId/manifest` and `POST /v1/regions/:regionId/download-urls`, issuing short-lived AWS Signature Version 4 (S3v4) presigned GET URLs using Web Crypto (`crypto.subtle`) with read-only bucket credentials.
- **Stadia Maps proxy**: Proxies `POST /v1/route` (Valhalla), `GET /v1/search` (Pelias v2 Search and Autocomplete v2) and `GET /v1/place` (Place Details v2) using the server-side `STADIA_MAPS_API_KEY` sent via `Authorization: Stadia-Auth <key>` so the key never appears in upstream URLs.
- **Zero-PII observability**: Logs only request metadata (request ID, method, route pattern, status, duration, tier, 8-char subject hash prefix, and error code). Raw search queries, latitude/longitude coordinates, JWTs, purchase tokens, API keys, and S3v4 signatures are never logged and are actively redacted from error diagnostics.

## Tier Enforcement Matrix

| Capability | `FREE` | `PRO_LIFETIME` | `PRO_SUBSCRIPTION` |
|---|---|---|---|
| Regional R2 pack slots | Max 2 distinct regions (`REGION_QUOTA_EXCEEDED` on 3rd) | Unlimited | Unlimited |
| Regional R2 update cadence | Quarterly catalog or 90-day pin on the latest catalog | Monthly releases (latest) | Monthly releases (latest) |
| Online Stadia `/v1/route` + `/v1/search` + `/v1/place` | 15 requests/month combined trial pool per verified subject | 15 requests/month combined trial pool (Lifetime covers offline/local Pro only) | Unlimited (subject to per-minute abuse rate limit) |
| Stadia Adaptive Traffic (`ENABLE_STADIA_TRAFFIC`) | Always disabled | Always disabled | Enabled only when `ENABLE_STADIA_TRAFFIC="true"` |
| Per-minute burst rate limit | `FREE_RATE_LIMIT_PER_MIN` (default `12`) | `PRO_RATE_LIMIT_PER_MIN` (default `60`) | `PRO_RATE_LIMIT_PER_MIN` (default `60`) |

## Setup, Bindings, and Secrets

### Local Development and Testing

For the cross-platform download check, follow [Region download staging](region-staging.md). It uses a separate Wrangler configuration, a local private bucket and the FOSS JVM client. No live credentials are required.

Run all commands from `backend/worker/`:

```bash
cd backend/worker
npm ci
npm run typecheck
npm test
```

For local `wrangler dev`, copy `.env.example` to git-ignored `.dev.vars` and fill in development credentials:

```bash
cp .env.example .dev.vars
npm run dev
```

### Cloudflare Resource Bindings (`backend/worker/wrangler.toml`)

Use the existing [private R2 bucket](../tools/region-builder/infra/r2/README.md). Create a separate Object Read only S3 token scoped to `ridehud-packs`. Keep the builder credentials separate. Create the entitlement namespace with `npx wrangler kv namespace create ENTITLEMENT_KV`, replace the placeholder ID in `wrangler.toml`, and keep every Durable Object migration (`v1`, `v2`) in the file, in order.

| Binding | Type | Purpose |
|---|---|---|
| `REGION_BUCKET` | R2 Bucket | Private `ridehud-packs` bucket holding M2 catalogs and immutable builds under `packs/<region_id>/<build_id>/`. |
| `ENTITLEMENT_KV` | KV Namespace | Short-TTL cache for verified Play Billing tiers (`ent:v2:<subjectHash>:<receiptDigest>`), separate Firebase Auth and App Check JWKS, and Google OAuth2 service account tokens. |
| `SUBJECT_QUOTA` | SQLite Durable Object | One `SubjectQuota` per subject hash serializes Free claims, monthly Stadia trial reservations, refunds, per-minute counters, new group rides per day and [blocked accounts](group-rides-server.md#blocking). |
| `RIDE_ROOM` | SQLite Durable Object | One `RideRoom` per group ride, deleted when the ride ends. See [group rides server interface](group-rides-server.md). |

The Worker [checks Firebase ID tokens](https://firebase.google.com/docs/auth/admin/verify-id-tokens) against Google's Secure Token signing keys. It checks the project issuer and audience, UID, issuance, authentication and expiry times, verified email and sign-in provider (password or Google, single tenant). It [verifies App Check](https://firebase.google.com/docs/app-check/custom-resource-backend) against a separate key set, project number and exact Android app ID. Raw Play Integrity verification remains available alongside a Firebase ID token. A package name, app ID, nonce or client-supplied user ID alone cannot establish a rider.

After both checks succeed, `ProductionAttestationVerifier` returns `riderVerified: true` and `subjectId` equal to `firebase:<projectId>:<uid>`, preserving UID case. The existing SHA-256 subject hash selects the quota object across devices and token refreshes. Old app-wide or nonce-based counters cannot be attributed to individual riders. The Worker verifies signed tokens locally and does not query account revocation status on each request. Deploy the client and Worker contract together because app-only requests now fail with HTTP 401. The [Play Billing integration](play-billing.md) requires an explicitly verified rider for checkout and receipts and compares the Play account binding to the verified subject hash.

### What Cloudflare stores

Workers Logs is on by default for a new Worker, and then [stores the full address and the headers of every request](https://developers.cloudflare.com/workers/observability/logs/workers-logs/#invocation-logs) for up to 7 days. The address of a search has its words and a position in it. `observability` in `wrangler.staging.json` and `wrangler.toml` therefore turns these invocation logs and traces off, and removes the query from addresses in all other entries. What stays are the log lines the Worker writes itself (`src/privacy.ts`). The [privacy policy](privacy-policy.md) promises this, so a test in `tools/deploy/tests` keeps the setting. It takes effect with the next deploy of the Worker.

### Non-Secret Environment Variables (`[vars]` in `wrangler.toml`)

| Variable | Default | Description |
|---|---|---|
| `STADIA_API_BASE_URL` | `https://api.stadiamaps.com` | Upstream Stadia Maps base URL (can later be swapped to a self-hosted Valhalla/Photon origin). |
| `ENABLE_STADIA_TRAFFIC` | `"false"` | Opt-in flag enabling Valhalla `date_time` + `speed_types` live traffic for `PRO_SUBSCRIPTION`. Off by default because traffic data needs a paid Stadia Maps plan. |
| `R2_BUCKET_NAME` | `ridehud-packs` | Bucket name included in S3v4 presigned path-style URLs. |
| `R2_CATALOG_KEY` | `catalog/v1/catalog.json` | Latest M2 catalog relative to the prefix. |
| `R2_QUARTERLY_CATALOG_KEY` | `catalog/v1/quarterly.json` | Optional Free catalog relative to the prefix. |
| `R2_PREFIX` | Empty | Matches the publisher prefix for catalogs, manifest reads and signed paths. Leading and trailing slashes are removed. |
| `R2_PRESIGN_TTL_SECONDS` | `"900"` | Presigned R2 GET URL lifetime in seconds (clamped to `[60, 3600]`). |
| `ENTITLEMENT_CACHE_TTL_SECONDS` | `"300"` | KV TTL in seconds for verified Play Billing tiers (clamped to `[60, 3600]`). |
| `FREE_REGION_QUOTA` | `"2"` | Maximum distinct regions allowed on the `FREE` tier. |
| `FREE_MONTHLY_TRIAL_QUOTA` | `"15"` | Combined monthly `/v1/route` + `/v1/search` + `/v1/place` requests for `FREE` and `PRO_LIFETIME`. |
| `FREE_RATE_LIMIT_PER_MIN` | `"12"` | Per-minute rate limit for `FREE` subjects. |
| `PRO_RATE_LIMIT_PER_MIN` | `"60"` | Per-minute rate limit for Pro subjects. |
| `ANDROID_PACKAGE_NAME` | `net.techbuz.ridehud` | Android package name verified against Play Integrity and Play Billing APIs. |
| `RIDES_ENABLED` | `"false"` | Turns on [group rides](group-rides-server.md). Only the exact value `true` does; otherwise their paths answer like unknown ones. |
| `TESTER_SUBJECT_HASHES` | Not set | Comma-separated subject hashes of the accounts that count as `PRO_SUBSCRIPTION` when a request has no receipt: [staging testers](test-against-staging.md#give-a-tester-the-subscription) and the [account for Google's reviewers](play-store-release.md#the-account-for-googles-reviewers). The deploy makes it from `TESTER_ACCOUNTS`, which production refuses, and `REVIEW_ACCOUNTS`. |

### Production Secrets (`wrangler secret put`)

Never commit secrets to git. Upload each secret with `npx wrangler secret put <NAME>` from `backend/worker/`:

- `STADIA_MAPS_API_KEY`: Server-side Stadia Maps API key.
- `R2_ACCOUNT_ID`: Cloudflare account ID used to build `<accountId>.r2.cloudflarestorage.com`.
- `R2_ACCESS_KEY_ID`: Scoped read-only R2 S3 API access key ID for `REGION_BUCKET`.
- `R2_SECRET_ACCESS_KEY`: Scoped read-only R2 S3 API secret key for `REGION_BUCKET`.
- `FIREBASE_PROJECT_ID` identifies the Firebase Auth project used by the Play build.
- `FIREBASE_APP_ID` identifies the registered Android app allowed to present App Check tokens.
- `FIREBASE_PROJECT_NUMBER`: Numeric Firebase project number used to verify App Check JWT `iss` and `aud`.
- `GOOGLE_SERVICE_ACCOUNT_EMAIL`: Google Cloud service account email authorized for Google Play Developer API and Play Integrity API.
- `GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY`: PKCS#8 PEM private key for the service account above.
- `PLAY_PRO_SUBSCRIPTION_IDS`: Comma-separated Google Play subscription product IDs with no defaults.
- `PLAY_PRO_LIFETIME_IDS`: Comma-separated Google Play one-time Lifetime product IDs with no defaults.

## Request Headers

All protected endpoints require both rider authentication and one app attestation, except [account deletion](#post-v1accountdelete), which needs only the rider. Play Billing receipt headers are optional.

| Header | Required | Description |
|---|---|---|
| `Authorization` | Yes | `Bearer <Firebase ID token>` from the verified REST sign-in session. |
| `X-Firebase-AppCheck` | Yes unless supplying raw Play Integrity | App Check RS256 JWT obtained through Play Integrity in the Play build. |
| `X-Play-Integrity-Token` | Optional | Raw Google Play Integrity token decoded via Play Integrity API when App Check is not used. |
| `X-Play-Purchase-Token` | Optional | Google Play Billing purchase token verified via Play Developer API to resolve `PRO_SUBSCRIPTION` or `PRO_LIFETIME`. |
| `X-Play-Product-Id` | Optional | Play Store product ID associated with `X-Play-Purchase-Token` (required for `inapp` lifetime unlocks). |
| `X-Play-Purchase-Type` | Optional | `"subscription"` or `"inapp"`. |

Use [POST /v1/entitlement](play-billing.md#verification-and-recovery) for checkout preflight and fresh receipt verification. Receipt requests require a verified rider in addition to attestation. A missing or mismatched account binding cannot unlock Pro.

A canceled subscription keeps its Pro benefits until the paid period expires. Subscriptions require a matching product and a future expiry, even when the KV entry must be stored longer. Temporary Play verification failures return HTTP 503 (`BILLING_UNAVAILABLE`) without caching a Free decision. Unknown App Check key IDs can trigger a JWKS refresh once the cached key set is at least one minute old. Each isolate also keeps the current key sets in memory until they expire, so concurrent requests share one refresh and a failed KV write does not reject a valid token.

## HTTP API Contract

All responses include `Cache-Control: no-store`, `X-Content-Type-Options: nosniff` and `X-Request-Id`. Successful protected requests also include `X-RateLimit-Limit` and `X-RateLimit-Remaining`. Errors use the following JSON envelope.

```json
{
  "error": {
    "code": "TRIAL_QUOTA_EXCEEDED",
    "message": "Monthly free online trial quota reached. Use downloaded offline regions or upgrade to RideHud Pro.",
    "requestId": "550e8400-e29b-41d4-a716-446655440000",
    "details": {
      "limit": 15,
      "used": 15,
      "remaining": 0,
      "resetAt": "2027-01-01T00:00:00.000Z"
    }
  }
}
```

### `GET /health`

Unauthenticated liveness probe returning `200 OK`:

```json
{ "status": "ok", "service": "ridehud-backend-proxy" }
```

### Region distribution

All three endpoints return `X-RideHud-Tier` and `X-RideHud-Update-Cadence` on success. The Worker validates R2 documents against the [M2 catalog](../tools/region-builder/schemas/catalog.schema.json) and [manifest](../tools/region-builder/schemas/manifest.schema.json) schemas at runtime. Include these repository files when bundling. The catalog entry must point to exactly `packs/<region_id>/<build_id>/manifest.json` relative to the configured prefix. The manifest must match its region, build and build date. The Worker rejects malformed or mismatched documents with HTTP 502 and missing required documents with HTTP 503.

Both Pro tiers use the latest catalog and monthly cadence even if the request specifies quarterly. Free uses the quarterly catalog when present. Only a missing quarterly object triggers fallback to the latest catalog. In fallback mode the first successful grant saves the region's catalog entry. Until 90 days after that build's UTC `build_date`, catalog, manifest and repeat grants all use the saved build. At or after the boundary, a newer build becomes eligible and a successful grant replaces the pin. Retain immutable pack directories in R2 so repeat downloads work.

### `GET /v1/regions/catalog`

The response contains `schema_version`, `generated_at`, `tier`, `update_cadence`, `quota` and `regions`. Each entry contains `region_id`, `display_name`, `country_code`, optional `subdivision_codes`, `bbox`, `build_id`, `build_date`, `osm_timestamp`, `download_bytes`, `install_bytes`, `tier`, `claimed` and `available_on_tier`. The entry tier is M2's distribution tier (`free` or `pro`). Free availability accounts for existing claims and remaining slots. No `manifest_key` or private object path appears in the catalog.

Free quota includes the fields shown in the grant below. Pro quota has `unlimited: true`, `max_regions: null` and `update_cadence: "monthly"`.

### `GET /v1/regions/:regionId/manifest`

Returns the selected M2 manifest JSON verbatim, including file hashes, attribution and optional build metadata. Reading metadata does not reserve a slot. Region IDs must be lowercase country-prefixed slugs such as `in-tamil-nadu`. Unknown regions return HTTP 404. Free callers cannot fetch a Pro-only manifest or grant.

### `POST /v1/regions/:regionId/download-urls`

An empty body or `{}` selects all three pack files. The optional JSON body is limited to 4 KiB. Supply either exact manifest filenames in `files` or aliases in `artifacts`. The aliases `pmtiles`, `valhalla` and `places` select M2 roles `map`, `routing` and `search`. The optional `manifest` alias selects the validated catalog manifest itself, with size and SHA-256 calculated from its bytes. Arbitrary object keys and unknown filenames are rejected.

```json
{ "files": ["places.sqlite.zst"], "channel": "quarterly" }
```

Free requests for `monthly` return `403 PRO_REQUIRED_FOR_MONTHLY_UPDATES`. A third distinct Free region returns `403 REGION_QUOTA_EXCEEDED`. A concurrent change to the selected build returns `409 REGION_BUILD_CHANGED`. Refresh the manifest before retrying. The following example abbreviates the signed GET URL. Treat the complete URL as a credential. Only the URL carries the signed object path.

```json
{
  "region_id": "in-tamil-nadu",
  "build_id": "20261201T000000Z",
  "build_date": "2026-12-01T00:00:00Z",
  "channel": "quarterly",
  "tier": "FREE",
  "expires_in_seconds": 900,
  "expires_at": "2026-12-20T10:30:30.000Z",
  "quota": {
    "unlimited": false,
    "max_regions": 2,
    "used_regions": 1,
    "remaining_regions": 1,
    "claimed_region_ids": ["in-tamil-nadu"],
    "update_cadence": "quarterly"
  },
  "files": [
    {
      "filename": "places.sqlite.zst",
      "role": "search",
      "url": "https://example.invalid/signed-url",
      "sha256": "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
      "uncompressed_sha256": "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee",
      "compressed_bytes": 18000000,
      "uncompressed_bytes": 50000000,
      "compression": "zstd"
    }
  ]
}
```

The `uncompressed_sha256` field is required for `zstd` and optional for `none`.

### `POST /v1/route`

Proxies validated Valhalla JSON routing requests to `${STADIA_API_BASE_URL}/route/v1`.

- Requires `Content-Type: application/json` and body size `<= 16 KB`.
- Validates `locations` (`2..4` waypoints for `FREE`/`PRO_LIFETIME`, `2..20` for `PRO_SUBSCRIPTION`, finite `lat` in `[-90, 90]`, `lon` in `[-180, 180]`, optional `heading` in `[0, 360]`), allowlisted `costing` (`motorcycle`, `bicycle`, `motor_scooter`, `auto`, `pedestrian`), `directions_options`, and numeric/boolean `costing_options`.
- Traffic gating: when `ENABLE_STADIA_TRAFFIC` is `"false"` (default) or the caller is not `PRO_SUBSCRIPTION`, any client-supplied `date_time` and `speed_types` fields are stripped (`X-RideHud-Traffic-Enabled: false`). When `ENABLE_STADIA_TRAFFIC` is `"true"` and the caller is `PRO_SUBSCRIPTION`, live traffic options are applied (`X-RideHud-Traffic-Enabled: true`).
- Response headers: `X-RideHud-Tier`, `X-RideHud-Traffic-Enabled`, `X-RideHud-Quota-Limit`, `X-RideHud-Quota-Remaining`, `X-RideHud-Quota-Reset`. For both route and search, Stadia 401, 403, 429, 5xx and network failures (including an interrupted response body) refund the reserved trial slot and return HTTP 502. Other upstream client errors such as 400 and 422 retain their status and consume a trial request. The Worker still returns its own authentication and quota errors directly.

### `GET /v1/search`

Proxies Pelias Geocoding v2 requests to Stadia Maps using the shared monthly trial pool.

- Query parameters:
  - `text` (required): 2 to 120 printable characters.
  - `mode` (optional): `"search"` (default, forwards to `/geocoding/v2/search` with full GeoJSON point geometries) or `"autocomplete"` (forwards to `/geocoding/v2/autocomplete`, whose results have no coordinates). The app uses `"autocomplete"`: it finds shops and landmarks such as "Mysore Palace" that full search reduces to "Mysore", for 1 Stadia credit instead of 20. When it finds nothing, as for street addresses, the Worker repeats the request as a full search within the same trial request.
  - `size` (optional): integer `1..10` (default `6`).
  - `focus.point.lat` and `focus.point.lon` (optional pair): finite WGS84 coordinates.
  - `layers` (optional): comma-separated allowlisted Pelias layers.
  - `boundary.country` (optional): comma-separated ISO-3166 country codes.
  - `lang` (optional): BCP-47 language for place names (default `en`). Geocoding v2 has no default of its own and otherwise mixes local scripts into names.
- Any client-supplied `api_key` parameter is ignored and stripped before forwarding.
- Response headers: `X-RideHud-Tier`, `X-RideHud-Search-Mode` (the mode that produced the results), `X-RideHud-Quota-Limit`, `X-RideHud-Quota-Remaining`, `X-RideHud-Quota-Reset`.

### `GET /v1/place`

Looks up the coordinates of one autocomplete result through `/geocoding/v2/place_details`, which costs 20 Stadia credits per ID. It uses one request from the shared monthly trial pool.

- `id` (required): one `gid` from `/v1/search`. Commas are rejected, because Stadia bills every ID in a list.
- `lang` (optional): as for `/v1/search`.

### `POST /v1/account/delete`

Deletes the rider's account at Firebase and then the rider's `SubjectQuota` object. It needs the ID token of a sign-in made just now in `Authorization` and no app attestation, so that a rider can leave even when Google does not vouch for the phone. The body is `{"apiKey": "<Firebase web API key>"}`, the public key the app was built with. It answers 204, also when the account was already gone.

| Status | Code | Meaning |
|---|---|---|
| 400 | `INVALID_REQUEST` | The body is missing or malformed |
| 401 | `RIDER_REQUIRED` | The ID token is missing or invalid |
| 401 | `SIGN_IN_AGAIN` | Firebase wants a newer sign-in |
| 502 | `ACCOUNT_DELETION_FAILED` | Firebase did not delete the account, and nothing was erased |

See [account deletion](account-deletion.md) for the whole flow.

### Group rides

The paths under `/v1/rides` and `/v1/blocks` are off by default and have their own page: [group rides server interface](group-rides-server.md).

## Android Client Proxy Seam

The Android `:app` module integrates with the backend proxy without breaking local developer Stadia keys or altering Milestone 4 offline storage:

- `app/build.gradle.kts` exposes `BuildConfig.BACKEND_PROXY_URL` from `-PRIDEHUD_BACKEND_PROXY_URL=...` or git-ignored `local.properties` (`RIDEHUD_BACKEND_PROXY_URL=...`), while keeping `BuildConfig.STADIA_MAPS_API_KEY` restricted to local `debug` builds and always empty in `release`.
- `BackendProxyConfig` (`app/src/main/java/net/techbuz/ridehud/data/navigation/BackendProxyConfig.kt`) provides the endpoint URL builders (`/v1/route`, `/v1/search`, `/v1/regions/catalog`, `/v1/regions/:regionId/manifest`, `/v1/regions/:regionId/download-urls`) and `BackendProxyAuthProvider` for attaching bearer, Firebase App Check, Play Integrity, and Play Billing headers.
- `StadiaValhallaRoutingProvider` and `StadiaPeliasGeocoder` select direct Stadia requests when `apiKey` is non-blank (local debug), switch to `BackendProxyConfig` with auth headers when `apiKey` is blank and `proxyConfig` is configured (release builds), and preserve offline/local fallback behavior when neither is configured.
- `StadiaPeliasGeocoder.parsePeliasGeoJson` accepts both Pelias v1 (`id`, `label`) and Stadia Geocoding v2 (`gid`, `formatted_address_line`, `coarse_location`) feature properties.
- `AppContainer` shares the same `BackendProxyConfig` with the region client. Its `RegionAuthHeadersProvider` reads fresh headers for each catalog, manifest and grant request. Region, route and search proxy clients reject redirects to keep attestation and purchase headers on the configured origin. The separate R2 downloader receives only the signed URL and grant headers. Worker grants sign the host and require no extra headers, so the downloader can set its own Range header.
- See [Play proxy setup](firebase-setup.md#7-play-proxy-access) for credentials, renewal, sign-out and offline behavior. The shared offline catalog omits rider-specific claims and availability.

### M6B ownership contract

`AppContainer.proxySubject` is a nullable state flow of the same subject string for the locally verified session. It is null without a usable configured session. The Worker independently derives identity from the signed token. Require `riderVerified === true` before accepting a receipt, and compare the verified Play account binding to the lowercase hexadecimal SHA-256 of the UTF-8 subject. Receipt ownership and billing implementation belong to M6B.

`AppContainer` passes `appContext, proxySubject, proxyAuth, appScope` to both flavors of `EntitlementRepositoryFactory.create`. The entitlement request uses `proxyAuth.getHeaders()` for fresh nonbilling credentials. For region, Stadia and group ride leader requests, the session calls `entitlements.purchaseHeaders(expectedSubject)` with the original subject, which returns empty headers for an absent or mismatched owner. Only `playPurchaseToken`, `playProductId` and `playPurchaseType` are copied. A session change during refresh, attestation or purchase lookup aborts header assembly.

## License

`backend/worker/` is licensed under the GNU Affero General Public License v3.0 or later (`backend/worker/LICENSE`, `"license": "AGPL-3.0-or-later"` in `package.json`), while the rest of the repository is GPLv3. AGPL section 13 means anyone who runs a modified copy as a network service must offer its source to that service's users; plain GPLv3 would let them keep server-side changes private. The license covers the code only: the Stadia key, R2 signing credentials, Play and Firebase secrets and the region packs stay in Wrangler secrets and the private bucket, so a copy of the Worker cannot use RideHud's accounts. The app and the Worker are separate programs that exchange JSON over HTTP, so the two licenses do not conflict. `CLA.md` grants contributions to `backend/` under AGPLv3 as well as GPLv3.
