# Group rides: plan

Status: approved on 28 December 2026. Built so far: the server without positions (pull request 1), off by default; its exact interface is in [group-rides-server.md](group-rides-server.md); the keys, encrypted formats and storage on the phone (pull request 2), described in [group-rides-encryption.md](group-rides-encryption.md); planning and packing the shared route (pull request 3), described in [group-rides-route.md](group-rides-route.md); the phone's connection to a ride (pull request 4a), off by default, described in [group-rides-connection.md](group-rides-connection.md); the screens before and around a ride with the invite link (pull request 4b), hidden by the same switch, described in [group-rides-screens.md](group-rides-screens.md); and regroup stops, the check-in, the way back to the shared line and the line while riding (pull request 5), described in [group-rides-regroup.md](group-rides-regroup.md). That is all of phase 1. Of phase 2, the format of position records and the server for them are built (pull request 6), and so are sending, receiving, freshness, gaps and the notification (pull request 7), described in [group-rides-positions.md](group-rides-positions.md). The consent to live positions, the pins on the map, the gaps in the rider list and the dim view (pull request 8) are described there too. That is all of phase 2. Live positions have a switch of their own, `RIDEHUD_GROUP_POSITIONS_ENABLED`, which is off, so no live position leaves the phone of a rider yet. The [invite page](group-rides-invite-page.md) is online for tests. Design: [design/group-rides-prototype.html](design/group-rides-prototype.html).

A small group that already knows each other rides the same route. Each rider sees who is together, who has dropped back and whose position is old. Riders share their live position with the group only, only during the ride, and only after they tap Start riding.

## Decisions

All eight were approved with the plan. The last column names the parts to change if one is ever reversed.

| # | Question | Decision | Affects |
|---|---|---|---|
| 1 | Who pays? | The leader needs the subscription. Guests join free with an account. Lifetime Offline does not cover leading, as with `ONLINE_STADIA_ROUTING` and `CLOUD_SYNC`, because the server runs for the whole ride. | `ProFeature`, create endpoint, one screen |
| 2 | FOSS build | Cannot lead or join at first. `createProxySession` returns null there and the Worker requires app attestation. | Worker authentication |
| 3 | Group size and age | 20 riders, 18 or older, confirmed by the rider | Limits, join screen |
| 4 | Location history | None, anywhere | Nothing is stored, so there is nothing to change later |
| 5 | Hosting | The existing Cloudflare Worker | Server section |
| 6 | Invite address | `ridehud.techbuz.net`, the address the region pack schemas already use. It must stay in use for as long as printed QR codes do. | App Links, invite page |
| 7 | Does the leader accept each rider? | Yes | Key handling, lobby |
| 8 | Bluetooth technology | Plain BLE broadcasts, Android 12 and newer | Phase 4 |

Two answers must come from outside: Stadia on sharing its routes, and a lawyer on age, consent and location law in the countries where the feature is offered.

## Scope

**In:** create a ride from a planned or saved trip, invite by link or QR code, accept and remove riders, one shared route, regroup stops, check-in, live positions, gaps along the route, old-position states, leader and sweep alerts, Bluetooth backup, one line on the watch.

