# Test the App Against Staging

How to build the Android app so it uses the staging backend, install it over USB and check it on a phone.

**Status (2026-12-24):** the staging Worker is live and holds map packs, and a Play debug build with the settings below compiles with the staging URL. None of the phone steps has been run yet, and the App Check settings come from [Firebase's documentation](https://firebase.google.com/docs/app-check/android/play-integrity-provider). Update this page after the first phone test.

## How the app chooses a backend

There is no separate staging build. `RIDEHUD_BACKEND_PROXY_URL` in the git-ignored `local.properties` decides which backend a Play debug build uses. The `foss` flavor never uses the backend, so always test with `play`.

You need a deployed staging Worker with packs in its bucket ([First-Time Setup](github-workflows-infra.md#first-time-setup)) and a Firebase project with sign-in enabled ([Firebase setup](firebase-setup.md)).

## 1. Allow a USB build in App Check

By default App Check requires `PLAY_RECOGNIZED`, a label that only apps published on Google Play can get, so a build installed over USB is refused until you relax it.

1. Print the SHA-256 of your debug certificate:

   ```bash
   keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android | grep SHA256
   ```

2. In the Firebase console, open **Security > App Check > Apps**, choose `net.techbuz.ridehud`, then **Play Integrity**, and add that SHA-256.
3. In the advanced settings, turn off the `PLAY_RECOGNIZED` requirement and set the minimum device integrity to **Device integrity**.
4. Leave App Check enforcement for **Authentication** off. RideHud signs in over REST without an App Check token, so enforcing it would block sign-in.

**Keep these relaxed settings in the staging project only.** Production has its own Firebase project, which must require `PLAY_RECOGNIZED`, keep the default device integrity setting and never list a debug SHA-256.

## 2. Fill in `local.properties`

Use this in the root of the checkout you build from, without quotes around the values:

```properties
sdk.dir=/path/to/Android/sdk
RIDEHUD_BACKEND_PROXY_URL=https://staging.<name>.workers.dev
RIDEHUD_FIREBASE_WEB_API_KEY=AIzaSy...
RIDEHUD_FIREBASE_GOOGLE_WEB_CLIENT_ID=123456789012-abc123.apps.googleusercontent.com
RIDEHUD_FIREBASE_PROJECT_ID=<firebase project ID>
RIDEHUD_FIREBASE_APP_ID=1:123456789012:android:abc123def456
STADIA_MAPS_API_KEY=
```

- Keep `STADIA_MAPS_API_KEY` empty. With a key, a debug build calls Stadia directly and skips the staging Worker.
- `RIDEHUD_FIREBASE_PROJECT_ID` and `RIDEHUD_FIREBASE_APP_ID` must match the values the Worker was deployed with.
- R2, Cloudflare and service account keys never belong in this file.

[Play proxy access](firebase-setup.md#7-play-proxy-access) explains what each value does.

## 3. Build and install

Turn on USB debugging on the phone, connect it, then run:

```bash
adb devices                      # the phone should say "device"
./gradlew :app:installPlayDebug
```

To use another backend for one build without editing the file, add `-PRIDEHUD_BACKEND_PROXY_URL=https://...`.

## 4. Test on the phone

Keep this order. A failed online search shows a message, but a failed or slow online route falls back to installed maps without saying so, so a route test proves nothing once a map covers the area.

1. **Sign in** with a verified email. Guest mode cannot use the backend, and Google sign-in also needs the debug SHA-1 in Firebase ([step 3 of Firebase setup](firebase-setup.md#3-register-the-android-app-and-sha-fingerprints-required-for-google-sign-in)).
2. **Test online search and routing with no offline map installed.** This needs the `STADIA_MAPS_API_KEY` secret in the `staging` Environment (not in `local.properties`) before the Worker is deployed. Type a landmark outside Chennai such as "Mysore Palace", because a few Chennai places are built into the app, and press Search on the keyboard; typing alone only searches installed maps. Open the result and plan a route to it. Confirm that the requests reached the Worker in its metrics or logs under **Workers & Pages > staging** in Cloudflare. A free account gets 15 online requests a month; the search, opening its result and the route each use one. For longer tests, raise `FREE_MONTHLY_TRIAL_QUOTA` in the `staging` Environment (at most 100) and deploy again.
3. **Download a map.** In **Settings > Offline Maps**, refresh the catalog and download Puducherry (about 6 MB).
4. **Go offline.** Turn on airplane mode, restart the app, and check that the Puducherry map, search and a route within it still work.

For the deeper download checks (resume, new builds, quotas), continue with [Track C of the staging readiness runbook](region-staging-readiness.md#track-c-android-download-and-offline-verification-against-isolated-staging).

## Give a tester the subscription

Some features need the subscription, and both the server and the app check it. `TESTER_ACCOUNTS` in the GitHub `staging` Environment lists accounts that have it without a purchase. A production deploy stops when that list is set.

The app [asks the server for this plan](play-billing.md#pro-without-a-purchase), so a listed tester has Pro in the app too. It needs a Play build with at least one product ID, and `0.1.1-rc.1` cannot do it yet. Leading a [group ride](group-rides-server.md) also needs `RIDES_ENABLED` in the `staging` Environment and `-PRIDEHUD_GROUP_RIDES_ENABLED=true` in the build.

1. Let the tester sign in once in the app, so the account exists.
2. In the Firebase console, open **Authentication > Users** and copy the **User UID**. An email address is refused.
3. Save every UID, separated by commas. This replaces the list from before, and `gh` asks for the value:

   ```bash
   gh secret set TESTER_ACCOUNTS -e staging
   ```

4. Deploy staging. A run with the default settings is only a dry run and changes nothing:

   ```bash
   gh workflow run deploy-worker.yml -f environment=staging -f dry_run=false
   ```

The app shows Pro after the next start, or at once after **Restore**. The job summary shows how many `testers` there are, with the review account, not who they are. The public log can show part of a hash, but never a UID.

To remove everyone, run `gh secret delete TESTER_ACCOUNTS -e staging` and repeat step 4. The app keeps Pro for up to a day. A purchase receipt goes before the list, so a tester who bought something in Google Play gets what that receipt proves.

## Common problems

| Problem | Cause and fix |
|---|---|
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | The installed RideHud was signed with another key. Uninstalling it fixes this but deletes its data |
| Search and routes work but never reach staging | `STADIA_MAPS_API_KEY` is set, or an installed map answered instead |
| Signed in, but the catalog or downloads are refused | Check that the App Check SHA-256 matches the build's certificate, the advanced settings above are saved, and the Firebase IDs match the Worker's |
| Creating a ride is refused although the account is on the tester list | The app itself asks for the subscription when its build has no Pro. If the server refuses, staging was not deployed after the list changed, the last deploy was a dry run, or the UID or `FIREBASE_PROJECT_ID` belongs to something else |
| Not sure the backend is up | `curl -i <staging URL>/health` returns 200. `curl -i <staging URL>/v1/regions/catalog` returns 401 without a sign-in, which is correct |
