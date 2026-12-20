# Radr Backend Proxy (Cloudflare Worker + Private R2 + Stadia Maps)

Last updated: 2026-12-20. This document specifies the architecture, deployment setup, Cloudflare bindings, secrets, privacy rules, and HTTP API contract for the Milestone 5 backend proxy under `backend/worker/` and the Android client proxy seam under `app/src/main/java/com/radr/app/data/navigation/`.

## Architecture Overview

Radr ships zero Stadia Maps API keys in release APKs (`BuildConfig.STADIA_MAPS_API_KEY` is always empty in `release` builds) and stores regional offline packs (`map.pmtiles`, `valhalla_tiles.tar.zst`, `places.sqlite.zst`, `manifest.json`) in a private Cloudflare R2 bucket. The Cloudflare Worker in `backend/worker/` sits in front of both R2 and Stadia Maps to enforce client attestation, Google Play Billing entitlements, tier quotas, rate limits, and privacy-safe logging.

- **Attestation and entitlement middleware**: Verifies Firebase App Check RS256 JWTs (`X-Firebase-AppCheck` or `Authorization: Bearer`) or Google Play Integrity tokens (`X-Play-Integrity-Token`) alongside optional Google Play Billing receipts (`X-Play-Purchase-Token`), caching verified tiers in `ENTITLEMENT_KV` with a short TTL (default 300 seconds).
- **Private R2 presigning**: Serves `GET /v1/regions/catalog` and `POST /v1/regions/:regionId/download-urls`, issuing short-lived AWS Signature Version 4 (S3v4) presigned GET URLs using Web Crypto (`crypto.subtle`) without exposing raw R2 keys or bucket credentials.
- **Stadia Maps proxy**: Proxies `POST /v1/route` (Valhalla) and `GET /v1/search` (Pelias v2 Search and Autocomplete v2) using the server-side `STADIA_MAPS_API_KEY` sent via `Authorization: Stadia-Auth <key>` so the key never appears in upstream URLs.
- **Zero-PII observability**: Logs only request metadata (request ID, method, route pattern, status, duration, tier, 8-char subject hash prefix, and error code). Raw search queries, latitude/longitude coordinates, JWTs, purchase tokens, API keys, and S3v4 signatures are never logged and are actively redacted from error diagnostics.

## Tier Enforcement Matrix

| Capability | `FREE` | `PRO_LIFETIME` | `PRO_SUBSCRIPTION` |
|---|---|---|---|
| Regional R2 pack slots | Max 2 distinct regions (`REGION_QUOTA_EXCEEDED` on 3rd) | Unlimited | Unlimited |
| Regional R2 update cadence | Quarterly releases (`2026-Q4`, etc.); requesting `monthly` returns `403` | Monthly releases (latest) | Monthly releases (latest) |
| Online Stadia `/v1/route` + `/v1/search` | 15 requests/month combined trial pool per attested device/user | 15 requests/month combined trial pool (Lifetime covers offline/local Pro only) | Unlimited (subject to per-minute abuse rate limit) |
| Stadia Adaptive Traffic (`ENABLE_STADIA_TRAFFIC`) | Always disabled | Always disabled | Enabled only when `ENABLE_STADIA_TRAFFIC="true"` |
| Per-minute burst rate limit | `FREE_RATE_LIMIT_PER_MIN` (default `12`) | `PRO_RATE_LIMIT_PER_MIN` (default `60`) | `PRO_RATE_LIMIT_PER_MIN` (default `60`) |

## Setup, Bindings, and Secrets

### Local Development and Testing

Run all commands from `backend/worker/`:

```bash
cd backend/worker
npm install
npm run typecheck
npm test
```

For local `wrangler dev`, copy `.env.example` to git-ignored `.dev.vars` and fill in development credentials:

```bash
cp .env.example .dev.vars
npm run dev
```

### Cloudflare Resource Bindings (`backend/worker/wrangler.toml`)

