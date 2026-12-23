# GitHub Actions Infrastructure Workflows

Last updated: 2026-12-23. This guide documents the manual (`workflow_dispatch`) GitHub Actions workflows for seeding isolated staging region packs and deploying the Cloudflare Worker.

Both workflows use GitHub Environments (`staging` and `production`) for credential isolation, default to `dry_run: true`, pin third-party actions by full commit SHA, and refuse cross-environment resource mixing.

## Workflows Overview

| Workflow | File | Target Environments | Purpose |
|---|---|---|---|
| Seed staging packs | [`.github/workflows/seed-staging-packs.yml`](../.github/workflows/seed-staging-packs.yml) | `staging` | Copies selected verified packs (for example `in-tamil-nadu,in-puducherry`) from `radr-packs` into `radr-packs-staging` under prefix `staging`, replacing the listed regions, re-verifying SHA-256 digests and publishing a staging `catalog.json` via [`tools/region-builder/radr_region_builder/promote.py`](../tools/region-builder/radr_region_builder/promote.py). |
| Deploy backend worker | [`.github/workflows/deploy-worker.yml`](../.github/workflows/deploy-worker.yml) | `staging`, `production` | Runs Worker typecheck and unit tests in an unprivileged job, renders an ephemeral Wrangler JSON config from the environment's checked-in template via [`tools/deploy/render_worker_config.py`](../tools/deploy/render_worker_config.py), atomically deploys code and runtime secrets via `wrangler deploy --secrets-file`, and checks `GET /health` (200) and unauthenticated `GET /v1/regions/catalog` (401). |

The renderer starts from [`wrangler.staging.json`](../backend/worker/wrangler.staging.json) for `staging` and [`wrangler.toml`](../backend/worker/wrangler.toml) for `production`. The template owns the Worker name, bucket, prefix, Durable Object and migration. The renderer adds only the KV ID, the route and optional variable overrides, then forces `preview_urls` off. `workers_dev` stays off too, unless staging is given a `WORKERS_DEV_SUBDOMAIN`. This replaces the private config copy described in [region download staging](region-staging.md) when deploying from GitHub, and the checked-in templates stay untouched.

Before deploying, [`tools/deploy/check_live_target.py`](../tools/deploy/check_live_target.py) asks Cloudflare for the title of the configured KV namespace and stops unless it is `radr-entitlement-staging` or `radr-entitlement-production` for that environment. A dry run makes the same check when `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID` are both set, and otherwise warns that it was skipped. The hostname rule below matters because Wrangler takes over an existing custom domain or DNS record without asking when it runs in GitHub Actions.

GitHub only displays `workflow_dispatch` workflows in the Actions tab once the workflow files exist on the repository default branch (`development`). Production runs are refused unless dispatched from `main`, so both the workflow and the renderer must reach `main` in a release first. Configure branch restrictions and required reviewers on the `production` GitHub Environment under **Settings > Environments**.

## GitHub Environment Configuration

Create two GitHub Environments in **Settings > Environments**: `staging` and `production` (add required reviewers and restrict deployment branches to `main` on `production`).

### Environment Variables (Non-Secret)

Set exactly one of `WORKER_CUSTOM_DOMAIN`, `WORKER_ROUTE_PATTERN` or `WORKERS_DEV_SUBDOMAIN` in each environment. A custom domain or route needs a domain that is active in the same Cloudflare account as the Worker.

