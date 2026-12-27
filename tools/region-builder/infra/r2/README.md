# tools/region-builder/infra/r2 - the R2 bucket for region packs

The monthly build ([`monthly-build.sh`](../../monthly-build.sh)) publishes each region's pack, its manifest, the `latest.json` pointer and `catalog.json` to a private Cloudflare R2 bucket, `ridehud-packs`, with rclone over R2's S3 API ([`publish.py`](../../ridehud_region_builder/publish.py)). [`r2.sh`](r2.sh) does the one-time setup of that bucket through Cloudflare's REST API and checks the two tokens that reach it. Every command can be run again; it skips what is already in place, and it never deletes anything.

## What `r2.sh bucket` sets up, and why

| Setting | Value | Why |
|---------|-------|-----|
| Bucket | `ridehud-packs` (`--bucket` or `R2_BUCKET` for another) | The name `publish.py`, `monthly-build.sh` and the docs use |
| Location hint | `apac` (`--location-hint` for another) | Riders are in India, and `apac` (Asia-Pacific) is the nearest of R2's six hints. A hint is best effort and counts only when the bucket is first created; a bucket deleted and created again under the same name keeps its first location ([data location](https://developers.cloudflare.com/r2/reference/data-location/)) |
| Jurisdiction | none (`default`) | R2's jurisdictions are EU, US and FedRAMP; none applies to India, and a jurisdictional bucket needs its own S3 endpoint |
| Public r2.dev URL | off | The bucket stays private. The app will download packs through a presigned-URL Worker, and Cloudflare calls r2.dev rate-limited and for development only ([public buckets](https://developers.cloudflare.com/r2/buckets/public-buckets/)) |
| Custom domains | none, and `bucket` does not touch any it finds | Removing one is not reversible from a script; `bucket` prints a warning and `status` lists them |
| Lifecycle | rule `ridehud-abort-multipart-1d`: abort incomplete multipart uploads 1 day after they start, whole bucket | `publish.py` uploads in 64 MB parts, so a run that dies mid-upload leaves parts behind. Every bucket already has a default rule that aborts them after 7 days ([object lifecycles](https://developers.cloudflare.com/r2/buckets/object-lifecycles/)); 1 day is enough for any build. Setting rules replaces all of them, so `r2.sh` reads the current rules first and keeps every other one |
| CORS | none | CORS is a browser mechanism ([R2 CORS](https://developers.cloudflare.com/r2/buckets/cors/)). The app downloads packs with a native HTTP client and the builder uses rclone, and neither sends or checks CORS headers. Add a rule only if a web page ever fetches from the bucket |

`bucket` ends by printing the S3 endpoint the builder uses, `https://<CLOUDFLARE_ACCOUNT_ID>.r2.cloudflarestorage.com`.

## Tokens

Two tokens, each with the least it needs. Neither goes into a file in this repository.

R2 has to be purchased on the account (R2 object storage > Overview in the dashboard) before R2 tokens can be created ([R2 authentication](https://developers.cloudflare.com/r2/api/tokens/)). The account ID: dashboard search (Ctrl/Cmd+K) > `Copy account ID`, or Workers & Pages > Account Details ([find account IDs](https://developers.cloudflare.com/fundamentals/account/find-account-and-zone-ids/)).

### 1. The admin API token, for `r2.sh check`, `bucket` and `status`

It creates and configures buckets, so it needs the account-level permission **Workers R2 Storage** at **Edit**. That is the dashboard name; the API calls the same permission group `Workers R2 Storage Write` ([API token permissions](https://developers.cloudflare.com/fundamentals/api/reference/permissions/), [R2 permission groups](https://developers.cloudflare.com/r2/api/tokens/#permission-groups)). Nothing else: no zone, DNS, Workers or user permissions. An account API token is preferred, as it belongs to the account and not to one person ([account API tokens](https://developers.cloudflare.com/fundamentals/api/get-started/account-owned-tokens/)):

1. Dashboard > **Manage account** > **Settings** > **Access management** > **Account API tokens** > **Create token**.
2. Choose a descriptive token name. Under **Permission policies**, select **Start from scratch**.
3. Scope **Entire Account**; permission **Workers R2 Storage**, access level **Edit**.
4. **Token expiration**: 7 days. The setup is one-off, and the monthly build never needs this token.
5. **Review token** > **Create token**, and copy it (shown once; it starts with `cfat_`).

A user API token works too (profile icon > **Settings** > **User settings** > **API credentials** > **API tokens** > **Create token** > **Start from scratch** > **Start with an Account policy**, this account, **Workers R2 Storage** at **Edit**; it starts with `cfut_`) ([create API token](https://developers.cloudflare.com/fundamentals/api/get-started/create-token/)). The two kinds verify at different endpoints, `/accounts/<id>/tokens/verify` and `/user/tokens/verify`, and `r2.sh check` tries both ([token formats](https://developers.cloudflare.com/fundamentals/api/get-started/token-formats/)).

Delete the admin token (or let it expire) once `bucket` has run.

### 2. The builder's S3 token: Object Read & Write on `ridehud-packs` only

The builder reads the published catalog, writes packs and the catalog, and checks sizes. It never creates or configures buckets, which is why `publish.py` turns off rclone's bucket check. `publish.py` also turns off rclone's `HEAD` after each upload (`no_head`), which R2 refuses (see Troubleshooting); each upload's size is still checked with `lsjson --stat`.

1. Dashboard > **R2 object storage** > **Overview** > **Account Details** > **API Tokens**: **Manage**.
2. **Create Account API token**. Name it `ridehud-builder`.
3. **Permissions**: **Object Read & Write** ("read, write, and list objects in specific buckets").
4. Scope it to the bucket `ridehud-packs` only. Do not choose Admin Read & Write: that could create, delete and reconfigure buckets.
5. Create it, and copy the **Access Key ID** and **Secret Access Key** (the secret is shown once). They become `R2_ACCESS_KEY_ID` and `R2_SECRET_ACCESS_KEY`; `R2_ACCOUNT_ID` is the account ID.

These four variables are all the monthly build needs; see [`../README.md`](../README.md) for how they reach the build VM.

### The future presigned-URL Worker

It needs its own credentials, never the builder's: a third S3 token with **Object Read only**, scoped to `ridehud-packs`. Presigned URLs are signed with S3 credentials, and the Worker's R2 binding cannot create them ([presigned URLs](https://developers.cloudflare.com/r2/api/s3/presigned-urls/)). A binding alone is enough only if the Worker streams the packs itself instead of handing out presigned URLs.

## Set it up

From the repository root:

```sh
r2() { sh tools/region-builder/infra/r2/r2.sh "$@"; }   # a function, so it works in zsh, bash and sh
export CLOUDFLARE_ACCOUNT_ID=...   # 32 hex characters
export CLOUDFLARE_API_TOKEN=...    # the admin token (1.)
r2 check     # the token verifies, the account is reachable, the token can list R2 buckets, and whether the bucket exists
r2 bucket    # ridehud-packs in apac, r2.dev off, multipart cleanup after 1 day; prints the S3 endpoint
r2 status    # location, public access, lifecycle rules, the account's object count and size
unset CLOUDFLARE_API_TOKEN
```

Then the builder's S3 token (2.), checked through the builder image:

```sh
export R2_ACCOUNT_ID=$CLOUDFLARE_ACCOUNT_ID R2_BUCKET=ridehud-packs
export R2_ACCESS_KEY_ID=... R2_SECRET_ACCESS_KEY=...
r2 keys      # tools/region-builder/build.sh --no-build check-r2
```

`keys` runs the builder's `check-r2` subcommand. It writes a probe object `_ridehud-probe/<UTC stamp>-<random suffix>.txt` (under `R2_PREFIX` when set) with rclone, checks its size, reads it back, deletes it, lists the prefix, and prints each step as JSON; it exits 1 if any step failed. `check-r2 --dry-run` prints the rclone commands, with the keys redacted, and calls nothing. The probe is deleted even when the write, size, or read-back check fails: after a failed write, `check-r2` still attempts `deletefile` (accepting "not found" if nothing was stored) so a write that failed after storing the object leaves no orphan behind. When deletion succeeds and the prefix listing still shows `_ridehud-probe/`, `check-r2` also sweeps timestamped probes older than one hour (including legacy names) left by earlier runs without touching non-probe files.

Packs are immutable. Monitor storage growth and keep every build referenced by a live catalog or region pointer.

## Security

- `CLOUDFLARE_API_TOKEN` reaches curl only on stdin, as a `header = ...` line read by `curl --config -`. `printf` is a shell builtin, so no process list shows it. `r2.sh` refuses a token with a quote, backslash or newline, which could otherwise add curl options. The tests check every curl call's argv and stdin.
- `keys` exports the S3 keys and runs `build.sh`, which hands them to docker by name (`-e R2_SECRET_ACCESS_KEY`), never by value; inside the image, `publish.py` gives them to rclone in its environment (`RCLONE_CONFIG_R2_*`) and runs rclone with `--config /dev/null`. The tests check docker's and rclone's argv.
- Keep rclone debug logging and request dumps disabled when using real credentials. They can expose secrets from the environment.
- `r2.sh` deletes nothing: no bucket, no custom domain, no other lifecycle rule.
- The bucket name and account ID are validated before they go into an API path.

## Troubleshooting

| Symptom | Cause | Fix |
|---------|-------|-----|
| `check`: the token verifies neither as an account token nor as a user token (`1000 Invalid API Token`) | A mistyped, expired, rolled or deleted token, or the S3 secret pasted in place of the API token | Create the admin token again (1.) |
| `check`: `R2 is not enabled on this account` (10042) | R2 has not been purchased on this account | Dashboard > R2 object storage > Overview, then `check` again |
| `check`: `cannot list R2 buckets` (10000 Authentication error) | The token lacks Workers R2 Storage, or `CLOUDFLARE_ACCOUNT_ID` is another account's | Check the token's policy and the account ID |
| `bucket`: `POST /r2/buckets: 10000 ...`, or a `PUT` refused | The token has Workers R2 Storage at Read, not Edit | Edit the token's policy to Edit |
| `bucket`: `note: ridehud-packs stays in wnam` | The bucket existed before, with another location; hints count only at creation | Leave it, or use a new bucket name (the same name keeps its first location) |
| `bucket` warns about custom domains | Someone connected a domain, so the bucket is public there | Remove it under the bucket's Settings > Custom Domains, unless it is meant |
| `status`: `objects ... not available` | The account-level metrics call was refused or failed | The bucket's page in the dashboard shows its own numbers |
| `keys`: `invalid choice: 'check-r2'`, or `Unable to find image` | The local builder image predates `check-r2`, or there is none | Build it once (`tools/region-builder/build.sh list-regions` builds, then lists), then `keys` again |
| `keys`: `write` fails with `AccessDenied` (403) | The S3 token is Object Read only, or is scoped to another bucket | Create it again with Object Read & Write on `ridehud-packs` (2.) |
| `keys`: `SignatureDoesNotMatch` or `InvalidAccessKeyId` | The secret or key ID is mistyped, or the token was deleted | Copy both values again; the secret cannot be shown twice, so create a new token if it is lost |
| `keys` or a publish: `NotImplemented: Not Implemented` (501), and the probe or pack is in the bucket anyway | R2 answers the upload with `X-Amz-Version-Id`; rclone 1.60 (Ubuntu 24.04's, in the image) then checks it with `HEAD ...?versionId=`, which R2 does not implement. Retries make a pack upload fail after minutes | Fixed on 2026-12-20 by `no_head` in `publish.py`; rebuild the image (`tools/region-builder/build.sh list-regions`), then rerun `r2.sh keys` to verify and automatically sweep any leftover `_ridehud-probe/` files |
| `keys`: `NoSuchBucket` | `R2_BUCKET` names another bucket, or `R2_ACCOUNT_ID` is another account (the endpoint differs) | Fix the variables; `r2 status` shows the bucket |
| Any command: `no JSON from the Cloudflare API` | A network failure, a proxy, or a captive portal | Try again; `curl -sS https://api.cloudflare.com/client/v4/` shows what answers |

## Sources

Checked on 2026-12-20; the date in brackets is each page's own last-updated date.

- Endpoints, request bodies and responses: Cloudflare's OpenAPI schema, [cloudflare/api-schemas](https://github.com/cloudflare/api-schemas) `openapi.json` at commit `6a738a0` (2026-12-18): `POST /accounts/{account_id}/r2/buckets` (`name`, `locationHint`), `GET /accounts/{account_id}/r2/buckets/{bucket_name}`, `GET`/`PUT .../domains/managed` (`{"enabled": false}`), `GET .../domains/custom`, `GET`/`PUT .../lifecycle` (`rules[]` with `id`, `enabled`, `conditions.prefix`, `abortMultipartUploadsTransition.condition` `{"type": "Age", "maxAge": 86400}`), `GET /accounts/{account_id}/r2/metrics` (account-level only), `GET /accounts/{account_id}/tokens/verify` and `GET /user/tokens/verify`.
- [R2 error codes](https://developers.cloudflare.com/r2/api/error-codes/) (2026-12-15): 10006 NoSuchBucket, 10042 NotEntitled, 10002 Unauthorized, 10003 AccessDenied. The `10000 Authentication error` in the troubleshooting table is the REST API's generic answer to a token without the permission.
- [R2 authentication](https://developers.cloudflare.com/r2/api/tokens/) (2026-10-01), [API token permissions](https://developers.cloudflare.com/fundamentals/api/reference/permissions/) (2026-12-18), [account API tokens](https://developers.cloudflare.com/fundamentals/api/get-started/account-owned-tokens/) (2026-12-18), [create API token](https://developers.cloudflare.com/fundamentals/api/get-started/create-token/) (2026-12-18), [token formats](https://developers.cloudflare.com/fundamentals/api/get-started/token-formats/) (2026-10-23).
- [Data location](https://developers.cloudflare.com/r2/reference/data-location/) (2026-12-08), [object lifecycles](https://developers.cloudflare.com/r2/buckets/object-lifecycles/) (2026-12-08), [public buckets](https://developers.cloudflare.com/r2/buckets/public-buckets/) (2026-12-19), [CORS](https://developers.cloudflare.com/r2/buckets/cors/), [presigned URLs](https://developers.cloudflare.com/r2/api/s3/presigned-urls/) (2026-11-12).

## Tests

`tests/test_r2_sh.py` and `tests/test_publish_probe.py` exercise setup and the bucket probe with local fakes. `tests/test_r2_rclone.py` runs rclone against a local R2 substitute that rejects versioned HEAD requests for probe, single-part and multipart uploads.