Provision the private R2 bucket and two KV namespaces in Cloudflare, then update the namespace IDs in `backend/worker/wrangler.toml`:

| Binding | Type | Purpose |
|---|---|---|
| `REGION_BUCKET` | R2 Bucket | Private bucket (`radr-regions-private`) holding `catalog.json` and regional artifacts under `regions/<regionId>/<releaseId>/...`. |
| `ENTITLEMENT_KV` | KV Namespace | Short-TTL cache for verified Play Billing tiers (`ent:<subjectHash>:<receiptDigest>`), Firebase App Check JWKS, and Google OAuth2 service account tokens. |
| `QUOTA_KV` | KV Namespace | Tracks Free claimed region slots (`r2-regions:<subjectHash>`), monthly Stadia trial counts (`trial:<YYYY-MM>:<subjectHash>`), and per-minute rate-limit counters (`rl:<minute>:<subjectHash>`). |

### Non-Secret Environment Variables (`[vars]` in `wrangler.toml`)

| Variable | Default | Description |
|---|---|---|
| `STADIA_API_BASE_URL` | `https://api.stadiamaps.com` | Upstream Stadia Maps base URL (can later be swapped to a self-hosted Valhalla/Photon origin). |
| `ENABLE_STADIA_TRAFFIC` | `"false"` | Opt-in flag enabling Valhalla `date_time` + `speed_types` live traffic for `PRO_SUBSCRIPTION`. Off by default because traffic data needs a paid Stadia Maps plan. |
| `R2_BUCKET_NAME` | `radr-regions-private` | Bucket name included in S3v4 presigned path-style URLs. |
| `R2_CATALOG_KEY` | `catalog.json` | R2 object key containing the published region catalog JSON. |
| `R2_PRESIGN_TTL_SECONDS` | `"900"` | Presigned R2 GET URL lifetime in seconds (clamped to `[60, 3600]`). |
| `ENTITLEMENT_CACHE_TTL_SECONDS` | `"300"` | KV TTL in seconds for verified Play Billing tiers (clamped to `[60, 3600]`). |
| `FREE_REGION_QUOTA` | `"2"` | Maximum distinct regions allowed on the `FREE` tier. |
| `FREE_MONTHLY_TRIAL_QUOTA` | `"15"` | Combined monthly `/v1/route` + `/v1/search` requests for `FREE` and `PRO_LIFETIME`. |
| `FREE_RATE_LIMIT_PER_MIN` | `"12"` | Per-minute rate limit for `FREE` subjects. |
| `PRO_RATE_LIMIT_PER_MIN` | `"60"` | Per-minute rate limit for Pro subjects. |
| `ANDROID_PACKAGE_NAME` | `com.radr.app` | Android package name verified against Play Integrity and Play Billing APIs. |

### Production Secrets (`wrangler secret put`)

Never commit secrets to git. Upload each secret with `npx wrangler secret put <NAME>` from `backend/worker/`:

- `STADIA_MAPS_API_KEY`: Server-side Stadia Maps API key.
- `R2_ACCOUNT_ID`: Cloudflare account ID used to build `<accountId>.r2.cloudflarestorage.com`.
- `R2_ACCESS_KEY_ID`: Scoped read-only R2 S3 API access key ID for `REGION_BUCKET`.
- `R2_SECRET_ACCESS_KEY`: Scoped read-only R2 S3 API secret key for `REGION_BUCKET`.
- `FIREBASE_PROJECT_NUMBER`: Numeric Firebase project number used to verify App Check JWT `iss` and `aud`.
- `GOOGLE_SERVICE_ACCOUNT_EMAIL`: Google Cloud service account email authorized for Google Play Developer API and Play Integrity API.
- `GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY`: PKCS#8 PEM private key for the service account above.
- `PLAY_PRO_SUBSCRIPTION_IDS`: Comma-separated Google Play subscription product IDs (default `radr_pro_annual,radr_pro_monthly`).
- `PLAY_PRO_LIFETIME_IDS`: Comma-separated Google Play one-time Lifetime product IDs (default `radr_pro_lifetime`).