**Left out:** chat, voice, SOS or crash detection, public rides, ride history or replay, WebRTC, LoRa, intercom data links, push messages, iPhone, pausing a share (leave instead), a scanner inside the app (the phone's camera opens the link), changing the shared route during a ride (each phone already finds its own way around a closed road), sharing routes from the hosted router.

**What it must never claim:** RideHud does not watch over anyone. Screens, store text and alerts state what the phone knows ("No contact with Kiran since 09:38") and never guess why or promise help.

## Phases

Each phase ships alone and has a test that decides whether to go on. Phase 0 is throwaway code on staging.

| Phase | Delivers | Go on when |
|---|---|---|
| 0. Test the risky parts | Two phones and one ride room on staging, one position every 10 s, screen off, on real roads | The connection comes back by itself after dead zones, the app is not killed, and the extra battery use over an ordinary RideHud ride is measured and acceptable to the owner |
| 1. Ride together | Create, invite, accept, lobby, same route, regroup stops, check-in by hand. No live position leaves a phone. | Real groups finish rides with it and ask to see each other |
| 2. Live map | Encrypted positions, age of each position, rider list, sharing notice, automatic end | Tunnels, dead zones, a killed app and a flat battery all end in a state that is true on every phone |
| 3. Convoy alerts | "Fell behind" and "lost contact", spoken once to leader and sweep | On test rides, most alerts were right and riders kept them on |
| 4. Bluetooth backup | Phones pass on positions without signal | Measured range and battery use on moving motorcycles, with an intercom and a watch connected, make it worth having |
| 5. Watch | One group line for leader and sweep | No turn is ever delayed, covered or confused with a group alert |

Bluetooth is fourth because it reuses the message format, keys and freshness rules of phase 2, not because it matters less. Its range test needs no server and can run beside phase 1.

## Two earlier fixes, separate from this feature

Both help every rider and ship first. They are built as described in [offline-routing-and-search.md](offline-routing-and-search.md) and [region-catalog-downloader.md](region-catalog-downloader.md), and have not been tried on a phone with a weak signal. This is how the plan put them:

1. **Weak signal.** `FallbackRoutingProvider` waits for the online route to fail before it asks the phone's own router, and `StadiaValhallaRoutingProvider` uses a plain `OkHttpClient()` with no limit on the whole call. After 3 seconds without an answer, start the native router and keep the online request running; take whichever of the two succeeds first. Use the basic PMTiles router only when the online request has failed or 10 seconds have passed, because it is the weakest of the three. Do not simply cancel at 3 seconds: a rider with no offline map would then get no route. Three details matter: `execute()` blocks, so a coroutine timeout alone does not stop it; `getHeaders()` can wait for a token before the call begins and must count toward the 3 seconds; and an online request that loses the race must be cancelled, though it may still use one of a free rider's monthly requests.
2. **Missing maps.** `MapDownloadPromptPolicy` looks only at where the rider is. When a route is planned, check points along it with `OfflineMapCoverage.covers`, match gaps to catalog regions, and offer them. Free riders have two regions, so the card must handle a route that needs more.

## Ride lifecycle

A ride is `LOBBY`, then `RIDING`, then gone.

| Event | Rule |
|---|---|
| Create | Leader only, subscription checked by the server. The phone picks a random 128-bit ride ID, so a repeated request after a lost answer finds the same ride. At most 10 new rides per account a day. |
| Invite | Link and QR code hold the same address. "Make a new link" cancels the old one; riders already in are not affected. |
| Ask to join | Signed in, app attested, valid invite, free place. The guest sees the ride name, leader's name, length and number of regroup stops, but no places until accepted. |
| Accept | Leader, in the lobby or when stopped. Until then the server sends the guest nothing about the group. At most 20 requests wait at a time; they take no places, and the guest can cancel. Names are typed by the guest, so the lobby says to accept only people the leader expects. |
| Start | The leader starts the ride. Each rider then taps Start riding on their own phone, which starts the location service from a visible screen. No phone starts sharing because someone else tapped. The phone reports "started" to the server, and until then the rider is listed as "not started". |
| Late rider | Can ask during the ride. The request waits until the leader stops, and the screen says so. |
| Leave | Any rider, at any speed, also from the notification in one tap. Sending stops on the phone first, and the server is told next, even if that takes until the signal returns. Directions continue. |
| Remove | Leader only. The group key changes. The account cannot rejoin this ride. |
| New leader | The leader hands over in the app. If the leader leaves from the notification or watch, the server picks the sweep, or else the rider who has been in longest. If the server has had no connection from the leader for 15 minutes during the ride (not in the lobby), the sweep may take over while stopped, or any stopped rider if the sweep is not connected either. The current invite secret is a shared item, so a new leader can show the invite and accept riders. |
| End for everyone | Leader only, inside the app, when stopped. A rider who is moving sees one line about it; the full screen is for stopped riders. "End ride" in the notification or on the watch ends only that rider's own directions and leaves the group; for a leader it hands over as above. |
| Arrive | `ArrivalCountdown` ends the directions 30 s after arriving, and sharing ends with them. The phone reports "arrived" to the server, and from phase 2 its last record says so too. The rider stays in the list as arrived, and a leader who arrives first keeps the role. |
| Expire | Lobby after 7 days. Ride 12 hours after its start, or once every member has arrived or left. A group without signal is never expired early. |
| Gone | The server deletes everything. Phones delete keys, names and positions when they learn of it, or by their own clock at the 12-hour limit. |

Consent is asked for every ride, from the leader too: age, who sees what, and for how long. A ride created before phase 2 stays without live positions, because its riders agreed to something else.

A declined account cannot ask again until the leader makes a new link. A phone can be in one group ride at a time. A signed-out guest signs in and returns to the same screen. The FOSS build opens the web page, which says that group rides need the Google Play version.

If Android kills the app, sharing stops. It restarts only when the rider reopens RideHud and taps Resume, as directions do today. The others see an old position in the meantime.

**Accounts and versions.** One account has one place per ride; opening it on a second phone disconnects the first. The invite carries a format version, and an older app shows "Update RideHud to join". Without RideHud, the link opens a static page that explains how to get it.

## The shared route

- **Planned on the leader's phone.** Online routes may not be shared until Stadia agrees. `NavigationRoute` does not say where a route came from, so add a `source` field and refuse to share anything not planned on the phone. Creating a ride plans the trip again with the native router, then the PMTiles one, and shows the result before it is shared. The leader needs offline maps for the whole route; guests do not. A known limit: the native router works inside one region, so a ride across a region border uses the basic PMTiles router, without turn restrictions, and fails when the trip is too long for it. The existing todo about merged Valhalla tiles would fix this.
- **Starts at a meeting point.** The leader picks it. The default is the trip's saved start or first stop, never the current position, so nobody's home is sent to the group. Riders go there with ordinary directions before the ride.
- **Package:** line, turns, regroup stops, labels, rider profile, route revision and a SHA-256 of the line, compressed and encrypted, at most 512 KB. `PersistedActiveRoute` already holds the same fields and is the model for it.
- **The leader's phone loads the package too.** Rounding coordinates changes the length of a line, so all phones must measure on the same bytes.
- **Regroup stops are places on the line** (up to 100 m from it). Setting one does not change the route of anyone on the line. The leader can set or clear one while stopped. Trip stops become regroup stops at the start.
- **Leaving the line and coming back.** Today `RideRerouter` plans to the stops the route began with and then the destination, so one missed turn could send a rider past the place where everyone waits. In a group the reroute goes to the next active regroup stop first, or to the meeting point if the ride has not started. When the phone has been back on the shared line for 10 s, it returns to the shared route, cut at the distance it has reached so that the tracker cannot match an earlier leg.
- **The line stays the same for the whole ride.** The record has a field for the route revision, so changing it can be added later without a new format.

## Gaps and order

Each phone reports how far it is along the shared route, so receivers do not guess on loops or parallel roads.

**A second tracker.** `NavigationService` replaces its route when a rider leaves the line, and `RouteTracker` belongs to that route. It also only looks forward: a rider who turns around on a road the route uses in both directions is soon matched to the return leg, thousands of metres ahead, and a restart on the return leg makes the opposite mistake. Group distance therefore has its own small class, `GroupProgress`, over the shared line:

- It reuses the projection inside `RouteTracker`, which must be made callable. `RouteTracker` itself keeps its behaviour.
- It looks only near the last known distance, equally forwards and backwards: twice the distance ridden since the last match (or the straight distance from it, if that is longer, as after a tunnel), plus 150 m. Riding back, long detours and jumps are all handled by this one rule.
- If two places fit, the one whose direction along the line matches the direction ridden over the last 30 m wins. If both or neither match, the nearest to the last distance wins. Without the direction, a normal way home on the same road is counted backwards. If none fits, the rider is off the route.
- A known limit: someone who turns for home more than about 75 m before the end of an out-and-back leg looks the same as someone riding back to help, so their distance goes down until they pass a part of the line that is not shared.
- The first match of a ride looks near the meeting point, and if the rider is not there, on the whole line with the same direction rule, so a late rider can start along the way. Away from the meeting point the first match waits until the rider has ridden 30 m, because a standing rider has no direction. If the direction still does not decide it, the earlier place wins. The last distance is saved, so a restarted app goes on from there.

| Situation | What the phone sends | What others show |
|---|---|---|
| On the shared line | `alongMeters`, on route | Gap along the road, order in the list |
| Left the line, or rerouted | Position, last `alongMeters`, off route | "Off the route, 1.2 km away", straight line, no order, no "fell behind" |
| Back on the line | On route again | Normal |
| Riding back along it to help someone | `alongMeters` going down, on route | A normal gap that changes. No alert about this rider while it goes down. |
| No good GPS (over 50 m) | The last position every 30 s, marked "no GPS" with the age of the fix | "No GPS", with the age of the position. In contact, so no alert. |
| Arrived, or not started | Arrived: one last record. Not started: nothing. | The word, no gap. Not counted in "together" and never an alert. |

**Compare the same moment.** Positions are up to 10 s old, which is 220 m at 80 km/h. Each phone remembers its own last minute and each rider's last few positions in memory, and compares two riders at the older of their two times. A rider marked as standing has not moved, so they are compared at the present moment. A position older than 45 s is only a last known place, so it is compared with where the reader is now. Distances are shown in steps of 50 m below 1 km and 0.1 km above.

**Together** means a live position on the route and no large gap to the next rider ahead. "5 of 6" counts riders who have started and not arrived.

**Fell behind** looks at the gap between one rider and the next one ahead. It must stay over 500 m, and over 45 s of riding at the group's speed, for 60 s. Group speed is the median of the live riders over the last 2 minutes, and at least 20 km/h (10 for bicycles). A message never includes the person reading it, so a sweep who drops back hears nothing about it. The clock pauses while half the group stands still, as at a red light, and within 1 km of an active regroup stop. A gap in the middle is one message about the riders behind it, not one each. The distance shown is from the person reading it. It clears at half the distance and is not repeated for 10 minutes. These numbers live in one file, `GroupRideRules`, and are starting points to tune.

**The rider behind is never told.** Their phone shows the next regroup stop, or only "Group ride, 6 riders" when there is none. A message such as "you are 1.2 km behind" invites speeding.

## Old positions

The age that counts is the time since the phone was last heard, which is not the age of its GPS fix. Someone parked under a roof has no GPS but is still in contact.

| Last heard | State | Shown | Alert |
|---|---|---|---|
| Up to 45 s | Live | Filled pin | None |
| 45 s to 3 min | No update | Dashed pin where the rider was, with its age | None |
| Over 3 min | Lost contact | Same, with the clock time of the last position | Leader and sweep, once, from phase 3 |

- The pin stays where the rider last was. At riding speed it is soon behind and off the screen, so the line and the list carry the message.
- Phones send every 2 s while moving, or every 5 or 10 s if the rider chooses so, and every 30 s while standing. It was 10 s until the first road test, which felt slow. After a gap only the newest position is sent.
- Ages use the server's clock. The phone notes the server time when it connects and counts on from there with `elapsedRealtime`, so a change of the phone's clock does no harm. Records more than 60 s in the future are ignored, by phones and by the server, so one bad record cannot block a rider's later ones.
- When the phone itself has no connection, the line says that ("No signal. Riders as of 4 min ago") and no rider is reported as lost.

## Encryption and keys

Goal: the server passes messages on and cannot read them, and an invite link alone shows no positions. All of this uses Google Tink (Apache 2.0, new dependency); no cipher or key exchange is written by hand. Records use its raw mode without the 5-byte prefix, and key boxes use DHKEM X25519, HKDF-SHA256 and AES-256-GCM. An outside review of this section comes before phase 2 is released.

| Key | Made by | Known to | Used for |
|---|---|---|---|
| Invite secret, 256 bit | Leader's phone | Whoever has the link | HKDF gives an invite key, which hides the ride preview and join requests, and a join token, which the server checks as a hash |
| Rider key pair (HPKE, X25519) | Each phone, per ride | Public half to the group | Receiving the ride key |
| Ride key, 256 bit, numbered | Leader's phone | Accepted riders | HKDF gives separate keys for positions and for shared items (roster with the route's key, invite secret, regroup stop, check-ins) |

