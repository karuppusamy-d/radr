# Group rides: the invite page

An invite link is `https://ridehud.techbuz.net/j/1<ride ID>#<invite secret>`. On a phone with the Play build it opens the app ([group-rides-screens.md](group-rides-screens.md#join)). Everywhere else it opens a web page that explains RideHud and how to open the link again.

**It is not deployed yet.** The page and `assetlinks.json` must be live before a release turns `RIDEHUD_GROUP_RIDES_ENABLED` on. Until then the app does not claim the links. The address must stay in use for as long as printed QR codes do.

A small Worker of its own, [`invite-page.ts`](../backend/worker/src/invite-page.ts), serves five addresses and answers 404 to everything else. It shares only the project and its tests with the backend and has no secrets, storage or access to rides.

| File | Served as |
|---|---|
| [`web/invite/index.html`](../web/invite/index.html) | The answer to every path under `/j/`, with status 200 and without a redirect |
| [`web/delete-account/index.html`](../web/delete-account/index.html) | `/delete-account`, the page Google Play asks for ([account deletion](account-deletion.md)) |
| [`web/privacy/index.html`](../web/privacy/index.html) | `/privacy`, the [privacy policy](privacy-policy.md) |
| [`web/terms/index.html`](../web/terms/index.html) | `/terms`, the [terms of use](group-rides-screens.md#terms-of-use) of group rides, which the app links to |
| [`web/invite/.well-known/assetlinks.template.json`](../web/invite/.well-known/assetlinks.template.json) | `/.well-known/assetlinks.json`, with the fingerprints from `APP_CERT_SHA256`. Without that variable it answers 404 |

## Deploy

[`deploy-invite-page.yml`](../.github/workflows/deploy-invite-page.yml) is started by hand. The first deploy also creates the DNS record and the certificate of the address in [`wrangler.invite.json`](../backend/worker/wrangler.invite.json).

```bash
# For tests before the first release
gh workflow run deploy-invite-page.yml                      # dry run
gh workflow run deploy-invite-page.yml -f dry_run=false     # live

# From the first release on, only this one
gh workflow run deploy-invite-page.yml --ref main -f environment=production -f dry_run=false
```

There is one page and one address, so the last deploy counts, whichever GitHub Environment it used. `staging` can deploy from any branch. `production` deploys only from `main`. After the first release a deploy from `staging` would replace the Play fingerprint, and newly installed apps would no longer open the links. Each environment uses its own `CLOUDFLARE_API_TOKEN`, with the permissions of the [deploy token](github-workflows-infra.md#3-create-the-cloudflare-tokens) including **Workers Routes: Edit** on the zone, and its own `APP_CERT_SHA256`.

After a deploy the workflow waits up to 8 minutes until the live page and fingerprints equal the ones it deployed, and fails if Cloudflare has added anything. A new address can take longer. Check it again later with:

```bash
APP_CERT_SHA256="AB:CD:..." python3 tools/invite-page/check_live_page.py
```

## The page

It is one static file without scripts, images, fonts or cookies. Its Content-Security-Policy allows nothing but its own style, so the browser makes no further request. The link to Google Play is the only way out, and only when a visitor taps it. The page cannot read the part after `#`, and browsers do not send that part to a server.

The Worker sends these headers with it. The policy is in the page as well, but `frame-ancestors` works only as a header.

| Header | Value |
|---|---|
| `Content-Type` | `text/html; charset=utf-8` |
| `Content-Security-Policy` | The one in the page, with `; frame-ancestors 'none'` added |
| `Referrer-Policy` | `no-referrer` |
| `X-Content-Type-Options` | `nosniff` |
| `Strict-Transport-Security` | `max-age=31536000` |
| `Cache-Control` | `public, max-age=3600, no-transform` |

Keep everything in Cloudflare that adds something to a page, such as Web Analytics, off for this address. Keep request logs off too: the path contains the ride ID, and a log would join it with an IP address. Workers Logs are off in the configuration, and Bot Fight Mode must stay off for the zone, because it can add a script. Turn off [Network Error Logging](https://developers.cloudflare.com/network-error-logging/) for the zone as well: after a failed request it lets a browser report the address, with the ride ID, to Cloudflare. The check above warns while it is on.

## Digital Asset Links

Android opens the links in the app without asking only when `assetlinks.json` names the app's certificate.

1. In Play Console, open the app signing page and copy the SHA-256 fingerprint of the **app signing key certificate**. The upload key has a different one, which only fits builds that did not come from Google Play.
2. Save it as the variable `APP_CERT_SHA256` of the GitHub Environment, in capitals. Several fingerprints are separated by commas without spaces. The file is public, so this is not a secret. The template in this repository keeps its placeholder.

   ```bash
   gh variable set APP_CERT_SHA256 -e production --body "AB:CD:..."
   ```

3. Deploy the page from `production`, with the last command under [Deploy](#deploy).
4. Install a Play build that has the switch on and look at the result with `adb shell pm get-app-links net.techbuz.ridehud`. The domain should be `verified`. A phone that already had the app asks again after `adb shell pm verify-app-links --re-verify net.techbuz.ridehud`.

To test with a debug build, set the fingerprint of the debug certificate in `staging` and deploy from there (`keytool -list -v -keystore ~/.android/debug.keystore -storepass android`). Never put it in `production`: whoever has that keystore could then sign an app that opens the invites.

The host is written once in the app, in `RideInvite.HOST`. `app/build.gradle.kts` reads it from there for the manifest entry in `app/src/groupRides/AndroidManifest.xml`. The entry is left out while the switch is off, because on Android 11 and older one domain that fails the check also stops the app's other links from opening directly.

## Changing the page

```bash
python3 tools/invite-page/check_invite_page.py
python3 -m unittest discover -s tools/invite-page/tests
```

Deploy the page again after a change. The first command prints every problem, among them the policy with the right hash after the style has changed. It allows only a short list of elements, attributes and links, and CI runs the tests. The pages are in English only.