| Variable | `staging` Example | `production` Example | Used By |
|---|---|---|---|
| `WORKER_NAME` | `radr-backend-proxy-staging` | `radr-backend-proxy` | `deploy-worker.yml` (optional; must equal the template) |
| `R2_BUCKET_NAME` | `radr-packs-staging` | `radr-packs` | `deploy-worker.yml` (optional; must equal the template) |
| `R2_PREFIX` | `staging` | *(empty)* | `deploy-worker.yml` (optional; must equal the template) |
| `ENTITLEMENT_KV_ID` | `<32-hex staging KV namespace ID>` | `<32-hex production KV namespace ID>` | `deploy-worker.yml` |
| `WORKER_CUSTOM_DOMAIN` | `staging-api.example.com` | `api.example.com` | `deploy-worker.yml` (recommended; omit if using zone route below). A staging hostname must contain `staging` and a production one must not |
| `WORKER_ROUTE_PATTERN` | `staging-api.example.com/*` | `api.example.com/*` | `deploy-worker.yml` (alternative to `WORKER_CUSTOM_DOMAIN`; must end in `/*` and sit inside the zone). It follows the same hostname rule and needs an existing proxied DNS record, because a route does not create one |
| `WORKER_ROUTE_ZONE_NAME` | `example.com` | `example.com` | `deploy-worker.yml` (required with `WORKER_ROUTE_PATTERN`) |
| `WORKERS_DEV_SUBDOMAIN` | `radr` | *(refused)* | `deploy-worker.yml` (alternative to a domain, staging only). The account's `workers.dev` name without the suffix, chosen first under **Workers & Pages** in the dashboard. The Worker is then served at `https://radr-backend-proxy-staging.<name>.workers.dev` |
| `SOURCE_R2_BUCKET` | `radr-packs` | *(not used)* | `seed-staging-packs.yml` (defaults to `radr-packs`) |
| `SOURCE_R2_PREFIX` | *(empty)* | *(not used)* | `seed-staging-packs.yml` |
| `ANDROID_PACKAGE_NAME` | `com.radr.app` (or approved staging app ID) | `com.radr.app` | `deploy-worker.yml` (optional override) |
| `ENABLE_STADIA_TRAFFIC` | `false` | `false` | `deploy-worker.yml` (optional; keep `false` unless paid traffic tier is approved) |

### Environment Secrets

Keep Worker read-only tokens and builder read/write tokens strictly separate by secret name so a Worker deploy can never receive write keys.

| Secret | Scope / Permission | `staging` | `production` | Used By |
|---|---|---|---|---|
| `CLOUDFLARE_ACCOUNT_ID` | 32-char hex Cloudflare account ID | Required | Required | `deploy-worker.yml` |
| `CLOUDFLARE_API_TOKEN` | Cloudflare API token (`Account: Workers Scripts Edit`, `Account: Workers KV Storage Edit`, and, with a custom domain or route, `Zone: Workers Routes Edit`) | Required | Required | `deploy-worker.yml` |
| `R2_ACCOUNT_ID` | 32-char hex Cloudflare account ID | Required | Required | Both workflows |
| `R2_ACCESS_KEY_ID` | Worker **`Object Read only`** S3 Access Key ID scoped strictly to that environment's bucket (`radr-packs-staging` or `radr-packs`) | Required | Required | `deploy-worker.yml` |
| `R2_SECRET_ACCESS_KEY` | Worker **`Object Read only`** S3 Secret Access Key | Required | Required | `deploy-worker.yml` |
| `BUILDER_R2_ACCESS_KEY_ID` | Builder **`Object Read & Write`** S3 Access Key ID scoped strictly to `radr-packs-staging` | Required | *(not used)* | `seed-staging-packs.yml` |
| `BUILDER_R2_SECRET_ACCESS_KEY` | Builder **`Object Read & Write`** S3 Secret Access Key for `radr-packs-staging` | Required | *(not used)* | `seed-staging-packs.yml` |
| `SOURCE_R2_ACCESS_KEY_ID` | **`Object Read only`** S3 Access Key ID scoped strictly to `radr-packs` | Required | *(not used)* | `seed-staging-packs.yml` |
| `SOURCE_R2_SECRET_ACCESS_KEY` | **`Object Read only`** S3 Secret Access Key for `radr-packs` | Required | *(not used)* | `seed-staging-packs.yml` |
| `FIREBASE_PROJECT_ID` | Firebase project ID that rider ID tokens are issued for | Required | Required | `deploy-worker.yml` |
| `FIREBASE_PROJECT_NUMBER` | Numeric Firebase project number for App Check verification | Required for App Check | Required for App Check | `deploy-worker.yml` |
| `FIREBASE_APP_ID` | Android App ID (`1:<project-number>:android:<suffix>`) allowed to present App Check tokens | Required for App Check | Required for App Check | `deploy-worker.yml` |
| `STADIA_MAPS_API_KEY` | Stadia Maps server-side API key for `/v1/route` and `/v1/search` | Optional | Required for online routing/search | `deploy-worker.yml` |
| `GOOGLE_SERVICE_ACCOUNT_EMAIL` | Google Play Integrity / Play Billing service account email | Required for raw Play Integrity or Play Billing | Required for raw Play Integrity or Play Billing | `deploy-worker.yml` |
| `GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY` | PEM private key matching `GOOGLE_SERVICE_ACCOUNT_EMAIL` | Required with SA email | Required with SA email | `deploy-worker.yml` |
| `PLAY_PRO_SUBSCRIPTION_IDS` | Comma-separated Play subscription product IDs | Optional (needs the service account) | Required to sell subscriptions | `deploy-worker.yml` |
| `PLAY_PRO_LIFETIME_IDS` | Comma-separated Play one-time product IDs, disjoint from the subscription IDs | Optional (needs the service account) | Required to sell Lifetime | `deploy-worker.yml` |