1. The link is `https://<invite host>/j/1<ride ID>#<invite secret>`. Browsers do not send the part after `#`, and the web page has no analytics and may not make network requests.
2. The guest's phone sends its name and public key, encrypted with the invite key. The server cannot swap the public key, because it does not have the invite key.
3. On Let in, the leader's phone adds the guest's number, name and public key to the roster, an item encrypted with the ride key, so every later leader has public keys that the server could not change. It then encrypts the ride key to that public key, and encrypts the result again with the invite key, so the guest knows it came from a holder of the invite and not from the server. Ride ID, key number and member number are bound into both layers.
4. **Removing a rider changes the ride key.** Cutting them off at the server is not enough: they still have the old key, and Bluetooth does not pass through the server. The leader's phone makes the next key and one box for each remaining rider: the new key encrypted to that rider's public key, then encrypted again with the previous ride key. Ride ID, new key number and member number are bound into both layers here too. The removed rider can open the outer layer but not the inner one. The server stores the boxes until the ride ends, so a phone that was offline opens them in order. A phone checks the tag of every record before it keeps, shows or passes it on. Once a phone has sent one record with the new key, the others refuse its old-key records.
5. **Shared items move to the new key.** A late rider gets only the newest key, so with the boxes the leader's phone also sends the roster, invite secret and regroup stop again, encrypted with the new key. Each phone does the same with its own check-in. The route is encrypted once with its own random key, which is kept in the roster item, so it never has to be uploaded again. Items carry their key number in readable form, and the server refuses one with an older number; the phone sends it again after opening its box.
6. **Leaving does not change the key.** The server stops sending at once. What remains is that a rider who left could read the group's Bluetooth messages from close by. The leader can remove them to close that.
7. **A phone that is offline during the change keeps using the old key until it connects.** Until then the others can read it, it cannot read them, and so can the removed rider if they are within Bluetooth range. The screens must not promise more than that.

