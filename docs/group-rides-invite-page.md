# Group rides: the invite page

An invite link is `https://ridehud.techbuz.net/j/1<ride ID>#<invite secret>`. On a phone with the Play build it opens the app ([group-rides-screens.md](group-rides-screens.md#join)). Everywhere else it opens a web page that explains RideHud and how to open the link again.

**Nothing is hosted yet.** The host needs a DNS record, the page and `assetlinks.json` before a release turns `RIDEHUD_GROUP_RIDES_ENABLED` on. Until then the app does not claim the links. The address must stay in use for as long as printed QR codes do.

| File | Host it as |
|---|---|
| [`web/invite/index.html`](../web/invite/index.html) | The answer to every path under `/j/`, with status 200 and without a redirect |
| [`web/invite/.well-known/assetlinks.template.json`](../web/invite/.well-known/assetlinks.template.json) | `/.well-known/assetlinks.json`, after the placeholder is filled in |

## The page

It is one static file without scripts, images, fonts or cookies. Its Content-Security-Policy allows nothing but its own style, so the browser makes no further request. The link to Google Play is the only way out, and only when a visitor taps it. The page cannot read the part after `#`, and browsers do not send that part to a server.

Send these headers with it. The policy is in the page as well, but `frame-ancestors` works only as a header.

| Header | Value |
|---|---|
| `Content-Type` | `text/html; charset=utf-8` |
| `Content-Security-Policy` | The one in the page, with `; frame-ancestors 'none'` added |
| `Referrer-Policy` | `no-referrer` |
| `X-Content-Type-Options` | `nosniff` |
| `Strict-Transport-Security` | `max-age=31536000` |
| `Cache-Control` | `public, max-age=3600, no-transform` |

Switch off everything at the host that adds something to a page, such as analytics, and keep no request logs, or only short ones: the path contains the ride ID, and a log would join it with an IP address.

## Digital Asset Links

Android opens the links in the app without asking only when `assetlinks.json` names the app's certificate.

1. In Play Console, open the app signing page and copy the SHA-256 fingerprint of the **app signing key certificate**. The upload key has a different one, which only fits builds that did not come from Google Play.
2. Replace the placeholder in a copy of the template. Only the owner has the fingerprint, and the template in this repository keeps the placeholder.
3. Host the copy at `https://ridehud.techbuz.net/.well-known/assetlinks.json` with `Content-Type: application/json`, status 200, no redirect and no sign-in.
4. Install a Play build that has the switch on and look at the result with `adb shell pm get-app-links net.techbuz.ridehud`. The domain should be `verified`.

The host is written once in the app, in `RideInvite.HOST`. `app/build.gradle.kts` reads it from there for the manifest entry in `app/src/groupRides/AndroidManifest.xml`. The entry is left out while the switch is off, because on Android 11 and older one domain that fails the check also stops the app's other links from opening directly.

## Changing the page

```bash
python3 tools/invite-page/check_invite_page.py
python3 -m unittest discover -s tools/invite-page/tests
```

The first command prints every problem, among them the policy with the right hash after the style has changed. It allows only a short list of elements, attributes and links, and CI runs the tests. The page is in English only.