The Firebase identifiers and Play product IDs are not confidential, but they are stored as secrets because the Worker contract in [backend setup](backend-proxy.md#production-secrets-wrangler-secret-put) lists them that way, and one name cannot be both a Worker variable and a Worker secret. Every protected request needs a rider ID token for `FIREBASE_PROJECT_ID`, so it is required with either attestation method. The render step rejects a missing project ID, an incomplete App Check pair, or an App ID from another project number. The post-deploy smoke check cannot catch those mistakes, because a Worker without them also answers 401.

`sync_secrets: true` adds and updates secrets but never deletes one: after removing a GitHub secret, also run `npx wrangler secret delete <NAME> --name <worker>`. With `sync_secrets: false` the deploy keeps the Worker's existing secrets, skips the render checks above, and stops if the Worker does not already hold its R2 credentials, `FIREBASE_PROJECT_ID` and one complete attestation provider. Nothing can confirm that `FIREBASE_PROJECT_ID` names the same project as the App Check pair, so compare those by hand.

## One-Time Setup Prerequisites

### 1. Create the Staging KV Namespace

Run once locally after `npx wrangler login`, decline any offer to update the config file, keep the title exactly as shown because the deploy checks it, then copy the returned 32-hex ID into the `staging` Environment variable `ENTITLEMENT_KV_ID`:

```bash
cd backend/worker
npx wrangler kv namespace create radr-entitlement-staging
```

Create a separate namespace later for `production` titled `radr-entitlement-production` so staging and production never share KV state.

### 2. Create the Read-Only Source Token for `seed-staging-packs.yml`

In Cloudflare Dashboard under **R2 object storage > Overview > Manage R2 API Tokens**, create an **`Object Read only`** token scoped strictly to `radr-packs` (for example `radr-packs-staging-seed-ro`) and save its credentials in the `staging` Environment as `SOURCE_R2_ACCESS_KEY_ID` and `SOURCE_R2_SECRET_ACCESS_KEY`. Do not reuse the `radr-packs` read/write builder token in the `staging` Environment.

## Running Safely

1. Always run each workflow first with `dry_run: true` (the default) and review the job summary and rendered plan. The seed dry run reads each source manifest and the staging catalog, so it also catches a mistyped build ID and an unreadable bucket. It does not prove that the builder key can write.
2. For staging rollout: run **Seed staging packs** with `regions: in-tamil-nadu,in-puducherry` (`dry_run: true`, then `dry_run: false`), then run **Deploy backend worker** with `environment: staging` (`dry_run: true`, then `dry_run: false`) and confirm the post-deploy smoke step passes (`GET /health=200`, unauthenticated `GET /v1/regions/catalog=401`).

## Local Verification of Workflow Helpers

Both workflow helpers are covered by offline unit tests (zero network calls):

```bash
python3 -m unittest discover -s tools/deploy/tests -v
tools/region-builder/build.sh --no-build --dev test -k promote
```