Keys are stored encrypted by the Android Keystore, as `KeystoreRefreshTokenCipher` does for the sign-in token. The file must be added to `backup_rules.xml` and `data_extraction_rules.xml`, because `allowBackup` is on and only the account file is excluded today.

Labels inside the format use `group-ride/v1`, not the app's name.

## Messages

### Position record, 79 bytes

The same bytes travel through the server and over Bluetooth, so a phone can pass on a record it did not write.

| Part | Bytes | Content |
|---|---|---|
| Header, readable | 7 | Format version (1), key number (1), member number (1), time sent in seconds, by the server's clock (4) |
| Nonce | 24 | Random. XChaCha20-Poly1305 allows random nonces, so an app restart cannot repeat one. |
| Encrypted body | 32 | Latitude and longitude (4 + 4), along (4), distance from line (2), route revision (2), speed (1), heading (1), accuracy (1), flags (1: on route, no GPS, arrived, standing), age of the GPS fix (2), 10 reserved |
| Tag | 16 | Also covers the header and the ride ID |

Numbers are big-endian. Time is unsigned seconds since 1970. Latitude and longitude are signed, in steps of 0.0000001 degree. Along is unsigned metres; distance from the line and fix age stop at 65,535; speed is km/h up to 255; heading is in steps of 360/256 degrees; accuracy is metres up to 255. Member numbers count up and are never used twice in a ride, so a ride can take 255 requests to join in total and the key can change 255 times.

