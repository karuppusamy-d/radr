# Group rides: the phone's connection

This page is for whoever changes the screens of a group ride. It says what the phone does by itself, what a screen can call and observe, and what each failure means. It covers the first half of pull request 4 of [the plan](group-rides-plan.md#pull-requests-in-order). The screens are described in [group-rides-screens.md](group-rides-screens.md). [group-rides-server.md](group-rides-server.md) is the contract with the server, [group-rides-encryption.md](group-rides-encryption.md) describes the keys and what is stored, and [group-rides-route.md](group-rides-route.md) the shared route.

Everything goes through one object, `AppContainer.groupRides`, a [`GroupRideRepository`](../app/src/main/java/net/techbuz/ridehud/data/group/GroupRideRepository.kt). It owns the one ride a phone can be in, stores every change, talks to the server and publishes one `StateFlow`, and `isSignedIn` beside it for a screen that sent the rider to sign in.

## The switches

| Switch | Off by default | What the phone does while it is off |
|---|---|---|
| `RIDEHUD_GROUP_RIDES_ENABLED=true` in `local.properties`, or `-PRIDEHUD_GROUP_RIDES_ENABLED=true`, at build time | Yes | The state is `NotAvailable` and nothing is stored or sent. The FOSS build is always like this, because it has no proxy session. Screens hide the feature. |
| `RIDEHUD_GROUP_POSITIONS_ENABLED=true`, given in the same two ways. It counts only together with the switch above. | Yes | This phone neither asks for live positions nor agrees to them: a ride it creates has none, and it joins a ride that has them without agreeing. Its pages and texts are those of a group ride without positions. It does not change a ride that is already stored with the agreement. See [group-rides-positions.md](group-rides-positions.md#consent). |
| `RIDES_ENABLED` on the server | Yes | Every request fails with `SwitchedOff`. A running ride is kept and the phone asks again every 10 minutes. |

Leading needs `ProFeature.GROUP_RIDE_LEADING`, which the subscription has and Lifetime Offline does not. Joining needs only an account. The server checks both again.

## States

`state` is one of these:

| State | Meaning |
|---|---|
| `Loading` | For a moment after the app has started |
| `NotAvailable` | This build has no group rides |
| `StorageBusy` | There is a ride, but its storage cannot be opened just now. The phone tries again by itself and neither replaces nor deletes it. If it stays like this, offer `giveUpStoredRide()`. |
| `None(ending, refusal)` | No ride. `ending` says why the last one is gone, until `dismissEnding()` or the next ride. It is not kept over a restart of the app. |
| `Asked` | The rider has asked to join and waits for the leader. `isSent` is false until the server has confirmed the request. |
| `InRide` | The ride, for the leader from the moment they create it |

In `InRide`:

- `rideId` is the ID that the server knows the ride by. Only a report shows it.
- `isCreated` is false until the server has confirmed a new ride. There is no invite link before that. A screen goes on when it turns true and does not wait for `create` to return, because the route may still be on its way, for up to two minutes on a weak signal.
- `riders` has everyone who was ever accepted. Those with the state `LEFT` or `REMOVED` stay in the list, and a removed rider has no name. `guests` are the requests that wait, and only the leader has any.
- `takeOverAtMs` and `endsAtMs` are times of this phone's own clock, also when that clock is wrong. `takeOverAtMs` is null while the leader is connected. It is only the time: the screen also has to know that the rider has stopped.
- `route` is `None`, `Loading`, `Ready`, `NeedsUpdate` (a newer app packed it) or `Damaged`. The leader sees the same decoded package as everyone else.
- `regroup` is null until the group is riding and while this phone cannot read the route. Then it has the regroup stops that are not done (`stops`; the group waits at the first one, `active`), who has checked in there and when (`checkedIn`), the last stop that is done because everyone checked in (`everyoneAt`), and whether the change or the check-in of this phone still waits to be sent. A time is null when it cannot be true. The rules are in [group-rides-regroup.md](group-rides-regroup.md).
- `isSending` is true while something the rider did has not reached the server. The phone sends it by itself; `retry()` does so at once.
- `refusal` says why the server did not take something that was sent later, when nobody was waiting for the answer any more, for example an `accept` for a ride that is full by now. It goes with `dismissEnding()` or the next command, but a command only clears a refusal that was there when it was called. It is not kept over a restart of the app.
- `isKeyMissing` is true when this phone has not received the newest ride key. For a moment that is normal after a removal. If it stays, the names may be old and this phone cannot lead; another rider has to.
- `link` is the live connection:

| Link | Meaning |
|---|---|
| `IDLE` | Neither the app is visible nor are directions running, so there is no connection |
| `CONNECTING`, `ONLINE` | As they say |
| `WAITING` | No signal or trouble on the server. The phone tries again by itself. |
| `SIGN_IN_AGAIN` | The sign-in has expired. The ride is kept and goes on after a new sign-in with the same account. |
| `OTHER_PHONE` | The same account opened the ride on another phone. This one keeps the ride but stays quiet, or the two would push each other out for ever. It connects again when the app is opened again or with `connectAgain()`. |
| `SWITCHED_OFF` | Group rides are turned off on the server |

### Why a ride ended

Every ending deletes the keys, names, route and invite from the phone as soon as the phone knows of it. The end after 12 hours needs neither a connection nor a visible app, see [the limits](#known-limits). Only the reason stays, and only in memory.

| `ending` | Meaning |
|---|---|
| `LEFT` | The rider left or cancelled |
| `ENDED` | The leader ended it, or everyone has arrived |
| `REMOVED`, `DECLINED` | By the leader |
| `EXPIRED` | 12 hours after the start, or when an unstarted ride became too old |
| `INVITE_GONE` | For a waiting guest: the ride has ended or the leader made a new link. The server does not say which. |
| `OTHER_PHONE` | The account gave up this place on another phone |
| `SIGNED_OUT` | The account signed out or changed |
| `REFUSED` | The server did not create the ride or take the request. `refusal` has the failure. |
| `LOST` | What was stored could not be read any more, also not on a second look |

## Functions

All of them can be called from any thread, and everything that changes something goes on when the screen that called it is closed. Commands wait for each other. Most answer `RideResult.Done` or `RideResult.Failed(why)`. `Done` means that the server has done it. The state follows with the live connection, so after `start`, `decline`, `setSweep` or `handOver` it can still show the old ride for a moment.

| Function | Notes |
|---|---|
| `preview(link)` | Opens an invite and answers an `Invitation` with the preview, the free places, whether the ride has started and whether it has live positions. Changes nothing. |
| `join(invitation, name, otherPlace, agreesToPositions)` | Asks the leader. After `OnOtherPhone`, ask the rider, and then call it again with the `number` of that answer as `otherPlace`: this gives up the place of the other phone. While the request is not confirmed, the same call sends it again with the name of the first time, and `agreesToPositions` then stays true only when both calls had it; afterwards the answer is `InThisRide`. |
| `plan(trip, meetingPoint)` | Plans the shared route on this phone and sends nothing. Answers `Ready` (its ride says with `usesBasicRouter` when the basic planner found the route), `TooLong` or `NotPlanned` with [the planner's answer](group-rides-route.md#planning). Show the route and its meeting point before going on. |
| `create(planned, rideName, name, agreesToPositions)` | Creates the ride and uploads the route. Without an answer the state is already `InRide` with `isCreated = false`, the phone goes on trying, `retry()` tries at once and `leave()` gives up. A second `create` is `InAnotherRide`. |
| `accept(number)`, `decline(number)` | For a guest |
| `remove(number)` | Also for a rider who has left but could still read the ride. Changes the ride key. |
| `block(number)` | For every rider. Keeps this account and the one behind `number` out of the same rides from now on. When the leader does it, `remove` or `decline` follows, also when the page is closed by then. `Done` has the numbers of the rider in this ride, and in `notParted` why a leader still has them in it. Needs a connection and is never stored, only the name is. |
| `blocks()`, `unblock(id)` | The [blocks](group-rides-server.md#blocking) of the account, newest first, and taking one back. They need an account and no ride. |
| `setSweep(number, isSweep)` | The ride has one sweep, so the one before becomes a rider |
| `handOver(number)`, `takeOver()` | Taking over works in a started ride when the leader has been away for 15 minutes |
| `makeNewLink()` | The old link stops working and waiting requests are cancelled |
| `start()` | Starts the ride for the group and marks nobody, also not the leader |
| `reportStarted()`, `reportArrived()` | For this rider alone. They answer nothing and never fail: the phone stores them and sends them when it can. When the last rider has arrived, the ride ends. |
| `setRegroupStop(stop)`, `clearRegroupStop(stop)` | For the leader of a started ride. Stored first and sent when there is a signal, so `Done` means that the phone has stored it; `regroup.isChangeWaiting` says whether it is sent. A newer change replaces one that still waits. A stop that is not on the line, or right at its start, answers `Failed` and nothing is stored. Clearing does nothing when the group no longer waits at `stop`. |
| `checkIn(stop)` | "I am here", for every rider and stored in the same way. Does nothing when the group no longer waits at `stop`. |
| `leave()` | Leaves the ride or cancels a request, at once and without a signal |
| `endForEveryone()` | For the leader. Needs a connection. |
| `retry()` | Sends at once what waits. Answers the first refusal, or why it still cannot be sent. If the phone is just sending by itself, it waits for that and answers a refusal that comes from it. |
| `connectAgain()`, `dismissEnding()`, `giveUpStoredRide()` | See above |

Names are cleaned before they are sealed: control and direction characters go, spaces are joined, and the rest is cut to the allowed length. `NameNotAllowed` means that nothing visible is left.

## Failures

| Failure | Meaning for the rider |
|---|---|
| `NoSignal` | No answer. The server may still have done it. |
| `SignInAgain` | Sign in again |
| `NotVerified` | The phone is online, but the app or the account could not be verified. Try later. |
| `SwitchedOff`, `NotAvailable` | See [the switches](#the-switches) |
| `TooManyRequests(waitMs)` | The phone sends nothing before that time is over |
| `Failed(mayRepeat)` | Everything without words of its own. With `mayRepeat` the server had trouble, otherwise it refused for good. |
| `SubscriptionRequired`, `BillingUnavailable`, `TooManyNewRides(waitMs)` | Only from `create`. During `BillingUnavailable` the new ride stays and is tried again. |
| `NotAnInvite`, `InviteNeedsUpdate` | The link is damaged or from somewhere else; RideHud needs an update to read it |
| `Gone` | The ride has ended, or its link was replaced |
| `Removed`, `Declined` | The leader does not want this account in the ride. After `Declined` a new link works, after `Removed` nothing does. |
| `OnOtherPhone(number, state)` | The account is in this ride on another phone, or its request waits there |
| `HasBlocked` | From `preview` and `join`: somebody this account has blocked is in the ride |
| `RiderBlocked` | From `accept`: the guest and one of the riders are kept apart. The guest can only be declined. |
| `BlockLimit` | From `block`: the account has blocked 200 others |
| `RideFull`, `RequestsFull`, `JoinLimit` | 20 riders; 20 requests wait; the account or the ride has used up its requests |
| `InAnotherRide`, `InThisRide`, `NoRide` | About this phone. A phone is in one ride at a time. |
| `NotLeader`, `NotAccepted`, `NotStarted`, `HandOverFirst` | As they say. The leader has to hand over before they can be removed. |
| `LeaderPresent(takeOverAtMs)` | Too early to take over. Null means that the leader is connected; otherwise it is a time of this phone's clock. |
| `SweepPresent` | The sweep is connected and may take over first |
| `WrongMemberState(state)` | The rider or guest has left, was removed or was accepted in the meantime. Null means that there is no such member. |
| `OutOfDate` | This phone had missed something. It fetches it now, and the rider can try again. If `accept` always says this, a rider in the ride has no name in the list: remove them and invite them again. |
| `NotStored(why)` | Only from `accept`, `remove` and `makeNewLink`: an earlier one of them still waits, and `why` says for what. This one was not kept, so the leader has to do it again later. |
| `KeyMissing` | This phone lacks a key, so it cannot do what a leader does |
| `UnreadableRequest` | The guest's request does not open. They can only be declined. |
| `NameNotAllowed` | See above |
| `StorageFailed`, `StorageBusy` | The phone could not store the ride, so nothing was sent; or it cannot read the stored one just now |

`isOpen` is true for the failures after which the same command may still work, or already has.

- After an open failure of `accept`, `remove` or `makeNewLink` the command is stored. The phone repeats it by itself with the same bytes, also after a restart, and calling the function again repeats it too. If the phone is just sending it by itself, the call waits and answers what became of it, so a second tap on `makeNewLink` makes no second link. Only one of them can wait at a time, because the bytes of the next one build on it; that is what `NotStored` says.
- For `create` and `join` the state tells: once it is `InRide` or `Asked`, the ride or request is stored and repeated in the same way. While it is `None`, nothing was stored. `SwitchedOff` always ends in `None`, or the ride would appear by itself on the day the server is turned on. If an earlier try may have reached the server, the phone tells it to take the ride or request back.
- `decline`, `block`, `unblock`, `setSweep`, `handOver`, `takeOver`, `start` and `endForEveryone` are never stored. The rider tries again.

## What the phone does by itself

- **Connection.** It is open while the app is visible or directions are running, and only when there is a ride. After a loss the phone waits 1, 2, 4 and up to 60 seconds, each up to a quarter shorter by chance, and tries at once when Android reports a network. It sends a "ping" about every four and a half minutes and gives up a connection that has not answered for 30 seconds. In a ride whose riders send [positions](group-rides-positions.md) it asks after 20 seconds without a message, and when the network changes, at the latest 30 seconds after its last "ping". While the app is hidden and there is no network, it does not try at all, and it does not ask a server that is switched off.
- **What the server says is checked.** A hello that contradicts itself or goes back to an older key is not used, and the phone connects again. A roster counts only when it names this phone with its own public key. Once a ride has started, its start does not change any more. A new leader or sweep takes the role from the one before. Everything that does not fit is ignored.
- **Keys.** After a removal every phone, the leader's too, takes the new key from its own box. A phone that missed several changes opens them in order. A new leader takes the invite link and the roster from the shared items.
- **Check-ins after a key change.** The phone encrypts its own check-in again with every new key and sends it, or riders who come later could not open it. A regroup stop or check-in that the server refuses because of an old key waits up to 5 seconds for the new one.
- **A stop that is done stays done.** Before the leader's phone lets a rider in, it writes down up to where the regroup stops are done, because the new rider has not checked in there.
- **Time.** Rides end by the server's time, counted on with the clock that runs since the phone was switched on. A wrong date does not matter unless the phone is also restarted without a signal. The phone looks at the clock while the app is hidden too.
- **Leaving and arriving without a signal.** The ride is forgotten at once. What the server still has to hear is kept in `errands.json` and sent when there is a signal and the same account is signed in, also after a restart and also when the phone is in another ride by then. It names the place that this phone had, so a late "left" or "arrived" does not touch a new place of the same account on another phone ([why](group-rides-server.md#which-place-a-late-request-means)). It is sent only while the app's process runs.
- **Names of blocked riders.** The server has only the ID of a block, so the phone keeps the name for it in `blocked.json`, next to the ride and out of every backup. The file stays when a ride ends. The name is written before the server is asked, because a lost answer can still mean that it was done, and `blocks()` deletes the names of this account that the server has no block for. Deleting the account deletes the file (`forgetBlockedNames`).
- **Signing out** leaves the ride first and waits at most 3 seconds for the server. A ride of another account is never shown or continued. The app cannot delete an account yet; when it can, it has to call `leaveBeforeSignOut()` first.

## Known limits

- When an old phone gets a signal again after the same account has taken its place over on another phone, it closes the connection of the new phone once. The new phone then says that the ride is open on another phone until the rider taps to connect again.
- The other riders see somebody who left without a signal in the ride until that phone has a signal and the app runs again.
- A phone on which the app is closed keeps the keys, names and route of a ride that is over until the app is started again. They are then deleted before anything is shown.
- A dishonest server can keep a ride in the lobby for longer than a week, or make all rides longer with a wrong clock. It cannot move a start that the phone knows.
- If the leader's connection opens in the very moment in which a guest is accepted, the phone can hold the list from before for a moment. A second guest accepted right then is stored in a list without the first one. The next `accept` notices it (`OutOfDate`).

## Tests

[`GroupRideRepositoryTest`](../app/src/test/java/net/techbuz/ridehud/data/group/GroupRideRepositoryTest.kt) runs several phones against [`FakeRideServer`](../app/src/test/java/net/techbuz/ridehud/data/group/FakeRideServer.kt), which follows the contract, without real time. [`RegroupTest`](../app/src/test/java/net/techbuz/ridehud/data/group/RegroupTest.kt) does the same for regroup stops and check-ins. [`RideServerClientTest`](../app/src/test/java/net/techbuz/ridehud/data/group/RideServerClientTest.kt) covers requests, errors and the live connection over real sockets. When the contract changes, the fake server has to change with it.
