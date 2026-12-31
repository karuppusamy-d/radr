# Privacy policy

[`web/privacy/index.html`](../web/privacy/index.html) is the privacy policy. The [invite page Worker](group-rides-invite-page.md) serves it at `https://ridehud.techbuz.net/privacy`. Google Play asks for this address under **App content > Privacy policy**, and wants a link inside the app too. The link is in **Settings > Attribution & Privacy** and on the first sign-in screen ([`PrivacyPolicyLink.kt`](../app/src/main/java/net/techbuz/ridehud/ui/settings/PrivacyPolicyLink.kt)).

## Keep three things equal

The page, the Data safety form in Play Console and the app must say the same. Change all of them, and the date on the page, **before** a release that:

- sends data to another company, or sends new data to the server
- keeps something longer, or stops deleting it
- turns on the cloud sync
- changes what a group ride shares, with whom or for how long
- adds analytics, crash reports or ads

The [table of what is deleted](account-deletion.md#on-the-backend) and the [account deletion page](../web/delete-account/index.html) belong to it as well.

## Where each statement comes from

| Statement | Source |
|---|---|
| Online maps come from OpenFreeMap, straight to the phone | `data/map/online/OpenFreeMapTiles.kt` |
| OpenStreetMap or OpenTopoMap, when the rider chooses them | `CURATED_TILE_SERVER_PRESETS` in `data/settings/MapLayerModels.kt` |
| Routes and searches go to Stadia Maps without anything that names the rider | `backend/worker/src/handlers/stadia.ts` |
| Claimed maps and request counts, under a hash of the account ID | `backend/worker/src/subject-quota.ts` |
| Blocked accounts, under a hash of the account ID | [Blocking](group-rides-server.md#blocking) |
| Logs without searches, places or positions | `backend/worker/src/privacy.ts`, and `observability` in `wrangler.staging.json` and `wrangler.toml`: [Cloudflare stores the address of every request](backend-proxy.md#what-cloudflare-stores) unless it is told not to |
| Logs are kept for 7 days at most | The [longest time of Cloudflare Workers Logs](https://developers.cloudflare.com/workers/observability/logs/workers-logs/). Do not send logs anywhere else |
| A purchase check is kept for an hour at most | `ENTITLEMENT_CACHE_TTL_SECONDS` in `backend/worker/src/billing.ts` |
| What the server knows about a group ride | [Group rides server](group-rides-server.md#what-the-server-keeps) |
| Cloudflare can keep a recovery copy for up to 30 days | [Point-in-time recovery of SQLite storage](https://developers.cloudflare.com/durable-objects/api/sqlite-storage-api/), which `SubjectQuota` and `RideRoom` use. Cloudflare does not say whether `deleteAll` clears it, so the policy says that it may stay |
| What live positions share, when, and how long they are kept | [Facts about live positions](group-rides-positions.md#facts-for-the-privacy-policy-and-the-data-safety-form). The policy covers them also for builds without `RIDEHUD_GROUP_POSITIONS_ENABLED`, where nothing is sent |
| The Android backup leaves out the sign-in and the group ride | `app/src/main/res/xml/data_extraction_rules.xml` |
| What Google keeps about sign-ins, and for how long | [Privacy and security in Firebase](https://firebase.google.com/support/privacy) |

## Data safety form

These are the answers in Play Console. Everything is encrypted in transit, nothing is processed only ephemerally, and accounts are made with a password or with Google.

| Data type | Shared | Needed or optional | Purpose |
|---|---|---|---|
| Approximate location | Yes, with OpenFreeMap, or the map server the rider chooses | Needed | App functionality |
| Precise location | No | Optional | App functionality |
| Name, email address | No | Optional | Account management |
| User IDs | No | Optional | App functionality, account management |
| Purchase history | No | Optional | App functionality |
| In-app search history | No | Optional | App functionality |
| Other actions (claimed maps, request counts, membership, role and times in a group ride, blocked accounts) | No | Optional | App functionality |
| Device or other IDs (Play Integrity) | No | Optional | Fraud prevention, security and compliance |

Google, Cloudflare and Stadia Maps work on our behalf, which the form does not count as sharing. Content of group rides is end-to-end encrypted, which it does not count as collected.

Live positions change none of these answers. [Google](https://support.google.com/googleplay/android-developer/answer/10787469) does not count data as collected when only sender and recipient can read it, nor as shared when the rider starts it and expects it. RideHud shows what is shared before the rider creates or joins the ride, and sends nothing before the rider taps Start riding. The times of the records are part of "Other actions".

## Other forms that depend on group rides

| Form | With group rides and live positions | With live positions off |
|---|---|---|
| Content ratings: shares the current and precise location with other users | Yes | No |
| Content ratings: user content sharing (names and the ride name) | Yes | Yes |
| Content ratings: users can report a user or content, and can block a user | Yes, from the first build that has both | The same |
| Location permissions | Navigation and live tracking | The same |
| Foreground service, type location | Navigation and user-initiated location sharing, with a video of each | Navigation, with a video |
| Foreground service, type data sync (watch) | Network processing, Other, with a video of live directions on the watch | The same |

The names of the uses come from Google's pages on [precise location](https://support.google.com/googleplay/android-developer/answer/17033915) and [foreground services](https://support.google.com/googleplay/android-developer/answer/13392821). The form in Play Console words some of them differently, for example "Network processing" where the page says "Network transfer".