The time is also the order: a receiver keeps a record only if it is newer than the one it has for that member. The length never changes, so it reveals nothing.

### Server interface

Commands are ordinary HTTPS requests, so they reuse the Worker's sign-in, errors and logging. The WebSocket carries events down and positions both ways. Every command can be repeated safely.

All requests need sign-in and app attestation, as today. The join token is sent as well, in a header, never in the address. A repeated create must come from the same account.

| Request | Who | Purpose |
|---|---|---|
| `POST /v1/rides` | Subscriber | Create: ride ID, join token hash, encrypted preview |
| `GET /v1/rides/:id/preview` | Join token | Encrypted preview, state, free places |
| `POST /v1/rides/:id/join` | Join token | Encrypted name and public key. Answers pending, with a member number. |
| `POST /v1/rides/:id/members/:n` | Leader, or a rider taking over | Accept, decline, remove, set role, with key boxes where needed |
| `POST /v1/rides/:id/state` | Leader | Start, end |
| `POST /v1/rides/:id/invite` | Leader | Replace the join token hash and preview |
| `POST /v1/rides/:id/me` | Member | Own state only: started or arrived. The server cannot read the flags inside a position record. |
| `POST /v1/rides/:id/leave` | Member or pending | Leave, or cancel a request |
| `PUT` and `GET /v1/rides/:id/route` | Leader, member | Encrypted route package |
| `PUT /v1/rides/:id/items/:kind` | By kind | Regroup stop and invite secret (leader), own check-in (member), encrypted |
| `GET /v1/rides/:id/live` | Member or pending | WebSocket |

Events are JSON text: `hello` (own number, server time, members, roles, key boxes, items, newest positions), `member`, `key`, `item`, `route`, `state`. Binary frames are position records. Close codes: 4001 removed, 4002 ended, 4003 opened on another phone, 4004 declined. An unknown event is ignored. A missing, ended or cancelled ride gives the same 404, so guessing learns nothing.

## Server

One `RideRoom` Durable Object per ride in the existing Worker, beside `SubjectQuota`.

- **Storage:** ride (with a field, set at creation, that says whether it has live positions), members (number, `subjectHash`, role, state), encrypted items, key boxes, encrypted route. Positions are not written on each update. The newest record per rider is kept in the WebSocket attachment, which survives hibernation, and is written to storage only when that rider disconnects, normally or by an error, because attachments are lost then.
- **Hibernation:** use `acceptWebSocket` and no `setTimeout` or `setInterval`. A timer, for example to bundle updates, would keep the room billed for the whole ride. One alarm covers the next expiry. Protocol pings are answered without waking the room.
- **Rules it enforces without reading content:** membership and role, 20 riders, record length, active member number, newer than the last one, not more than 60 s ahead of the server's clock, one record a second per phone with up to 120 at once after a dead zone, item and route sizes.
- **Relayed records (phase 4, not built yet):** a phone may send another member's record, for riders out of signal, but only if the server has not already delivered that record or a newer one. The record goes to storage. A socket can look open for a while after a phone loses signal, so the server compares the attachment and storage and uses the newer one. The server cannot check the author; receivers check the tag. A dishonest rider can therefore disturb relayed records until removed.
- **Worker changes found in the code:** `withSecurityHeaders` builds a new `Response`, which would lose the WebSocket, so an upgrade must skip it. `classifyRoutePattern` and the method check need the new paths, and logs must keep `:id` instead of the real ID. Ride calls, and the 10 new rides a day, need their own counters in `SubjectQuota`: on the shared one, a phone reconnecting in weak signal would use up the 12 requests a minute it also needs for routes and maps.
- **Setup:** migration `v2` with `new_sqlite_classes`, in both `wrangler.toml` and `wrangler.staging.json`, and a `RIDES_ENABLED` variable to switch the feature off.

