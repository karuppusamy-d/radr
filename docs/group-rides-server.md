# Group rides: server interface

This page is the contract between the phone and the group rides part of the [backend proxy](backend-proxy.md). It describes what [the plan](group-rides-plan.md) calls pull requests 1 and 6. The code is [`ride-room.ts`](../backend/worker/src/ride-room.ts) (one Durable Object per ride), [`handlers/rides.ts`](../backend/worker/src/handlers/rides.ts) (requests, limits, errors) and their tests in [`rides.test.ts`](../backend/worker/test/rides.test.ts).

## The switch

Group rides are off. They are on only when the variable `RIDES_ENABLED` is exactly `true`; both checked-in configurations set `false`, and the GitHub Environment variable `RIDES_ENABLED` overrides them on deploy. While they are off, every ride path answers like a path that does not exist, before sign-in is checked: HTTP 404 with the code `NOT_FOUND`. A ride that is gone has the code `RIDE_NOT_FOUND` instead, so a phone can tell the two apart.

## Rules for every request

- **Sign-in:** the same `Authorization` and attestation headers as [every other request](backend-proxy.md#request-headers). The account behind them is the member; a phone never names another account. For the WebSocket they are checked when it opens.
- **Purchase headers** are read only by `POST /v1/rides`. All other ride requests ignore them, so guests need none, and a Play outage or an ended subscription cannot stop a running ride. The logs therefore show those requests with the tier `FREE`.
- **Join token:** `preview` and `join` also need the header `X-Ride-Join-Token`. It never goes into the address.
- **Bodies** are JSON objects of at most 64 KiB, except the route. Unknown fields are ignored, but an unknown kind inside `items` is refused with 400.
- **Bytes** in JSON and headers are base64url without padding. The server checks only the alphabet and the size of encrypted fields and gives back exactly the text it received.
- **Times** are whole milliseconds since 1970 by the server's clock, in fields ending in `Ms`.
- **Rate limit:** 60 ride requests per account and minute, opening the WebSocket included, counted apart from routes, search and maps. Beyond it: 429 `RATE_LIMIT_EXCEEDED` with `Retry-After`.
- **Answers:** 204 without a body unless this page shows one. Errors use the [usual envelope](backend-proxy.md#http-api-contract) with `code`, `message`, `requestId` and sometimes `details`. A wrong method gets 405 `METHOD_NOT_ALLOWED`.

### Numbers and sizes

| Thing | Limit |
|---|---|
| Ride ID | 16 random bytes, 22 characters. The last character is one of `A`, `Q`, `g`, `w`, as every correct encoder produces. |
| Join token | 32 bytes, 43 characters. The server stores the SHA-256 of these 32 bytes, not of the text. |
| Member number | 0 to 255. The creator is 0, and each request to join takes the next one. Never used twice in a ride. In a path it has no leading zeros. |
| Key number | 0 to 255. A new ride has key 0, and each removal adds 1. |
| Riders in a ride | 20 with the leader |
| Blocked accounts | 200 per account |
| Requests waiting at a time | 20. They take no places. |
| Requests to join in total | 255 per ride, 10 per account in one ride |
| New rides | 10 per account and day (UTC). Repeats do not count. |
| `preview` | 1024 bytes |
| `request` (name and public key) | 512 bytes |
| `box` | 512 bytes |
| Item `roster` | 16,384 bytes |
| Items `invite`, `regroup`, `checkin` | 1024 bytes each |
| Route package | 524,288 bytes, sent raw |

Sizes are those of the decoded bytes. Too large is 413 `PAYLOAD_TOO_LARGE`; anything else that does not fit this page is 400 `INVALID_REQUEST`, `INVALID_JSON` or `EMPTY_BODY`.

### Repeats

Every command may be sent again after a lost answer, with the same body, and then changes nothing. Three points matter:

- Send **the same bytes** again, not a fresh encryption of the same content. A different `request` in `join` is a conflict, and a repeated `remove` or `accept` keeps the boxes of the first one.
- A command can end the ride: `state` with `ended`, but also a `leave`, `remove` or `arrived` that [leaves nobody to wait for](#when-a-ride-ends). Its repeat then gets 404 `RIDE_NOT_FOUND`. Treat that as success.
- Send the commands of one phone one after the other. The server cannot know that an old `PUT` overtook a newer one.

### Which place a late request means

`leave` and `me` can wait on a phone without a signal for hours. Until then the same account may have left and joined again on another phone, and that gave it a new place with a new number. So both name the place they mean. When it is not the account's present one, the answer is 204 and nothing changes. A body that names no place gets 400 `INVALID_REQUEST`.

The other requests do not name a place. An old phone that opens the [live connection](#the-live-connection) still closes the one of the new phone with 4003.

## Member states

| State | Meaning |
|---|---|
| `pending` | Asked to join. Only the leader sees it. |
| `joined` | Accepted. During the ride this is the plan's "not started". |
| `started`, `arrived` | Reported by the rider's own phone |
| `left` | Left, or cancelled the request |
| `removed` | Removed by the leader. This account can never come back to this ride. |
| `declined` | Request declined. The account can ask again after the leader replaces the invite. |

`joined`, `started` and `arrived` are "in the ride" below. Roles are `leader`, `sweep` and `rider`; there is always exactly one leader and at most one sweep.

What an account may do depends on its place. An account without one, or with one that ended in `left`, gets 404 `RIDE_NOT_FOUND` from everything except `preview` and `join`. A removed account gets 403 `RIDE_REMOVED` and a declined one 403 `RIDE_DECLINED`, also from `preview` and `join` with the right token. The exception is `leave`, which answers 204 to any account that ever had a place. A waiting account gets 403 `NOT_ACCEPTED` from everything meant for riders. A rider gets 403 `NOT_LEADER` from everything meant for the leader.

**404 `RIDE_NOT_FOUND` is always the same answer:** no such ride, ended, expired, malformed ID, missing or wrong join token, replaced invite, or not a member. The app shows "This invite no longer works" or, for a rider, that the ride has ended, and deletes what it stored for it.

## Requests

### `POST /v1/rides`

Creates a ride. Needs the subscription; Lifetime does not cover it.

```json
{ "id": "<ride ID>", "joinTokenHash": "<SHA-256 of the join token>", "preview": "<encrypted>", "livePositions": true }
```

Answers 201 for a new ride and 200 for a repeat by the same account:

```json
{ "number": 0, "ride": { "state": "lobby", "livePositions": false, "key": 0, "routeVersion": 0, "startedAtMs": null, "expiresAtMs": 1799022649342, "leaderAwaySinceMs": 1798417849342 } }
```

A repeat returns the ride as it is now and changes nothing in it, also when the invite was replaced or the leader changed since. Afterwards the leader's phone uploads the items `roster` (with its own public key) and `invite`, and the route.

Errors: 403 `SUBSCRIPTION_REQUIRED`; 503 `BILLING_UNAVAILABLE`; 429 `RIDE_QUOTA_EXCEEDED` with `Retry-After` until the next day; 409 `RIDE_EXISTS` when the ID belongs to another account, or its creator has left.

`livePositions` says whether the ride has [live positions](#position-records). It is `false` when it is left out, and is fixed when the ride is created, because every rider agreed to one or the other. A repeat with another value changes nothing.

### `GET /v1/rides/:id/preview`

Needs the join token.

```json
{ "preview": "<encrypted>", "state": "lobby", "livePositions": false, "freePlaces": 14 }
```

`state` is `lobby` or `riding`.

### `POST /v1/rides/:id/join`

Needs the join token. Body: `{ "request": "<encrypted name and public key>" }`. Answers 200:

```json
{ "number": 3, "state": "pending" }
```

The same `request` again returns the same number with the current state, which may be `joined` by then, and works even if the invite was replaced in between. Then open the WebSocket to wait for the answer.

| Error | Meaning |
|---|---|
| 409 `ALREADY_IN_RIDE`, `details: { number, state }` | The account has a place with another `request`, for example from its other phone. To take over with a new key pair, `leave` first and join again. A leader who does that hands over the ride. |
| 409 `RIDE_FULL` | 20 riders |
| 409 `REQUESTS_FULL` | 20 requests are waiting |
| 409 `JOIN_LIMIT` | The ride or this account has used up its requests |
| 409 `RIDE_HAS_BLOCKED` | Somebody whom this account has [blocked](#blocking) is in the ride. `preview` answers it too. |

### `POST /v1/rides/:id/members/:n`

What happens depends on `action`. All of them are for the leader, except taking over and blocking.

**Accept:** `{ "action": "accept", "key": 0, "box": "<ride key for this rider>", "items": { "roster": "<encrypted>" } }`

`key` is the current key number. `items.roster` is required (400 without it), so that a rider is never in the ride without being in the roster. `items` may also carry `invite` and `regroup`. Errors: 409 `RIDE_FULL`, 409 `KEY_MISMATCH`, 409 `RIDER_BLOCKED` when the guest and somebody in the ride are [apart](#blocking). The answer does not say who.

**Decline:** `{ "action": "decline" }`

**Remove:** `{ "action": "remove", "key": 1, "boxes": [{ "member": 0, "box": "..." }, { "member": 2, "box": "..." }], "items": { "roster": "...", "invite": "...", "regroup": "..." } }`

- `key` is the current number plus 1, otherwise 409 `KEY_MISMATCH`.
- `boxes` needs one box for everyone who stays in the ride, **the leader included**. Boxes for others are ignored.
- `items` needs each of `roster`, `invite` and `regroup` that the ride has, encrypted with the new key.
- If something is missing, nothing changes: 409 `KEY_CHANGE_INCOMPLETE` with `details: { members: [2], items: ["regroup"] }`.
- A rider who `left` can be removed too, which changes the key they still have. If that account has come back, use its new number. If it is only waiting again, decline the new request first and then remove the old number; until then both numbers answer 409 `WRONG_MEMBER_STATE`.
- The leader's phone takes the new key from its own box, which it gets back in the `key` event and in `hello`. If the app made a second key after a lost answer, this shows which one counts.

**Set a role:** `{ "action": "role", "role": "sweep" }` or `"rider"`. A new sweep replaces the old one.

**Hand over:** `{ "action": "role", "role": "leader" }`. The old leader stays as a rider.

**Take over:** the same body, sent by a rider with their own number. It works only during the ride, when the server has had no connection from the leader for 15 minutes. While a sweep is connected, only the sweep can do it. The server cannot see whether the rider has stopped; the phone checks that. In the lobby it is refused with 409 `RIDE_NOT_STARTED`, and time the leader was away there does not count after the start. Handing over works in the lobby too.

**Block:** `{ "action": "block", "id": "<16 random bytes>" }`, from any rider in the ride. See [Blocking](#blocking).

| Error | Meaning |
|---|---|
| 409 `RIDE_NOT_STARTED` | Taking over in the lobby |
| 409 `LEADER_PRESENT`, `details: { leaderAwaySinceMs }` | Too early. `null` means connected, or silent for less than 15 minutes; otherwise add 15 minutes. |
| 409 `SWEEP_PRESENT` | The sweep is connected and goes first |
| 409 `HAND_OVER_FIRST` | The leader cannot be removed or get another role before handing over |
| 409 `WRONG_MEMBER_STATE`, `details: { state }` | The action does not fit the member's state, for example accepting a cancelled request. `null` for an unknown number. |

### `POST /v1/rides/:id/state`

Leader only. `{ "state": "riding" }` starts the ride and its 12 hours. `{ "state": "ended" }` ends it for everyone and deletes it. Starting does not mark anyone as started, not even the leader.

### `POST /v1/rides/:id/invite`

Leader only. `{ "joinTokenHash": "...", "preview": "<encrypted with the new invite key>" }`

The old link stops working at once. Riders in the ride are not affected. **Waiting requests are cancelled**, because they are encrypted with the old invite key, which a later leader does not have; those guests need the new link. Declined accounts may ask again. Removed accounts may not. Upload the new secret as the item `invite` as well. With the same `joinTokenHash` only the preview is replaced.

### `POST /v1/rides/:id/me`

`{ "number": 3, "state": "started" }` or `"arrived"`. `number` is the caller's own [place](#which-place-a-late-request-means). Before the start: 409 `RIDE_NOT_STARTED`. `arrived` is final; a late `started` is ignored. `arrived` without `started` before it is allowed.

### `POST /v1/rides/:id/leave`

`{ "number": 3 }`, or `{ "request": "<as sent in join>" }` from a phone that never got the answer with its number. Leaves the ride or cancels a request, but only the [place](#which-place-a-late-request-means) that the body names. If the leader leaves, the sweep becomes leader, or else the rider who was accepted first.

### `PUT` and `GET /v1/rides/:id/route`

`PUT` is for the leader: the encrypted package as the raw body, `Content-Type: application/octet-stream`. It can be replaced in the lobby. After the start a different one is refused with 409 `ROUTE_LOCKED`, but a first upload still works.

`GET` is for riders in the ride and returns the same bytes, with the version in the header `X-Ride-Route-Version`. Before the first upload: 409 `ROUTE_MISSING`.

### `PUT /v1/rides/:id/items/:kind`

`{ "key": 0, "data": "<encrypted>" }`

| Kind | Who | How many |
|---|---|---|
| `roster`, `invite`, `regroup` | Leader | One each |
| `checkin` | Any rider in the ride | One per member, always stored under the caller's own number, deleted when they leave |

`key` must be the current key number, otherwise 409 `KEY_MISMATCH` with `details: { key }`: open the newer box and send the item again with that key. There is no delete. To clear the regroup stop, send an item that says so inside.

## Blocking

Two accounts of which one has blocked the other are never let into the same ride. It does not matter which of them comes second.

| Who comes second | Answer |
|---|---|
| The one who blocked | `preview` and `join` answer 409 `RIDE_HAS_BLOCKED` |
| The one who was blocked | `preview` and `join` answer 404 `RIDE_NOT_FOUND`, the same as for a ride that is gone, so the answer does not name a block |
| Either, when both waited before the leader let one in | `accept` answers 409 `RIDER_BLOCKED` to the leader |

A block changes nothing in the ride both are in already, and the other account gets no event. The phone of a leader therefore sends `remove` or `decline` as well. Everyone else has to leave the ride. The answer is `{ "number": 4 }`, the number the account has in the ride now, or `null`. It is another one than `:n` when the rider left and came back, and `remove` works only with the new one. A waiting guest is named only to the leader.

`POST /v1/rides/:id/members/:n` with `block` is the only way to block, because a phone never learns the account behind a rider. The target is somebody who was accepted into the ride at some time, also one who has left or was removed. A leader can block a waiting guest too. Anything else is 409 `WRONG_MEMBER_STATE`. Beyond 200 accounts it is 409 `BLOCK_LIMIT`. Blocking the same account again only replaces the `id`.

`GET /v1/blocks` lists the caller's blocks, newest first. The phone keeps the names, under the `id` it made, because the server has none:

```json
{ "blocks": [{ "id": "<16 bytes>", "atMs": 1798417849342 }] }
```

`DELETE /v1/blocks/:id` takes one back. An unknown `id` gets 204 as well.

Blocks belong to accounts, not to people. Somebody who makes a new account is not recognized, and the leader still decides whom to let in.

The notes are in the [`SubjectQuota`](../backend/worker/src/subject-quota.ts) objects of **both** accounts, as account hashes. The room asks only for the one of the account that wants to come in. The own list is written first and taken back last, so when the second object fails, the block shows in the list and the rider can try again. Both notes go when either account is deleted, or after 365 days without a request from it.

## The live connection

`GET /v1/rides/:id/live` with a WebSocket upgrade, for riders in the ride and for waiting guests. Without `Upgrade: websocket` it answers 426 `UPGRADE_REQUIRED`. Errors before the upgrade are ordinary HTTP answers, for example 404 when the ride is gone and 403 `RIDE_REMOVED`, so a phone that was offline learns it there.

**The phone sends** the text `ping` at least every 5 minutes, and gets the text `pong`. This is how the server knows that a leader is still there: a socket can look open long after a phone lost its signal, and WebSocket pings are not visible to the server code. A leader who has sent nothing for 15 minutes counts as not connected, and the time runs from the last sign of life, also when the dead connection closes later. A connection that closes earlier counts until it closes. In a ride with live positions the phone also sends [position records](#position-records), and each one is a sign of life like a `ping`. Any other message, text or binary, closes the connection with 1003.

**The server sends** JSON texts with a `type`, and the position records of the other riders as binary messages. Ignore unknown types and unknown fields.

### `hello`

Always the first event. It can come again on the same connection, when a guest is accepted and when a rider becomes leader, and then replaces everything the phone knew. For a waiting guest it is only this, and nothing else follows until the answer:

```json
{ "type": "hello", "serverTimeMs": 1798417849360, "you": { "number": 3, "role": "rider", "state": "pending" } }
```

For a rider in the ride:

```json
{
  "type": "hello",
  "serverTimeMs": 1798417849361,
  "you": { "number": 2, "role": "rider", "state": "joined" },
  "ride": { "state": "riding", "livePositions": false, "key": 1, "routeVersion": 1, "startedAtMs": 1798417849000, "expiresAtMs": 1798461049000, "leaderAwaySinceMs": null },
  "members": [
    { "number": 0, "role": "leader", "state": "started", "joinedAtMs": 1798417000000 },
    { "number": 1, "role": "rider", "state": "removed", "joinedAtMs": 1798417100000 },
    { "number": 2, "role": "rider", "state": "joined", "joinedAtMs": 1798417200000 }
  ],
  "keys": [{ "key": 0, "box": "..." }, { "key": 1, "box": "..." }],
  "items": [
    { "kind": "roster", "key": 1, "data": "..." },
    { "kind": "checkin", "member": 0, "key": 1, "data": "..." }
  ]
}
```

- `members` has everyone who was ever accepted, also those who left or were removed. The leader also gets waiting requests: `{ "number": 3, "role": "rider", "state": "pending", "joinedAtMs": null, "askedAtMs": 1798417849358, "request": "..." }`. A phone that stops leading forgets them.
- `joinedAtMs` gives the order in which riders inherit the lead when there is no sweep.
- `keys` has this member's own boxes, oldest first. A rider who joined later has only those from their first key on. The creator has no box for key 0, which their phone made.
- `routeVersion` is 0 until there is a route. A higher number than the stored one means: get the route.
- `items` leaves out check-ins from before this member's first key, which they could not open. Such a rider sees a check-in once its owner sends it again.
- `positions` is there only in a ride with live positions. It has the newest [record](#position-records) of every other rider in the ride, in base64url, for example `"positions": ["AQED..."]`. It leaves out records from before this member's first key.
- `leaderAwaySinceMs` is `null` while the leader counts as connected. Offer to take over 15 minutes after it, once the ride has started. **`null` can be out of date:** the room has no timers, so a leader who just goes silent causes no event until some request makes the room notice; then every connected rider gets `state`. So let a stopped rider try to take over at any time during the ride, and if it is too early, show the time from the 409 `LEADER_PRESENT`. If that is `null` too, the server heard from the leader less than 15 minutes ago, so say that the leader is still connected.

### Other events

| Event | When |
|---|---|
| `{ "type": "member", "member": { ... } }` | A member is new or changed, in the form shown above. Requests and what becomes of them go to the leader only. |
| `{ "type": "key", "key": 1, "box": "..." }` | The key changed; the box is this member's own. The new `items` follow. Send your own check-in again with the new key. |
| `{ "type": "item", "kind": "regroup", "key": 1, "data": "..." }` | An item is new or changed, with `member` for a check-in. The sender gets it too. |
| `{ "type": "route", "version": 2 }` | The leader uploaded another route |
| `{ "type": "state", "ride": { ... } }` | The ride started, or the leader connected, disconnected or changed, or the room noticed that the leader has gone silent or is back. `ride` has the form shown above. |

### Position records

Binary messages of 79 bytes, in both directions, with the same bytes. [group-rides-encryption.md](group-rides-encryption.md#position-records) gives the format. The server reads only the header: format version, key number, member number and time. It cannot check who wrote a record, so every phone checks the tag.

A record goes to everyone else in the ride at once. The sender does not get it back. The server closes the connection with 1003 when the ride has no live positions, or the message has another length, another version or another member's number.

It also does that when a phone floods the ride. The limit is one record every 3 seconds, and 40 at once, counting dropped ones too. Below it nothing is dropped for being too fast: a phone that writes a record every 10 seconds into a dead connection has up to about 10 waiting before it [notices](#the-live-connection), and the newest of them is the one that counts.

It drops a record **without an answer** when:

- the sender is `joined`, so has not reported `started` yet. After `arrived` records still count, because the last one says so.
- it is not newer than the last one of this member, by the time in the header
- its time is more than 60 seconds ahead of the server's
- its key number is lower than in the last one of this member, or higher than the ride's. An older key than the ride's is fine until then, because a phone may not have opened the new box yet.

The server keeps only the newest record of each member, until the rider leaves or is removed, or the ride ends.

### Close codes

A close code counts only for the phone's current connection. When a phone reconnects before the server has noticed that its old connection is dead, the old one gets 4003, although no other phone is involved. Ignore whatever arrives on a connection that the phone has already replaced.

| Code | Meaning | The phone |
|---|---|---|
| 1000 | The rider left, or cancelled | Is done |
| 1003 | It sent a message the server does not accept | Has a bug or is newer than the server |
| 4001 | Removed | Deletes the ride |
| 4002 | Ended or expired. For a waiting guest also: the invite was replaced. Same meaning as the 404. | Deletes the ride |
| 4003 | The same account opened the ride on another phone | Does not reconnect by itself |
| 4004 | Declined | Deletes the request |
| Any other, or none | Connection lost, for example when the server is updated | Reconnects as in the plan |

Act on the close message when it arrives (`onClosing` in OkHttp) and close from the phone's side too. The TCP connection can stay open for some seconds longer.

## When a ride ends

7 days after creation in the lobby, 12 hours after the start, when the leader ends it, or as soon as nobody in the ride is anything but `arrived`. The last case includes a ride that everyone has left. The server closes all connections with 4002 and deletes the ride with everything in it, so nothing is left that would tell an ended ride from one that never existed.

## What the server keeps

Until the ride ends: the account hash, number, role, state and times of each member, the hash of the join token, and the encrypted preview, requests, key boxes, items, route and newest position record of each member. Nothing about a ride is written anywhere else, except two counters per account (requests this minute, new rides today). [Blocks](#blocking) stay after the ride, with the two account hashes and the time, but not the ride. Logs show the path as `/v1/rides/:id/...` and never the ride ID, a token, a member number or a body. As for every request, they hold the first 8 characters of the account hash.

## How the room works

- All commands read, check and write in one synchronous step, so two requests cannot get between each other.
- The newest position record of a member is kept with the connection, which survives hibernation, and goes into storage when the connection ends or another phone takes over. A server update that drops all connections without notice loses it, and the phone's next record replaces it.
- The room has no timers. Connections use WebSocket hibernation, `ping` is answered without waking the room, and one alarm covers the next expiry.
- When a server update drops all connections without notice, the leader counts as away from the moment the room notices, not from their last connection.
- Requests from the Worker to the room carry only the account hash, never the caller's headers.