## Request Headers

All `/v1/*` endpoints require a valid client attestation header and accept optional Play Billing receipt headers:

| Header | Required | Description |
|---|---|---|
| `X-Firebase-AppCheck` | Yes (or `Authorization: Bearer` or `X-Play-Integrity-Token`) | Firebase App Check RS256 JWT verified against Firebase JWKS. |
| `Authorization` | Optional | `Bearer <jwt>` accepted as an alias for `X-Firebase-AppCheck`. |
| `X-Play-Integrity-Token` | Optional | Raw Google Play Integrity token decoded via Play Integrity API when App Check is not used. |
| `X-Play-Purchase-Token` | Optional | Google Play Billing purchase token verified via Play Developer API to resolve `PRO_SUBSCRIPTION` or `PRO_LIFETIME`. |
| `X-Play-Product-Id` | Optional | Play Store product ID associated with `X-Play-Purchase-Token` (required for `inapp` lifetime unlocks). |
| `X-Play-Purchase-Type` | Optional | `"subscription"` or `"inapp"`. |

## HTTP API Contract

All responses include `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`, `X-Request-Id`, `X-RateLimit-Limit`, and `X-RateLimit-Remaining`. Errors return a consistent JSON envelope:

```json
{
  "error": {
    "code": "TRIAL_QUOTA_EXCEEDED",
    "message": "Monthly free online trial quota reached. Use downloaded offline regions or upgrade to Radr Pro.",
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
{ "status": "ok", "service": "radr-backend-proxy" }
```

### `GET /v1/regions/catalog`

Returns the regional pack catalog shaped for the caller's tier (`quarterly` release metadata for `FREE`, `monthly` release metadata for `PRO_LIFETIME` and `PRO_SUBSCRIPTION`). Internal R2 `objectKey` values are stripped.

- Response headers: `X-Radr-Tier`, `X-Radr-Update-Cadence`.
- Response body includes `schemaVersion`, `generatedAt`, `tier`, `quota` (`maxRegions`, `usedRegions`, `remainingRegions`, `claimedRegionIds`, `updateCadence`), and `regions[]`.

### `POST /v1/regions/:regionId/download-urls`

Generates short-lived S3v4 presigned GET URLs for a region's artifacts after validating `regionId`, tier update cadence, and Free 2-region slot quota.

- Optional JSON body (`max 4 KB`):

```json
{
  "artifacts": ["pmtiles", "valhalla", "places", "manifest"],
  "channel": "quarterly"
}
```

- `channel` defaults to `"quarterly"` for `FREE` and `"monthly"` for Pro. Requesting `"monthly"` on `FREE` returns `403 PRO_REQUIRED_FOR_MONTHLY_UPDATES`. Requesting a 3rd distinct region on `FREE` returns `403 REGION_QUOTA_EXCEEDED`. Re-downloading an already-claimed region is permitted.
- Response body (`200 OK`):

```json
{
  "regionId": "in-tn",
  "releaseId": "2026-Q4",
  "channel": "quarterly",
  "tier": "FREE",
  "expiresInSeconds": 900,
  "expiresAt": "2026-12-20T10:30:30.000Z",
  "quota": {
    "unlimited": false,
    "maxRegions": 2,
    "usedRegions": 1,
    "remainingRegions": 1,
    "claimedRegionIds": ["in-tn"]
  },
  "files": {
    "pmtiles": {
      "url": "https://<accountId>.r2.cloudflarestorage.com/radr-regions-private/regions/in-tn/2026-Q4/map.pmtiles?X-Amz-Algorithm=AWS4-HMAC-SHA256&...",
      "fileName": "in-tn-2026-Q4.pmtiles",
      "sha256": "aaaa...",
      "sizeBytes": 210000000
    }
  }
}
```

### `POST /v1/route`

Proxies validated Valhalla JSON routing requests to `${STADIA_API_BASE_URL}/route/v1`.