Cloudflare rather than a self-hosted server: sign-in, attestation, subscription checks, tests and staging already run there, an idle room is not billed for time, and nobody has to keep a machine up on a Sunday morning. The room is one class with a small interface, so a move stays possible.

## On the phone

| Part | Job |
|---|---|
| `domain/group/` | `GroupRideRules`, `GroupProgress`, order, gaps, states, the one line to show. Pure Kotlin. |
| `data/group/` | Wire format, keys, `GroupRideStore`, later the Bluetooth link |
| `data/group/GroupRideRepository` | One per app, in `AppContainer`. Owns the connection, lobby, roster, regroup stops and check-ins, so these work without location and before directions start. |
| `navigation/GroupPositionSender` | Lives in `NavigationService` while riding, from phase 2. Sends the own position and asks for voice. |
| `ui/group/` | Create, invite, join, lobby, list, sheets |

- **One line while riding**, under the turn. No list, names to tap or chat at 8 km/h or more (`RiderSafetyPolicy`); Leave group stays available. In passenger mode the list opens, as other controls do. The first case that applies is shown:

| Order | Line | Who sees it |
|---|---|---|
| 1 | "No signal. Riders as of 4 min ago", when nothing arrives by Bluetooth either | Everyone |
| 2 | "No contact with Kiran since 09:38" | Leader, sweep |
| 3 | "Joel is 1.2 km back" | Leader, sweep, only about riders behind them |
| 4 | "Regroup at Hill Cafe, 2 km", within 2 km | Everyone |
| 5 | "Kiran: no update for 2 min" | Leader, sweep |
| 6 | Regroup stop further ahead for a rider who is behind; "Bluetooth only: 3 riders nearby"; "All 6 together" when that is true | Everyone |
| 7 | "Group ride, 6 riders" | Everyone else |

- **Voice:** `VoiceGuidanceController.onNavTick` speaks with `QUEUE_FLUSH`, which cuts off whatever is being said. A group sentence is spoken only with no turn inside `TurnLead`, never flushes a turn, and is dropped after 30 s instead of being spoken late. It follows the ride's mute button. Any intercom that plays phone audio carries it.
- **Notification:** "Sharing location with 5 riders" and a Leave group button on the existing ride notification. No names, as that notification is visible on a locked phone.
- **Locked ride view and dim view:** the locked view shows the other riders on the map by their initials, and nothing else about the group. That was added after the first road test, and the consent says it. The dim view shows them too, except in Turn-Only, and a line only for the first four cases above, and none while the phone is locked, because `LockedRideScreen` uses the same view.
- **Without directions running**, for example in the lobby or without location permission, the app stays connected only while it is open. It catches up when opened.
- **Reconnecting:** wait 1, 2, 4 and up to 60 s with a random part, and try at once when Android reports a network.
- **Text** goes through the string resources in all 10 languages, with the long-label rules in [internationalization.md](internationalization.md).

## Bluetooth backup

**Use plain BLE broadcasts, not Nearby Connections.**

| | BLE broadcasts | Nearby Connections (Cluster) |
|---|---|---|
| Fit | "Newest position of each rider" is a broadcast. Any phone in range hears it, with nothing to connect. | Needs connections, and our own code to keep them as bikes move in and out of range |
| Data collection | None | Google's SDK collects usage data. [product-requirements.md](product-requirements.md) rules out third-party analytics. |
| Permissions | Nearby devices (scan, advertise) | The same, plus Wi-Fi and, on newer Android, local network |
| Weak point | Needs phones with extended advertising; Android's flag for it must be checked on each phone | Hides radio differences between phones |

If too few test phones support extended advertising or the range is poor, phase 4 tries Nearby on the same rides before giving up. Official Bluetooth Mesh needs a proxy device for phones, and no public data access was found for Cardo or Sena intercoms.

- **What is sent:** service data under one 128-bit ID, a 4-byte tag made from the ride ID that changes every 15 minutes, and two 79-byte records: the phone's own and one it knows from someone else, changing about every second. That is 180 bytes, below the 251 bytes Android allows when a running broadcast is updated. Phones that report less than 180 bytes (`leMaximumAdvertisingDataLength`) cannot take part.
- **Passing on:** newest record per member wins, so nothing circulates forever and no hop count is needed. Records older than 3 minutes are not passed on. A phone with signal also sends what it hears to the server and broadcasts what it gets from there.
- **Only positions.** Accepting, removing and regroup stops need the server. Without signal the screen says that a regroup stop will be sent later.
- **Android 12 and newer.** On Android 10 and 11 a service that searches for Bluetooth devices needs background location, which RideHud does not ask for. `BLUETOOTH_SCAN` is declared `neverForLocation`; Android may then hide some beacons, so check that our broadcasts still arrive.
- **Scanning** must ask for non-legacy broadcasts (`setLegacy(false)`, and `setLegacyMode(false)` on the sending side), or Android reports none of ours. It uses a filter on the service ID, not on the changing tag, because Android stops unfiltered scans when the screen is off, and runs inside the ride's existing foreground service. Google's service types name Bluetooth under `connectedDevice`, so add that type and its Play declaration in phase 4, and pass it to `startForeground` only when the backup is on and the permission is granted. Test rides must run well past 30 minutes, because Android may slow down long scans.
- **Honest range:** roughly 100 m at best. A rider 1 km back is out of reach unless riders in between form a chain. The design never calls this coverage.

