# Google Play purchases and restoration

The Play phone build uses Google Play Billing for auto-renewing Pro subscriptions and non-consumable Lifetime Offline purchases. The [Worker](backend-proxy.md) verifies each receipt and acknowledges eligible purchases. Neither FOSS nor Guest mode needs billing for offline navigation. The [plan dialog](pro-plans-and-ride-styles.md#play-integration) shows the prices and starts a purchase or a restore for the signed-in rider.

## Configuration

Set `PLAY_PRO_SUBSCRIPTION_IDS` and `PLAY_PRO_LIFETIME_IDS` to disjoint, comma-separated product IDs from Play Console. Use the same values in the Worker environment and in Gradle properties or untracked `local.properties`. Leave a list empty to disable that category. There are no default products or prices. The Play client also needs an HTTPS `RIDEHUD_BACKEND_PROXY_URL`. The Worker needs the correct `ANDROID_PACKAGE_NAME` and a service account with Android Publisher permissions to read and acknowledge both products and subscriptions. Keep service credentials on the Worker.

## Integration

- Pass `EntitlementRepositoryFactory.create(appContext, proxySubject, proxyAuth, appScope)` the current verified subject flow and a provider of fresh identity and attestation headers without purchases. `AppContainer` does this. An absent verified rider keeps entitlement Free.
- Supply the same exact UTF-8 subject on both sides, in the form `firebase:<projectId>:<uid>`. The UID is case-sensitive. The Worker requires `AttestationResult.riderVerified == true` before accepting a receipt or returning checkout information. The identity verifier must set this only after verifying the Firebase rider. An app ID or Integrity nonce alone cannot authorize a purchase.
- For each proxy request copy the three Play fields from `entitlements.purchaseHeaders(expectedSubject)` into the fresh auth headers. The original request subject, current subject and receipt owner must agree. Never log headers, purchase objects or tokens.
- Use `entitlements.purchases` when present. `offers()` returns Play-formatted prices, product IDs, tiers and, for subscription base plans, the base plan ID and ISO 8601 billing period. Only single-phase recurring base plans and standard one-time purchases are shown. `purchase(activity, offer)` checks the current quote and launches checkout. Observe `status` for pending, cancellation and failure. `restore()` queries Play for owned purchases. Only `state.hasAccess(feature)` decides access. Lifetime Offline includes local features and region downloads. It retains the Free online trial and excludes sync.

## Verification and recovery

Before checkout, the client posts the product ID and type to `/v1/entitlement` without a receipt. The Worker checks the configuration and returns the verified subject hash with a Free decision. The client compares that hash to the lowercase SHA-256 hex digest of its current subject and supplies it to Play as the obfuscated account ID. Checkout success alone grants nothing.

On a purchase update, sign-in, foreground resume, expiry or restore, the repository queries Play. It sends completed purchases to the same endpoint with `X-Play-Purchase-Token`, `X-Play-Product-Id` and `X-Play-Purchase-Type` (`subscription` or `inapp`). The Worker bypasses cached tiers and checks Play's account binding, product and active state. It acknowledges pending acknowledgements after verification. A failed purchase update or an empty inventory immediately after a purchase callback triggers one retry after 30 seconds for the same rider. Until then the purchase counts as pending, not as failed. If Play never answers a checkout, coming back to the app allows another one. `UNVERIFIED` means that a purchase exists which could not be checked, and it stays until a later check finds the purchase or a restore finds none. A canceled later checkout replaces it. `FAILED` and `CANCELED` only say how the last checkout ended, and are forgotten once the rider has seen them. A subscription that ends goes back to `IDLE`. Subsequent refreshes and restores retry outstanding acknowledgements. Pending payments never grant access. Canceled subscriptions retain their paid period. Expired, suspended, refunded, missing and wrong-owner purchases lose access when reconciled.

All routes share a per-rider limit on uncached receipt checks. Before calling Publisher, the Worker reserves an attempt against the lower of the Free and Pro per-minute limits. Failed checks and acknowledgement failures count. Once both ordinary tier limits are exhausted, no further Publisher work starts in that minute. Cached requests skip the attempt counter. The ordinary request counter still charges once at the resolved tier.

The response contains `subjectHash`, `tier` and, for a subscription, `expiresAtEpochSec`. A subscription takes priority over Lifetime Offline until expiry. Offline restarts can reuse previously verified decisions for the same subject from private no-backup storage. A subscription ends at its verified expiry even offline. Lifetime Offline has no local time limit. A successful empty Play query clears saved access. The client replaces the grant file atomically. Each decision includes a SHA-256 digest of the receipt token so an outage can preserve only the matching receipt. Purchase tokens stay in memory and are reacquired from Play. Remote revocations require connectivity. Ordinary proxy requests can use a previously verified tier until the shorter of its paid expiry and the configured cache lifetime.

## Pro without a purchase

Staging testers and the [account for Google's reviewers](play-store-release.md#the-account-for-googles-reviewers) have the subscription without buying it. When a signed-in rider has no valid purchase, the app posts to `/v1/entitlement` with no product and no receipt. The Worker answers `PRO_SUBSCRIPTION` for 24 hours if the account is listed, and `FREE` otherwise. The app asks at every start and restore, and at most once an hour when it comes back to the front. It stores the answer like a verified purchase, so Pro survives an outage until those 24 hours are over. A purchase always goes first. An older Worker refuses the question with 503, and the rider then stays Free.

## Make a test purchase

A Google account on a license testing list of the Play Console buys with test cards and is never charged. It can also use a debug build installed over USB, because only the package name has to match.

1. In Google Cloud, enable the Google Play Developer API and create a service account with a JSON key. In the Play Console invite its address under **Users and permissions** with **View financial data, orders, and cancellation survey responses** and **Manage orders and subscriptions**.
2. Save `GOOGLE_SERVICE_ACCOUNT_EMAIL`, `GOOGLE_SERVICE_ACCOUNT_PRIVATE_KEY` and `PLAY_PRO_SUBSCRIPTION_IDS` in the `staging` Environment and deploy the Worker with `sync_secrets` on. Save the service account first: with product IDs but no service account every staging deploy that syncs secrets stops.
3. Follow [testing against staging](test-against-staging.md), and build with the same product IDs: `./gradlew :app:installPlayDebug -PPLAY_PRO_SUBSCRIPTION_IDS=<product ID>`.
4. Use the tester's Google account in the Play Store. Sign in to RideHud with a verified account that is not in `TESTER_ACCOUNTS`, because the server counts those as subscribed without a purchase.
5. Open **Settings > RideHud Pro** and buy with **Test card, always approves**. If Play offers only real ways to pay, stop: that account is not a license tester.

A yearly test subscription [renews every 30 minutes, at most six times](https://developer.android.com/google/play/billing/test), so Pro ends after a few hours and has to be bought again. Google refunds a test purchase that is not acknowledged within minutes, so a purchase that disappears again means the Worker could not verify it.

## Verification before release

Local tests use fake stores, intercepted HTTP and synthetic Publisher responses. Run `./gradlew :app:testPlayDebugUnitTest :app:testFossDebugUnitTest :app:lintPlayDebug :app:lintFossDebug` and run `npm run typecheck` and `npm test` under `backend/worker`. Validate actual product visibility, acknowledgement, pending completion, restore after reinstall, cancellation, refunds and account switching with licensed testers before enabling purchases. Test resubscribing from Play after expiry and confirm whether the new receipt retains the obfuscated account ID. A missing owner must leave access Free and the purchase unacknowledged. No live products, prices, service credentials or deployment are included.
