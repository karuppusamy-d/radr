# Plan: publish to Google Play from GitHub Actions

**Status (2027-01-02):** phases 1 and 2 are built: [Play release](../.github/workflows/play-release.yml) builds, signs and uploads the bundles of a tag ([play-store-release.md](play-store-release.md#build-them-on-github)). The upload has run only against a fake server so far, not against Google Play.

## Goal

One run in the Actions tab takes a release tag to a Google Play testing track, phone and watch together, built from exactly that tag.

| Tag | Backend in the build | Tracks it may go to |
|---|---|---|
| Candidate, `vX.Y.Z-rc.N` | staging | internal or closed testing |
| Final, `vX.Y.Z` | production | closed testing |

**Production stays a manual step:** in Play Console, promote the final from closed testing, on the phone track and on the Wear OS track, and check that both show the same version. It is rare, the Console is open then anyway for the reports and the rollout percentage, and GitHub never holds a credential that can publish to production. Promote only a version without `-rc` in its name, because a candidate uses the staging backend.

Also left out: store listing, Play Console declarations, `foss` APKs, releases on merge, and starting this workflow from the Release workflow. The last one saves one click but needs more permissions there; add it later if the click becomes a nuisance.

## What shapes the design

| Fact | Consequence |
|---|---|
| CI has no Valhalla prebuilts, and in the default `auto` mode Gradle then leaves `libridehud_valhalla.so` out without failing | Build with `-Pridehud.valhalla.native=required`, and look for the library in the finished bundle |
| The backend URL and Firebase values are fixed in the bundle, and a missing one does not fail the build | The workflow checks every value before it builds |
| A commit or Play Console change [invalidates every other open edit](https://developers.google.com/android-publisher/edits) | One edit holds both apps, and nobody changes anything in the Console during a run |
| Release builds are unsigned when no `RIDEHUD_UPLOAD_*` value is set, and [`jarsigner` can sign a bundle as a separate step](https://developer.android.com/build/building-cmdline) | Gradle never sees the upload key |
| A candidate tag points to a commit on no branch, and only that commit has its CHANGELOG section | Check what the commit contains, and read the release notes from the tag |
| No tag exists yet, and `main` has no workflows yet | The first run is a candidate. A final needs the first release pull request into `main` |

Version codes need no change: `0.1.1-rc.2` was 101020, and the next candidate, `0.2.0-rc.1`, is 200010.

## Design

```mermaid
flowchart LR
  A["Release workflow<br/>makes the tag"] --> B["resolve<br/>check tag, track and values"]
  B --> C["build<br/>Valhalla and unsigned bundles<br/>no secrets"]
  C --> D["publish<br/>sign, upload, commit<br/>no Gradle"]
  D --> E["internal or closed testing"]
  E -. "final only, by hand in Play Console" .-> F["production"]
```

### Workflow `.github/workflows/play-release.yml`

Started by hand, with the inputs `tag`, `track` (`internal` or `closed`), `release_status` (`draft` or `completed`) and `dry_run` (on by default). One run at a time.

1. **resolve**, no secrets.
   - The tag exists, has the form `vX.Y.Z` or `vX.Y.Z-rc.N`, and matches its own `version.properties`.
   - A final is on `main`, goes only to `closed`, and is started from `main`, as in the other workflows.
   - The parent of a candidate is on `development` or `main`, and the candidate changes only `version.properties`, `CHANGELOG.md` and `changelog.d/`.
   - It passes on the commit SHA, not the tag name, and the two version codes calculated from the version.
2. **build**, no secrets, `contents: read`.
   - Check out that SHA, install the pinned NDK and CMake, and run `offline-valhalla/native/build-android-deps.sh`. Then delete its work folder to free disk space.
   - Write the build values to `~/.gradle/gradle.properties`, never to the file in the repository.
   - Run `:offline-valhalla:checkNative16KbAlignment :app:bundlePlayRelease :wear:bundleRelease`.
   - Stop unless the phone bundle has `libridehud_valhalla.so` for `arm64-v8a`, `armeabi-v7a` and `x86_64`. `x86` has none by design.
   - Keep the unsigned bundles as an artifact for 7 days, so a failed upload can run again without a new build. They hold nothing secret.
3. **publish**, in the Environment `play-testing`, with `id-token: write`.
   - Run scripts only from the workflow's own commit (`github.sha`). Files from the tag are read as data, never executed.
   - Sign with `jarsigner`, passing the password through the environment. Compare the SHA-256 that `keytool -printcert -jarfile` prints with the expected upload certificate. Do not rely on exit codes: they are 0 for an unsigned bundle too.
   - Get a Google token, run the upload script, and delete the key file also after a failure.

Valhalla is compiled on every run, without a cache. Releases are rare, the repository already uses about all of its 10 GB of Actions cache, and a release then trusts one thing less. Phase 1 measures the time. If it is too long, add `actions/cache` with an exact key and no `restore-keys`, filled by a job of its own: the workflow sets `cache-mode: read`, so the build job cannot save a cache.

### Upload script `tools/release/play_upload.py`

A small Python script with only the standard library, tested against a fake server like `tools/deploy/`. In one edit it uploads both bundles, puts each on its own track, validates and commits.

- **Right build:** the upload returns the version code. If it differs from the calculated one, the script deletes the edit. Nothing is live before the commit.
- **Dry run:** first print the tracks and version codes Google reports, and the release notes. Without `PLAY_TRACKS` it ends there. Otherwise it does everything except the commit and deletes the edit, which [discards the uploads](https://developers.google.com/android-publisher/tracks), so the version codes stay free.
- **Running it again:** if both codes are already on the track with the requested status, it succeeds. If both are there as `draft` and `completed` is requested, it only changes the status. If Play has both codes but not on this track, it assigns them without uploading, so a candidate can move from internal to closed testing. Any other mix, or a newer version on the track, stops with an explanation. If the commit gets no answer, it reads the tracks before it reports a result.
- **Reviews:** it commits with `changesInReviewBehavior=ERROR_IF_IN_REVIEW`, because the default cancels a review that is already running. Uploads to internal testing then wait too while another track is in review.
- **Release notes:** Play allows 500 characters per language, and the titles of the 44 pending notes already have about 2,000. The script takes the bold titles from the tag's CHANGELOG, cuts at a whole line and ends with the number of changes left out. The language is the default one of the store listing.

Why not an existing tool: `r0adkll/upload-google-play` puts all files of a run on all its tracks and [always commits at the end](https://github.com/r0adkll/upload-google-play/blob/master/src/edits.ts), so phone and watch cannot share one edit. fastlane does not document Wear OS tracks. Gradle Play Publisher would bring the Play credentials into Gradle.

### Environment `play-testing`

Only `development` and `main` may use it. It needs no approval: starting the run is the decision, and only testers receive the result.

| Kind | Names |
|---|---|
| Secrets | `UPLOAD_KEYSTORE_BASE64`, `UPLOAD_KEYSTORE_PASSWORD` |
| Variables | `UPLOAD_CERT_SHA256`, `GCP_WIF_PROVIDER`, `GCP_SERVICE_ACCOUNT`, `PLAY_TRACKS` (the real names of the four tracks, one line per choice: `internal=<phone track> <watch track>`, and the same for `closed`) |

**Google access without a key file.** `google-github-actions/auth` exchanges the GitHub token for a Google token that lasts an hour, with `token_format: access_token` and the scope `https://www.googleapis.com/auth/androidpublisher`; its default scope does not work for Play. The provider accepts only this repository's numeric `repository_id` together with the `environment` claim `play-testing`. Do not match on `sub`, whose format depends on when a repository was created. The service account is a new one, separate from the one that verifies purchases, and has only **Release apps to testing tracks** for this app.

**Track names.** Google's guide calls the internal tracks `qa` and `wear:qa`, and a closed watch track `wear:<name>`. The first dry run prints the real names, and only then is `PLAY_TRACKS` filled in.

### Build values

Two repository variables, `PLAY_STAGING_PROPERTIES` and `PLAY_PRODUCTION_PROPERTIES`, hold one `NAME=value` per line. Every value ships inside the public app, so none is secret. The tag decides which one is used.

`RIDEHUD_BACKEND_PROXY_URL`, `RIDEHUD_FIREBASE_WEB_API_KEY`, `RIDEHUD_FIREBASE_GOOGLE_WEB_CLIENT_ID`, `RIDEHUD_FIREBASE_AUTH_DOMAIN`, `RIDEHUD_FIREBASE_PROJECT_ID`, `RIDEHUD_FIREBASE_APP_ID`, `PLAY_PRO_SUBSCRIPTION_IDS`, `PLAY_PRO_LIFETIME_IDS`, `RIDEHUD_GROUP_RIDES_ENABLED`, `RIDEHUD_GROUP_POSITIONS_ENABLED`

- Every name must be there and no other. Only `PLAY_PRO_LIFETIME_IDS` may be empty. The names are the same as in `local.properties`.
- The backend URL contains `staging` for a candidate and not for a final, the rule `tools/deploy/render_worker_config.py` already uses.
- A final needs both variables. Once both exist, the URL, project ID and app ID must differ between them. The web client ID may be the same, because [staging builds from Play need the production one](play-store-release.md#4-upload-to-internal-testing).
- Before a candidate goes to closed testing, and in all production values, group rides and live positions follow their open items in [todo/progress.md](../todo/progress.md). The run summary shows both switches.

## Steps

Each phase is one pull request and is useful by itself.

1. **Build in CI:** `resolve` and `build`. First run the Valhalla script on a runner from the pull request branch, with a temporary trigger that is removed before the merge, because a published tag can never get a fix. After the merge, cut the first candidate with the Release workflow on `development`. *Done when* the first candidate tag gives a phone bundle with all three libraries and a watch bundle, and the build time is known.
2. **Testing tracks:** `publish` and `play_upload.py`. *Done when* a dry run passes, and then a phone and a watch update from Play to the candidate, talk to each other, and the phone calculates a route offline. Only that proves the library built on Linux works.
3. **Finals:** the production values. *Done when* a final is in closed testing and signs in against the production backend.

With each phase, update [play-store-release.md](play-store-release.md) and [release-process.md](release-process.md). After the last one, move what is still useful from this plan there and delete it.

## What only the maintainer can do

Before phase 1:

- [x] Create the variable `PLAY_STAGING_PROPERTIES`.

Before phase 2:

- [x] In Google Cloud, enable the Google Play Developer, IAM, Security Token Service and IAM Service Account Credentials APIs. Create the service account and the Workload Identity provider, and give the `play-testing` identity `roles/iam.workloadIdentityUser` on the account.
- [ ] In Play Console, invite the service account under **Users and permissions** (add the read-only app information permission if the first dry run may not list tracks), and create the closed tracks for phone and watch with testers and countries.
- [ ] Create the Environment `play-testing` with the secrets and variables above, `PLAY_TRACKS` after the first dry run.

Before phase 3:

- [ ] Put the production backend online (`api.ridehud.techbuz.net` has no address yet) and finish the production items for App Check, Play Integrity and the reviewer account in [todo/progress.md](../todo/progress.md).
- [ ] Create the variable `PLAY_PRODUCTION_PROPERTIES`.

## Risks

- **Play may accept only `draft` releases** while the app itself still counts as a draft in Play Console. Then upload with `draft` and press the rollout button by hand until the first review is through.
- **The Valhalla script has not run on a Linux runner yet.** Phase 1 comes first for this reason.
- **A release build can fail after the tag exists,** because pull requests build only debug. Fix it and cut the next candidate.
- **After a rejected review** Google may refuse the commit until the changes are sent for review by hand. The script then shows Google's message, and the release is finished in Play Console.
- **A bad release** is stopped in Play Console. Play never accepts an older version code, so the fix is always a new version.
- **If the upload key leaks,** ask Google to reset it. Google holds the key that signs what riders install.