To measure in phase 4: range front to back between moving bikes with phones in pockets and mounts, share of phones that support it, battery use, and dropouts of the intercom or watch.

## Watch

The other riders are on the radar of the watch ([as built](group-rides-positions.md#on-the-watch)). The line below is not built yet.

- `NavTickPayload` gets one optional field, `grp`: kind, short name, metres or time, and an alert number. Old watches ignore it (`ignoreUnknownKeys`), and old phones do not send it. It needs no new path, and it goes stale with the tick that carries it.
- The watch builds the text in its own language. The kind uses `SafeEnumSerializer`, so an unknown kind shows nothing.
- Leader and sweep only, and only "fell behind" and "lost contact". The line replaces speed and arrival at the bottom for 10 s, then goes. It is hidden while a turn is inside `TurnLead`, off route, or when GPS or the phone is lost.
- One short buzz per alert number, different from the turn patterns, never within `TurnLead`. It does not light a resting screen, and always-on does not show the line, because Wear OS may redraw that only once a minute.

## Permissions

| Permission | When | If refused |
|---|---|---|
| Precise location | Start riding, as today | No sharing and no positions of others. Route, regroup stops and check-in still work. Approximate location counts as refused. |
| Notifications | As today | Sharing works. The app's own screen shows that sharing is on. |
| Nearby devices | When the rider turns on Bluetooth backup | Everything else works |
| Camera, contacts, background location | Never | |

Android normally ends an app when a permission is taken away in Settings, so a last message cannot be relied on. The others see an old position, and the phone leaves the group the next time RideHud starts.

## When things fail

| Failure | What happens |
|---|---|
| No signal at the start | Joining and starting need a connection once. After that the route is on the phone. |
| Signal lost while riding | Directions continue, positions age, Bluetooth takes over where possible, the newest position is sent on return |
| Server or Cloudflare down | Same as no signal. The ride itself never depends on the server. |
| Leader's phone dies | The group keeps riding and sharing. Another rider can take over after 15 minutes. |
| No leader and no signal | Riding and sharing go on. Taking over needs a connection. |
| Leave tapped without signal | Sending stops now. The others see an old position until the server hears of it or the ride expires. |
| Removed while offline | The phone learns on its next connection. Until then it works by Bluetooth with the old key; phones that know about the removal hide it. |
| Ride ended while a phone was offline | It stops at its next connection or at 12 hours |
| Sign-in expired on the road | `FirebaseProxySession` renews it on reconnect. If that fails, positions age and the list says to sign in at the next stop. |
| Subscription ends during a ride | The ride continues to its end |
| Two phones, wrong clock | Corrected by server time; without any connection yet, a fix from the future is ignored |

## Privacy and threats

| Who | Can learn | Cannot learn | Answer |
|---|---|---|---|
| Riders in the ride | Name, position, speed, route while it runs | Anything before Start riding or after leaving | Consent screen, notification, one-tap leave. A rider can always take screenshots. |
| Someone with a forwarded link | Ride name, leader's name, length | Places, riders, positions | Leader accepts each rider, link can be replaced |
| Someone with the link of an ended ride | As above, and can create a new ride under its ID, which the old link then opens | Anything of the ended ride, which is deleted | Accepted: they could as well send a link of their own |
| Removed rider | What they saw before. Within Bluetooth range, also phones that have not yet received the new key. | Everything else | Key change, account blocked for this ride |
| RideHud's server | Which accounts share a ride, when each one starts and arrives, IP addresses, record timing | Names, route, positions, ride name | End-to-end encryption, deletion at the end, no ride IDs in logs |
| Server run by an attacker | As above; can also drop or delay messages, refuse a key change, and show an older roster, invite, regroup stop or check-in under the same ride key | Contents | A phone shows ages, so silence looks like silence |
| Stranger near the road | That phones of some group are near | Who or where they are going | Encrypted records, changing tag, rotating Bluetooth address |
| A dishonest accepted rider | Everything the group sees, and could fake another member's position over Bluetooth | | Accepted risk among people who invited each other; remove them. Signatures would add 64 bytes to each record. |
| An abusive partner or parent | A live position, if the victim is made to join | | No hidden mode, permanent notice, ends by itself after 12 hours, no history, 18+, never marketed for watching someone |

Before phase 2 is released: update the privacy policy and Play data safety form, add the location foreground service declaration and its video, and get the legal check on consent and minors. India's rules on tracking under-18s are due in May 2027. Google's page on location sharing allows sharing that a user starts; it does not say how group rides are treated.

[map-controls-revamp.md](map-controls-revamp.md) lists live location sharing as left out because it needs its own privacy decision. Approving this plan was that decision, and that line changes with phase 2.

## Tests

- **Pure Kotlin:** gaps on loops, out-and-back roads and cloverleafs; riding back; turning 0, 20 and 40 m before the end of a leg; restarting on a return leg; a late rider starting along the way; leaving the line and coming back through a regroup stop; no GPS indoors; a red light; every edge of 45 s and 3 min; clock errors; order of the one-line cases; alert limits. Feed recorded GPS through `GroupProgress` for a whole group.
- **Format and keys:** fixed test vectors, wrong key, changed header, repeated and old records, joining before and after a key change, a phone that missed two changes, a late rider who opens route and roster after a key change.
- **Worker:** `vitest` and Miniflare as today: roles, limits, repeated requests, invite replacement, wake after hibernation with positions kept, expiry alarm, deletion leaves no rows, and a check that no log line has a ride ID.
- **Service:** `NavigationServiceTest` style with a fake server: leave without signal, permission withdrawn, process killed, ended while offline, ride stop during a reconnect.
- **Screens:** all 10 languages at 360 dp and on a 192 dp watch, large text, TalkBack, light and dark.
- **Voice and watch:** a group sentence never flushes a turn; a turn inside `TurnLead` hides the line; old and new versions together.
- **On the road:** at least four phones of different makers, one with little battery, through a known dead zone, with an intercom and a watch connected.

## Pull requests, in order

| # | Contents | Phase |
|---|---|---|
| A | Weak signal: start the phone's router after 3 s | Before |
| B | Missing maps: check the whole route | Before |
| 1 | `RideRoom`: create, preview, join, accept, remove, leave, take over, end, expiry, events. Off by default. | 1 |
| 2 | Keys, key boxes, encrypted items, `GroupRideStore`, backup rules, test vectors | 1 |
| 3 | Route source, planning on the phone only, meeting point, route package | 1 |
| 4a | The phone's connection: requests, live events, storing and repeating commands, leaving without signal, the switch in the app | 1 |
| 4b | Screens to create, invite, join, accept, wait in the lobby and take over; directions on the shared route; App Links; invite page | 1 |
| 5 | Regroup stops, check-in, reroute through them, return to the shared line, the line while riding. Release behind the server switch. | 1 |
| 6 | Position record format with test vectors, position records in `RideRoom` | 2 |
| 7 | Gaps and order over the `GroupProgress` of pull request 5, freshness, sending and receiving in `NavigationService`, notification | 2 |
| 8 | Pins, gaps in the rider list, dim view, privacy text | 2 |
| 9 | Fell behind, lost contact, voice | 3 |
| 10 | Bluetooth link, permission, settings | 4 |
| 11 | `grp` field, watch line, buzz | 5 |

Phase 0 comes before pull request 1 and is not merged. Each pull request has its release note in `changelog.d/`, and this page becomes the feature's documentation as phases ship.

## Not known yet

Battery use, Bluetooth range between moving motorcycles, whether a phone copes with an intercom, a watch and the group link together, how many riders want this, how many phones support extended advertising, and the legal points. Phases 0 and 4 answer the technical ones.

## Sources

Read in December 2026: Cloudflare [pricing](https://developers.cloudflare.com/durable-objects/platform/pricing/), [WebSockets](https://developers.cloudflare.com/durable-objects/best-practices/websockets/) and [lifecycle](https://developers.cloudflare.com/durable-objects/concepts/durable-object-lifecycle/); Android [Bluetooth permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions), [background BLE](https://developer.android.com/develop/connectivity/bluetooth/ble/background), [AdvertisingSet](https://developer.android.com/reference/android/bluetooth/le/AdvertisingSet) and [BluetoothLeScanner](https://developer.android.com/reference/android/bluetooth/le/BluetoothLeScanner); Nearby Connections [strategies](https://developers.google.com/nearby/connections/strategies) and [setup](https://developers.google.com/nearby/connections/android/get-started); Google Play [location sharing](https://support.google.com/googleplay/android-developer/answer/13392821?hl=en), [monitoring apps](https://support.google.com/googleplay/android-developer/answer/9888380?hl=en) and [precise location](https://support.google.com/googleplay/android-developer/answer/17033915?hl=en); [Stadia terms](https://stadiamaps.com/terms-of-service/); [India's data law, section 9](https://dpdpa.com/dpdpa2023/chapter-2/section9.html) (third-party site).
