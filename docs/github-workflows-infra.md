# GitHub Actions Infrastructure Workflows

Last updated: 2026-12-24. This guide documents the GitHub Actions workflows that build region packs, seed isolated staging region packs and deploy the Cloudflare Worker.

All of them use GitHub Environments (`staging` and `production`) for credential isolation, pin third-party actions by full commit SHA, and refuse cross-environment resource mixing.

## Workflows Overview

| Workflow | File | Target Environments | Purpose |
|---|---|---|---|
| Build region packs | [`.github/workflows/build-region-packs.yml`](../.github/workflows/build-region-packs.yml) | `staging` | Builds every enabled region (or a chosen list) on free runners on the 5th of each month, and publishes to `ridehud-packs-staging` under prefix `staging`. See [Monthly region builds](#monthly-region-builds). |
| Seed staging packs | [`.github/workflows/seed-staging-packs.yml`](../.github/workflows/seed-staging-packs.yml) | `staging` | Copies selected verified packs (for example `in-tamil-nadu,in-puducherry`) from `ridehud-packs` into `ridehud-packs-staging` under prefix `staging`, replacing the listed regions, re-verifying SHA-256 digests and publishing a staging `catalog.json` via [`tools/region-builder/ridehud_region_builder/promote.py`](../tools/region-builder/ridehud_region_builder/promote.py). |
| Deploy backend worker | [`.github/workflows/deploy-worker.yml`](../.github/workflows/deploy-worker.yml) | `staging`, `production` | Runs Worker typecheck and unit tests in an unprivileged job, renders an ephemeral Wrangler JSON config from the environment's checked-in template via [`tools/deploy/render_worker_config.py`](../tools/deploy/render_worker_config.py), atomically deploys code and runtime secrets via `wrangler deploy --secrets-file`, and checks `GET /health` (200) and unauthenticated `GET /v1/regions/catalog` (401). |
| Deploy invite page | [`.github/workflows/deploy-invite-page.yml`](../.github/workflows/deploy-invite-page.yml) | `staging`, `production` | Publishes the page behind group ride invites as a Worker of its own. Both environments deploy the same page; see [its runbook](group-rides-invite-page.md#deploy). |

The renderer starts from [`wrangler.staging.json`](../backend/worker/wrangler.staging.json) for `staging` and [`wrangler.toml`](../backend/worker/wrangler.toml) for `production`. The template owns the Worker name, bucket, prefix, Durable Objects and migrations. The renderer adds only the KV ID, the route and optional variable overrides, then forces `preview_urls` off. `workers_dev` stays off too, unless the environment sets `WORKERS_DEV_SUBDOMAIN`. This replaces the private config copy described in [region download staging](region-staging.md) when deploying from GitHub, and the checked-in templates stay untouched.

Before deploying, [`tools/deploy/check_live_target.py`](../tools/deploy/check_live_target.py) asks Cloudflare for the title of the configured KV namespace and stops unless it is `ridehud-entitlement-staging` or `ridehud-entitlement-production` for that environment. A dry run makes the same check when `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID` are both set, and otherwise warns that it was skipped. The hostname rule below matters because Wrangler takes over an existing custom domain or DNS record without asking when it runs in GitHub Actions.

GitHub only displays `workflow_dispatch` workflows in the Actions tab once the workflow files exist on the repository default branch (`development`). Production runs are refused unless dispatched from `main`, so both the workflow and the renderer must reach `main` in a release first. Configure branch restrictions and required reviewers on the `production` GitHub Environment under **Settings > Environments**.

## First-Time Setup

Do this once for each environment. The steps set up `staging`; [Production](#production) lists what differs. You need the [`gh`](https://cli.github.com/) CLI logged in with admin access to the repository. `gh secret set` asks for each value, so a secret never ends up in your shell history or in a file.

### 1. Create the GitHub Environment

In the repository, open **Settings > Environments > New environment** and name it `staging`.

### 2. Prepare Cloudflare

1. **Account ID**: in the dashboard search (Ctrl/Cmd+K), choose `Copy account ID`. Use the same account for everything below.
2. **Bucket**: create the private bucket `ridehud-packs-staging` with [`r2.sh`](../tools/region-builder/infra/r2/README.md#set-it-up) by setting `R2_BUCKET=ridehud-packs-staging`.
3. **KV namespace**: run the commands below after `npx wrangler login`. Decline any offer to update the config file, and keep the title exactly as shown because the deploy checks it. Copy the 32-character ID it prints.
4. **Address**: without a domain, open **Workers & Pages** once. Cloudflare creates the account's `workers.dev` name on that first visit. The name is public and becomes part of the backend URL built into the app, so change it now if you want a different one. With a domain, use `WORKER_CUSTOM_DOMAIN` instead.

```bash
cd backend/worker
export CLOUDFLARE_ACCOUNT_ID=<account ID>   # needed when your login has several accounts
npx wrangler kv namespace create ridehud-entitlement-staging
```

Save the results. `<name>` is the part before `.workers.dev`:

```bash
gh secret set CLOUDFLARE_ACCOUNT_ID -e staging
gh secret set R2_ACCOUNT_ID -e staging            # the same account ID
gh variable set ENTITLEMENT_KV_ID -e staging --body "<KV namespace ID>"
gh variable set WORKERS_DEV_SUBDOMAIN -e staging --body "<name>"
```

### 3. Create the Cloudflare tokens

Each token does one job. Cloudflare shows a token's secret only once.

| Token | Where to create it | Permission | Where it goes |
|---|---|---|---|
| `ridehud-staging-deploy` | **Manage account > Settings > Access management > Account API tokens** | **Workers Scripts: Edit** and **Workers KV Storage: Edit** on the entire account. Edit includes read. Add **Workers Routes: Edit** on the zone only with a custom domain or route | GitHub, `CLOUDFLARE_API_TOKEN` |
| `ridehud-worker-staging-ro` | **R2 object storage > Overview > API Tokens > Manage** | **Object Read only** on `ridehud-packs-staging` | GitHub, `R2_ACCESS_KEY_ID` and `R2_SECRET_ACCESS_KEY` |
| `ridehud-builder-staging-rw` | Same page | **Object Read & Write** on `ridehud-packs-staging` | Your own machine, to publish packs by hand, and GitHub, `BUILDER_R2_ACCESS_KEY_ID` and `BUILDER_R2_SECRET_ACCESS_KEY`, for the [monthly build](#monthly-region-builds). Never save it as `R2_ACCESS_KEY_ID`, which the Worker uses |
| `ridehud-packs-staging-seed-ro` | Same page | **Object Read only** on `ridehud-packs` | GitHub, `SOURCE_R2_ACCESS_KEY_ID` and `SOURCE_R2_SECRET_ACCESS_KEY`. Needed to publish from the monthly build or run the seed workflow, not to deploy the Worker |

```bash
gh secret set CLOUDFLARE_API_TOKEN -e staging     # ridehud-staging-deploy
gh secret set R2_ACCESS_KEY_ID -e staging         # ridehud-worker-staging-ro
gh secret set R2_SECRET_ACCESS_KEY -e staging     # ridehud-worker-staging-ro
# Only for publishing packs from GitHub:
gh secret set BUILDER_R2_ACCESS_KEY_ID -e staging      # ridehud-builder-staging-rw
gh secret set BUILDER_R2_SECRET_ACCESS_KEY -e staging  # ridehud-builder-staging-rw
gh secret set SOURCE_R2_ACCESS_KEY_ID -e staging       # ridehud-packs-staging-seed-ro
gh secret set SOURCE_R2_SECRET_ACCESS_KEY -e staging   # ridehud-packs-staging-seed-ro
```

Do not use the Global API Key, and leave IP address filtering empty because the addresses of GitHub runners change. The "Token value" shown beside new R2 keys is not the deploy token.

### 4. Copy the Firebase values

All three are in the [Firebase console](https://console.firebase.google.com/project/_/settings/general) under **Project settings > General**:

| Secret | Where | Looks like |
|---|---|---|
| `FIREBASE_PROJECT_ID` | **Your project > Project ID** (not the project name) | `my-project` |
| `FIREBASE_PROJECT_NUMBER` | **Your project > Project number** | `123456789012` |
| `FIREBASE_APP_ID` | **Your apps** > the Android app `net.techbuz.ridehud` > **App ID** | `1:123456789012:android:abc123def456` |

If no Android app is listed, [register it](firebase-setup.md#3-register-the-android-app-and-sha-fingerprints-required-for-google-sign-in) first. An ID containing `:web:` belongs to a web app and is rejected.

```bash
gh secret set FIREBASE_PROJECT_ID -e staging
gh secret set FIREBASE_PROJECT_NUMBER -e staging
gh secret set FIREBASE_APP_ID -e staging
```

### 5. Check, dry run, then deploy

`gh secret list` should now show eight secrets (twelve with the four for publishing packs) and `gh variable list` two variables. Everything else in the tables below is optional for a first staging deploy.

```bash
gh secret list -e staging
gh variable list -e staging
gh workflow run deploy-worker.yml -f environment=staging -f dry_run=true
gh run watch
```

The dry run deploys nothing. In its log, look for `Live target matches staging.` and check the Worker name, bucket and URL in the job summary. GitHub replaces any text that equals a secret with `***`, so part of the URL can look hidden. A dry run cannot prove that the R2 keys work or that Firebase accepts a rider.

When it looks right, deploy:

```bash
gh workflow run deploy-worker.yml -f environment=staging -f dry_run=false
```

### 6. Publish packs and connect the app

1. The new bucket is empty, so the catalog is not available yet. Run the [monthly build workflow](#monthly-region-builds) with `publish` on, [build packs locally](region-builder-pipeline.md#quick-start) and publish them with `ridehud-builder-staging-rw`, `R2_BUCKET=ridehud-packs-staging` and `R2_PREFIX=staging`, or copy existing ones with the [seed workflow](#optional-read-ridehud-packs-from-staging-workflows).
2. Register the Android app in Firebase **App Check** with Play Integrity and set `RIDEHUD_BACKEND_PROXY_URL` in the Play build, as described in [Play proxy access](firebase-setup.md#7-play-proxy-access). Until then the Worker refuses pack downloads from the app.
3. Check it on a phone with [Test the app against staging](test-against-staging.md).

### Production

Repeat the steps with these differences:

- Name the environment `production`, add required reviewers and restrict deployment branches to `main`.
- Use the bucket `ridehud-packs`, the KV title `ridehud-entitlement-production` and separate tokens limited to production resources. Never copy a staging R2 key.
- Dispatch from `main` with `gh workflow run deploy-worker.yml --ref main -f environment=production -f dry_run=true`. Other branches are refused.

### Optional: Read `ridehud-packs` from Staging Workflows

`seed-staging-packs.yml` and the publish job of `build-region-packs.yml` need this. Create an **Object Read only** token scoped strictly to `ridehud-packs` (for example `ridehud-packs-staging-seed-ro`) and save it in the `staging` Environment as `SOURCE_R2_ACCESS_KEY_ID` and `SOURCE_R2_SECRET_ACCESS_KEY`. Save `ridehud-builder-staging-rw` there as `BUILDER_R2_ACCESS_KEY_ID` and `BUILDER_R2_SECRET_ACCESS_KEY`. Do not reuse the `ridehud-packs` read/write builder token in the `staging` Environment.

## GitHub Environment Configuration

Every variable and secret the workflows read, for reference. [First-Time Setup](#first-time-setup) walks through the ones a new environment needs.

### Environment Variables (Non-Secret)

Set exactly one of `WORKER_CUSTOM_DOMAIN`, `WORKER_ROUTE_PATTERN` or `WORKERS_DEV_SUBDOMAIN` in each environment. A custom domain or route needs a domain that is active in the same Cloudflare account as the Worker.

| Variable | `staging` Example | `production` Example | Used By |
|---|---|---|---|
| `WORKER_NAME` | `staging` | `production` | `deploy-worker.yml` (optional; must equal the template) |
| `R2_BUCKET_NAME` | `ridehud-packs-staging` | `ridehud-packs` | `deploy-worker.yml` (optional; must equal the template) |
| `R2_PREFIX` | `staging` | *(empty)* | `deploy-worker.yml` (optional; must equal the template) |
| `ENTITLEMENT_KV_ID` | `<32-hex staging KV namespace ID>` | `<32-hex production KV namespace ID>` | `deploy-worker.yml` |
| `WORKER_CUSTOM_DOMAIN` | `staging-api.example.com` | `api.example.com` | `deploy-worker.yml` (recommended; omit if using zone route below). A staging hostname must contain `staging` and a production one must not |
| `WORKER_ROUTE_PATTERN` | `staging-api.example.com/*` | `api.example.com/*` | `deploy-worker.yml` (alternative to `WORKER_CUSTOM_DOMAIN`; must end in `/*` and sit inside the zone). It follows the same hostname rule and needs an existing proxied DNS record, because a route does not create one |
| `WORKER_ROUTE_ZONE_NAME` | `example.com` | `example.com` | `deploy-worker.yml` (required with `WORKER_ROUTE_PATTERN`) |
| `WORKERS_DEV_SUBDOMAIN` | `ridehud-app` | `ridehud-app` | `deploy-worker.yml` (alternative to a domain). The account's `workers.dev` name without the suffix, chosen first under **Workers & Pages** in the dashboard. The Workers are then served at `https://staging.<name>.workers.dev` and `https://production.<name>.workers.dev` |
| `SOURCE_R2_BUCKET` | `ridehud-packs` | *(not used)* | `seed-staging-packs.yml` (defaults to `ridehud-packs`) |
| `SOURCE_R2_PREFIX` | *(empty)* | *(not used)* | `seed-staging-packs.yml` |
| `ANDROID_PACKAGE_NAME` | `net.techbuz.ridehud` (or approved staging app ID) | `net.techbuz.ridehud` | `deploy-worker.yml` (optional override) |
| `ENABLE_STADIA_TRAFFIC` | `false` | `false` | `deploy-worker.yml` (optional; keep `false` unless paid traffic tier is approved) |
| `RIDES_ENABLED` | `false` | `false` | `deploy-worker.yml` (optional; `true` turns on [group rides](group-rides-server.md)) |
| `APP_CERT_SHA256` | Debug certificate fingerprint, for test builds | Play app signing fingerprint | `deploy-invite-page.yml` (required in `production`; see [Digital Asset Links](group-rides-invite-page.md#digital-asset-links)) |

### Environment Secrets

Keep Worker read-only tokens and builder read/write tokens strictly separate by secret name so a Worker deploy can never receive write keys.

| Secret | Scope / Permission | `staging` | `production` | Used By |
|---|---|---|---|---|
| `CLOUDFLARE_ACCOUNT_ID` | 32-char hex Cloudflare account ID | Required | Required | `deploy-worker.yml` |
| `CLOUDFLARE_API_TOKEN` | Cloudflare API token (`Account: Workers Scripts Edit`, `Account: Workers KV Storage Edit`, and, with a custom domain or route, `Zone: Workers Routes Edit`) | Required | Required | `deploy-worker.yml` |
| `R2_ACCOUNT_ID` | 32-char hex Cloudflare account ID | Required | Required | All workflows |
| `R2_ACCESS_KEY_ID` | Worker **`Object Read only`** S3 Access Key ID scoped strictly to that environment's bucket (`ridehud-packs-staging` or `ridehud-packs`) | Required | Required | `deploy-worker.yml` |
| `R2_SECRET_ACCESS_KEY` | Worker **`Object Read only`** S3 Secret Access Key | Required | Required | `deploy-worker.yml` |
| `BUILDER_R2_ACCESS_KEY_ID` | Builder **`Object Read & Write`** S3 Access Key ID scoped strictly to `ridehud-packs-staging` | Required to seed or publish | *(not used)* | `seed-staging-packs.yml`, `build-region-packs.yml` |
| `BUILDER_R2_SECRET_ACCESS_KEY` | Builder **`Object Read & Write`** S3 Secret Access Key for `ridehud-packs-staging` | Required to seed or publish | *(not used)* | `seed-staging-packs.yml`, `build-region-packs.yml` |
| `SOURCE_R2_ACCESS_KEY_ID` | **`Object Read only`** S3 Access Key ID scoped strictly to `ridehud-packs` | Required to seed or publish | *(not used)* | `seed-staging-packs.yml`, `build-region-packs.yml` |
| `SOURCE_R2_SECRET_ACCESS_KEY` | **`Object Read only`** S3 Secret Access Key for `ridehud-packs` | Required to seed or publish | *(not used)* | `seed-staging-packs.yml`, `build-region-packs.yml` |
| `FIREBASE_PROJECT_ID` | Firebase project ID that rider ID tokens are issued for | Required | Required | `deploy-worker.yml` |
| `FIREBASE_PROJECT_NUMBER` | Numeric Firebase project number for App Check verification | Required for App Check | Required for App Check | `deploy-worker.yml` |
| `FIREBASE_APP_ID` | Android App ID (`1:<project-number>:android:<suffix>`) allowed to present App Check tokens | Required for App Check | Required for App Check | `deploy-worker.yml` |
| `STADIA_MAPS_API_KEY` | Stadia Maps server-side API key for `/v1/route` and `/v1/search` | Optional | Required for online routing/search | `deploy-worker.yml` |
| `GOOGLE_SERVICE_ACCOUNT_EMAIL` | Google Play Integrity / Play Billing service account email | Required for raw Play Integrity or Play Billing | Required for raw Play Integrity or Play Billing | `deploy-worker.yml` |
| `GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY` | PEM private key matching `GOOGLE_SERVICE_ACCOUNT_EMAIL` | Required with SA email | Required with SA email | `deploy-worker.yml` |
| `PLAY_PRO_SUBSCRIPTION_IDS` | Comma-separated Play subscription product IDs | Optional (needs the service account) | Required to sell subscriptions | `deploy-worker.yml` |
| `PLAY_PRO_LIFETIME_IDS` | Comma-separated Play one-time product IDs, disjoint from the subscription IDs | Optional (needs the service account) | Required to sell Lifetime | `deploy-worker.yml` |
| `TESTER_ACCOUNTS` | Comma-separated Firebase user UIDs that [count as subscribed](test-against-staging.md#give-a-tester-the-subscription) | Optional | *(refused)* | `deploy-worker.yml` |
| `REVIEW_ACCOUNTS` | At most two Firebase user UIDs, separated by commas, of the [account for Google's reviewers](play-store-release.md#the-account-for-googles-reviewers) | Optional | Required before a review by Google | `deploy-worker.yml` |

The Firebase identifiers and Play product IDs are not confidential, but they are stored as secrets because the Worker contract in [backend setup](backend-proxy.md#production-secrets-wrangler-secret-put) lists them that way, and one name cannot be both a Worker variable and a Worker secret. Every protected request needs a rider ID token for `FIREBASE_PROJECT_ID`, so it is required with either attestation method. The render step rejects a missing project ID, an incomplete App Check pair, or an App ID from another project number. The post-deploy smoke check cannot catch those mistakes, because a Worker without them also answers 401.

`sync_secrets: true` adds and updates secrets but never deletes one: after removing a GitHub secret, also run `npx wrangler secret delete <NAME> --name <worker>`. `TESTER_ACCOUNTS` and `REVIEW_ACCOUNTS` are the exception: they reach the Worker as hashes in a variable, which every deploy replaces, so changing or removing them needs only a deploy. With `sync_secrets: false` the deploy keeps the Worker's existing secrets, skips the render checks above, and stops if the Worker does not already hold its R2 credentials, `FIREBASE_PROJECT_ID` and one complete attestation provider. Nothing can confirm that `FIREBASE_PROJECT_ID` names the same project as the App Check pair, so compare those by hand.

## Monthly region builds

`build-region-packs.yml` replaces the rented build VM for staging. It never writes to `ridehud-packs`; publishing to production still goes through [`monthly-build.sh`](region-builder-pipeline.md#monthly-build).

| Job | What it does | Secrets |
|---|---|---|
| Choose regions | Checks the `regions` input against `config/regions.json`; empty means every enabled region | None |
| Prepare shared inputs | Builds the builder image, downloads each Geofabrik extract once with `fetch-extracts`, and downloads Planetiler's 2.3 GB of world sources once with `fetch-sources`, kept in the Actions cache under a monthly key. Downloads are retried here, and the image and extracts are handed on only after all of them succeed, so the region builds need nothing from outside GitHub and share one toolchain and OSM snapshot | None |
| Build `<region>` | Loads the shared image, then builds and verifies one region per runner with `build --cached-extracts` | None |
| Publish to staging | Checks storage, publishes the finished packs, then merges them into the staging catalog | `staging` Environment |

A manual run only builds and verifies unless `publish` is on. The scheduled run always publishes, so it ends red at the publish job until the secrets below exist. If one region fails, the others still publish, its previous catalog entry stays, and the run ends red. **Re-run failed jobs** retries just the failed parts for three days, while the artifacts last. Those artifacts can be downloaded by anyone signed in to GitHub, because the repository is public. GitHub turns off scheduled workflows in a public repository after 60 days without activity.

Publishing needs `R2_ACCOUNT_ID`, both `BUILDER_R2_*` secrets and both `SOURCE_R2_*` secrets. The read-only source key is there for the storage check: R2's free 10 GB covers the whole Cloudflare account, so `check-storage` adds up `ridehud-packs`, `ridehud-packs-staging` and the new packs, and stops before any upload if the total would pass 9 GB. Builds that a re-run publishes again are counted once. It cannot see other buckets in the account. Nothing deletes old builds yet, and the seven launch states add about 0.95 GB a month, so expect the check to stop publishing after about eight monthly runs unless old builds are pruned.

## Running Safely

1. Always run the seed and deploy workflows first with `dry_run: true` (the default) and review the job summary and rendered plan. The seed dry run reads each source manifest and the staging catalog, so it also catches a mistyped build ID and an unreadable bucket. It does not prove that the builder key can write.
2. For staging rollout: run **Build region packs** with `publish` on, publish locally built packs, or run **Seed staging packs** with `regions: in-tamil-nadu,in-puducherry` (`dry_run: true`, then `dry_run: false`). Then run **Deploy backend worker** with `environment: staging` (`dry_run: true`, then `dry_run: false`) and confirm the post-deploy smoke step passes (`GET /health=200`, unauthenticated `GET /v1/regions/catalog=401`).

## Local Verification of Workflow Helpers

The workflow helpers are covered by offline unit tests (zero network calls):

```bash
python3 -m unittest discover -s tools/deploy/tests -v
tools/region-builder/build.sh --no-build --dev test -k "promote or storage or extracts"
```