- Requires `Content-Type: application/json` and body size `<= 16 KB`.
- Validates `locations` (`2..4` waypoints for `FREE`/`PRO_LIFETIME`, `2..20` for `PRO_SUBSCRIPTION`, finite `lat` in `[-90, 90]`, `lon` in `[-180, 180]`, optional `heading` in `[0, 360]`), allowlisted `costing` (`motorcycle`, `bicycle`, `motor_scooter`, `auto`, `pedestrian`), `directions_options`, and numeric/boolean `costing_options`.
- Traffic gating: when `ENABLE_STADIA_TRAFFIC` is `"false"` (default) or the caller is not `PRO_SUBSCRIPTION`, any client-supplied `date_time` and `speed_types` fields are stripped (`X-Radr-Traffic-Enabled: false`). When `ENABLE_STADIA_TRAFFIC` is `"true"` and the caller is `PRO_SUBSCRIPTION`, live traffic options are applied (`X-Radr-Traffic-Enabled: true`).
- Response headers: `X-Radr-Tier`, `X-Radr-Traffic-Enabled`, `X-Radr-Quota-Limit`, `X-Radr-Quota-Remaining`, `X-Radr-Quota-Reset`. Upstream 5xx or network failures automatically refund the reserved trial slot.

### `GET /v1/search`

Proxies Pelias Geocoding v2 requests to Stadia Maps using the shared monthly trial pool.

- Query parameters:
  - `text` (required): 2 to 120 printable characters.
  - `mode` (optional): `"search"` (default, forwards to `/geocoding/v2/search` with full GeoJSON point geometries) or `"autocomplete"` (forwards to `/geocoding/v2/autocomplete` for low-credit keystroke suggestions).
  - `size` (optional): integer `1..10` (default `6`).
  - `focus.point.lat` and `focus.point.lon` (optional pair): finite WGS84 coordinates.
  - `layers` (optional): comma-separated allowlisted Pelias layers.
  - `boundary.country` (optional): comma-separated ISO-3166 country codes.
- Any client-supplied `api_key` parameter is ignored and stripped before forwarding.
- Response headers: `X-Radr-Tier`, `X-Radr-Search-Mode`, `X-Radr-Quota-Limit`, `X-Radr-Quota-Remaining`, `X-Radr-Quota-Reset`.

## Android Client Proxy Seam

The Android `:app` module integrates with the backend proxy without breaking local developer Stadia keys or altering Milestone 4 offline storage:

- `app/build.gradle.kts` exposes `BuildConfig.BACKEND_PROXY_URL` from `-PRADR_BACKEND_PROXY_URL=...` or git-ignored `local.properties` (`RADR_BACKEND_PROXY_URL=...`), while keeping `BuildConfig.STADIA_MAPS_API_KEY` restricted to local `debug` builds and always empty in `release`.
- `BackendProxyConfig` (`app/src/main/java/com/radr/app/data/navigation/BackendProxyConfig.kt`) provides the endpoint URL builders (`/v1/route`, `/v1/search`, `/v1/regions/catalog`, `/v1/regions/:regionId/download-urls`) and `BackendProxyAuthProvider` for attaching bearer, Firebase App Check, Play Integrity, and Play Billing headers.
- `StadiaValhallaRoutingProvider` and `StadiaPeliasGeocoder` select direct Stadia requests when `apiKey` is non-blank (local debug), switch to `BackendProxyConfig` with auth headers when `apiKey` is blank and `proxyConfig` is configured (release builds), and preserve offline/local fallback behavior when neither is configured.
- `StadiaPeliasGeocoder.parsePeliasGeoJson` accepts both Pelias v1 (`id`, `label`) and Stadia Geocoding v2 (`gid`, `formatted_address_line`, `coarse_location`) feature properties.
- Milestone 6 wires the `play` flavor's live Firebase App Check / Play Integrity token provider and Google Play Billing receipt tokens into `BackendProxyAuthProvider` inside `AppContainer`.
