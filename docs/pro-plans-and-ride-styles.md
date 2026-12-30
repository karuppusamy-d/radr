# RideHud Pro plans and motorcycle ride styles

## Using the app

On Play builds, Settings > RideHud Pro shows the current plan and compares Lifetime Offline and subscription benefits. The same dialog opens from Offline Maps on Free, from locked motorcycle styles in Explore and from the existing Theme Studio prompt. Closing it returns to the original screen or prompt. If the repository grants Studio access while that prompt is open, the app opens Studio directly.

Free riders can still select **Continue without upgrading**. This stores only the local Studio honor preference. It has no effect on routing, regional pack limits or account state. FOSS keeps this option, omits store actions and hides locked ride styles. No account or store is required for local navigation.

In Explore, select Motorcycle, choose a destination and tap a style in the route preview. The row scrolls horizontally and locks during motion lockout. Changing the style recalculates the route and clears the old preview until the result arrives. Tapping the style already shown or loading does nothing, so it cannot spend another hosted trial request. Tapping it again after a failure or a fallback, or choosing the same rider profile, retries the request. A new destination or a different profile resets the style to Balanced. The preview card scrolls when the screen is too short for its controls, such as a phone in landscape. Bicycle never sends motorcycle options.

Free riders can keep 2 [trip templates](trip-templates.md); Lifetime Offline and subscriptions raise that to 100. Riders who leave Pro can still open, rename and delete all the ones they have.

| Style | Access | Valhalla preferences |
| --- | --- | --- |
| Balanced | All | Default costing, no extra options |
| Fastest | All | Favors highways and accepts tolls |
| Curvy | Lifetime Offline or subscription | Strongest highway avoidance, reduced toll preference and the existing Curvy trail preference, with unpaved roads excluded |
| Scenic | Lifetime Offline or subscription | Low highway preference, strongest toll and track avoidance and unpaved roads excluded |

These are road preferences. Valhalla does not score views or count bends here, and the same road can win under several styles. Preview times remain the app's distance-based estimates.

## The shared support popup

Reversing a trip, the monthly recap, the ride journal and packing lists are free. On Play builds they share one popup with **Continue free** and **See Pro** ([SupportPrompt](../app/src/main/java/net/techbuz/ridehud/ui/upgrade/SupportPrompt.kt)). It appears only after the rider has what they asked for, never before, and never during a ride, on the watch, on a paid plan or in the FOSS build. **Continue free** is remembered in its own preference and ends the question for all four features, and a rider who already continued free in Theme Studio is never asked. It does not open Theme Studio or change any access. It appears at most once each time the app is opened, so closing it without an answer gives peace until then. Starting a ride closes it.

## Routing and access

[FallbackRoutingProvider](../app/src/main/java/net/techbuz/ridehud/data/navigation/FallbackProviders.kt) reads the latest entitlement on each plan or reroute. The Studio honor flag never grants `CURVY_SCENIC_ROUTING`. Lifetime Offline uses installed Valhalla tiles for paid styles. Subscription can also use hosted Valhalla. Standard requests retain the existing hosted trial and offline fallback behavior. The [backend quota rules](backend-proxy.md) are unchanged.

Both Valhalla paths send the [same typed preferences](../offline-valhalla/src/main/java/net/techbuz/ridehud/offline/valhalla/ValhallaRouteRequest.kt). If eligible Valhalla providers fail, PMTiles tries standard routing and Explore highlights Balanced with a fallback message. If the graph also fails, the preview shows a routing error or a map coverage hint and disables starting. The applied style travels in the local active route snapshot and through live reroutes. A PMTiles fallback also records the style the rider asked for, so each later reroute tries it again while the plan still allows it. Older snapshots default to Balanced. The watch protocol is unchanged. A downgrade during preview triggers a new Balanced plan. An active ride continues to give directions and its next reroute checks access again. Access is also checked after each hosted or native request, so a paid result that arrives after a downgrade is discarded. If a saved ride used a style the current plan no longer allows, the recovery prompt offers **Replan** instead of **Resume**: it clears the saved ride and previews a Balanced route to the same destination.

## Play integration

[MainActivity](../app/src/main/java/net/techbuz/ridehud/MainActivity.kt) gives the plan dialog its state from [UpgradeBilling](../app/src/main/java/net/techbuz/ridehud/ui/upgrade/UpgradeBilling.kt), which turns `EntitlementRepository.purchases` into prices, buttons and messages. FOSS builds and Play builds without product IDs have no controller, so they show that purchases are unavailable. A rider who is not signed in with a verified account is asked to sign in. See [Play billing](play-billing.md) for the product IDs, the checks and test purchases.

- Opening the dialog or **Refresh prices** loads the offers and drops the old ones first. Each button buys its exact offer, including the base plan, and a button of an older list does nothing. The dialog accepts one-time Lifetime offers and subscriptions with a single positive ISO day, week, month or year interval. It hides incomplete prices, unsupported periods and already owned benefits.
- Nothing can be tapped while a request runs, while Play's checkout is open or while a payment is pending. A canceled or failed purchase frees the buttons again, and **Restore purchases** works even without prices. Another rider or a recreated activity starts afresh.
- Opening checkout, a pending payment or a restore alone never unlock anything. Only `EntitlementRepository.state` and `hasAccess` grant benefits. A restore says whether it found nothing, failed, or found a purchase that cannot be verified for this account, which is what a purchase of another RideHud account looks like.

## Local checks

Run `./gradlew --offline :app:testFossDebugUnitTest :app:testPlayDebugUnitTest :offline-valhalla:testDebugUnitTest :app:lintFossDebug :app:lintPlayDebug :offline-valhalla:lintDebug`. The tests use fake purchase callbacks, a fake Valhalla engine, intercepted hosted requests, temporary route snapshots and controlled coroutine scheduling. Device layout checks and ride tuning remain pending.
