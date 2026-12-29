# Group rides: live positions

This page is for whoever shows where the riders of a group ride are. It says who sends a position and when, what the phone keeps, and what a screen can observe and may claim. It covers pull requests 7 and 8 of [the plan](group-rides-plan.md#pull-requests-in-order). The bytes of a record are in [group-rides-encryption.md](group-rides-encryption.md#position-records), and what the server does with it in [group-rides-server.md](group-rides-server.md#position-records).

## Consent

A phone sends its position only when both of these are true:

- **The ride has live positions.** The leader's phone asks the server for them in `create`, only when the leader agreed, and the server never changes it afterwards.
- **This rider agreed to live positions for this ride.** `create` and `join` take that as `agreesToPositions`, and it is stored with the ride. It is `false` for every ride that an earlier version stored.

**What is shown is what is agreed.** The page for creating and the page for joining both have the text about positions and the box for being 18 or older. There is no second choice, because joining is the agreement: a rider who does not want to share does not join. Which text a page shows is one value, `showsPositions` in `CreateDraft` and in `JoinStep.Ready`, and `GroupRideViewModel` passes the same value on as `agreesToPositions`.

| `RIDEHUD_GROUP_POSITIONS_ENABLED` | The ride | The page shows | `agreesToPositions` |
|---|---|---|---|
| On | A new one | The text about positions | `true`, and the ride has live positions |
| On | Joined, with live positions | The text about positions | `true` |
| On | Joined, without them | The text without positions | `false` |
| Off | Any | The text without positions | `false`, and a new ride has no live positions |

**The lower one counts.** A request that still waits goes out again as it was stored when the rider asks once more. Then the agreement stays only when both pages had the text about positions, so nobody shares under a text they did not see.

A rider who has not agreed, in a ride that has live positions, sends nothing and also gets nothing: the phone throws the records of the others away.

## Where positions are

Only in memory, in [`LivePositions`](../app/src/main/java/net/techbuz/ridehud/data/group/LivePositions.kt), which `GroupRideRepository.positions` holds. They are not in the stored ride, a log, a saved state or a `toString`. A position goes when its rider leaves or is removed, and all go when the ride ends, this rider leaves, or the app's process ends.

`LivePositions` checks every record again, because a server could be dishonest: it must open with a key of this ride, be newer than the last one of that rider, not be from the future, not be under an older key, and come from another rider who is in the ride.

## The connection

- Records come and go as binary messages, and the hello has the newest of each rider. One that does not open is skipped, and the connection stays.
- **Nothing is kept to be sent later.** `RecordLine.send` writes at once or answers false. It answers false without a network, and from a "ping" until anything is heard. The next record is made when it can be sent. What was written before the "ping" is out of the app's hands, see [Known limits](#known-limits).
- A dead connection is noticed after at most 2 minutes, before the 3 minutes after which a rider counts as lost.

## Sending

[`GroupPositionSender`](../app/src/main/java/net/techbuz/ridehud/navigation/GroupPositionSender.kt) runs in `NavigationService` while the directions of the group ride run. It listens to the positions that the directions already get and asks Android for none itself, so sharing adds radio use but no location requests.

| The rider | What goes out |
|---|---|
| Has not tapped Start riding | Nothing |
| Rides | The newest position every 10 seconds |
| Stands: at most 2 km/h and within 25 m of one place for 5 seconds | The same every 30 seconds, marked as standing |
| Has had no position better than 50 m for 10 seconds | The last good one every 30 seconds, marked "no GPS" and with its age. Nothing if there never was one. |
| Stops, sets off, or loses or finds GPS | One after 10 seconds at the latest |
| Is back on the connection | The newest one at once, and only that one |
| Arrives | One last record with the arrived flag, then nothing |
| Leaves, ends the ride, or no longer allows precise location | Nothing from that moment |

- **Along and on or off the route** come from the `GroupProgress` that [`GroupWay`](group-rides-regroup.md) already runs, never from the route of the directions, which may be a way back to the line.
- **Leaving stops the sending first**, before anything is stored or told to the server, so it also works without a signal.
- **Precise location is checked before each record.** An approximate location counts as none.
- **The time in a record is the server's**, worked out from the time since the phone was switched on. A wrong or changed clock on the phone makes no difference.
- After Android kills the app, nothing goes out until the rider opens it and taps Resume.

## Freshness, gaps and order

The rules are pure functions in [`domain/group/`](../app/src/main/java/net/techbuz/ridehud/domain/group). All numbers are in [`GroupRideRules`](../app/src/main/java/net/techbuz/ridehud/domain/group/GroupRideRules.kt), and [`GroupSight`](../app/src/main/java/net/techbuz/ridehud/domain/group/GroupSight.kt) uses them.

**Freshness** says how long ago a phone was last heard: live up to 45 seconds, no update up to 3 minutes, lost contact after that. Both limits still belong to the younger state. A rider without GPS under a roof is live, because their phone is heard. While this phone has no connection nobody is reported as lost, only as "no update": the silence is its own.

**Gaps.** Two riders who both move are compared at the older of their two times, with places in between worked out from the last minute of each. A rider who stands is still there now, and a position older than 45 seconds is only a last known place, so both are compared with where the reader is now.

| Gap | When |
|---|---|
| `Along(meters)` | Both are on the shared line. Above 0 the other rider is ahead. |
| `Straight(meters)` | One of them is off the line, or has another version of the route |
| `None(NOT_STARTED)`, `None(ARRIVED)` | Before Start riding, and after the end |
| `None(NO_POSITION)` | Nothing was heard from this rider since this phone's app has started, for example because they did not agree to live positions |
| `None(NO_GPS)` | Their phone is heard, but has no good position |
| `None(NO_OWN_POSITION)` | This phone has no directions on the shared route, or its last good position is older than 45 seconds |

Distances are rounded to 50 m below 1 km and to 100 m above.

**Order** has everybody who is on the line, the reader too, and fits the gaps. A rider who is off the line or has no GPS is not in it.

**Together** means live, on the line, with GPS, and at most 500 m behind the next one ahead. It counts riders who have started and not arrived. `isAllTogether` is also false while somebody in the ride has not started.

## The state for a screen

| Observe | What it has |
|---|---|
| `groupRides.positions.live` | `GroupLive?`: for each other rider the freshness, when their phone was last heard, the last place and its age, whether it is on the route, and the gap; then the order, how many are together, and `staleMinutes` |
| `groupRides.positions.sharing` | `RideSharing?`: null while this phone shares nothing, otherwise with how many riders, whether there is a connection, and whether a record has gone out on it |

Both are apart from `GroupRideRepository.state`, which does not change with a position. `live` looks at the clock once a second, only while a screen collects it, and publishes only what is different. It is null in a ride without live positions and for a rider who has not agreed to them. Join it with `state` by the rider's number to get names and roles.

**Without precise location a rider sees nobody.** Sharing goes both ways. `GroupRideViewModel.seen` joins the two for the pages and is empty while the phone may not use the precise location, also when the permission is withdrawn while a page is open.

What a screen must not claim:

- **Never why.** "No update for 2 min", not "no signal" or "has stopped". The phone knows only that it has not heard anything.
- **`staleMinutes` before everything else.** While it is not null this phone has no connection and all it shows is that old.
- **The rider behind is never told that they are behind.** A gap above 0 may be shown in a list that the rider opens. It is never a message.

## The rider list and the details

The group page lists the riders in the order along the line, this rider among them. After them come those who are off the line or have no position, those who have not started, and those who have arrived. [`RiderPlaces`](../app/src/main/java/net/techbuz/ridehud/ui/group/RiderPlaces.kt) has the texts.

| What the phone knows | The row says |
|---|---|
| Both on the line | "300 m ahead", "1.4 km behind", or "Next to you" when the rounded gap is 0 |
| The other rider is off the line | "Off the route, 1.2 km away" |
| This rider is off the line, or one of them has another version of the route | "1.2 km away in a straight line" |
| No update | "No update for 2 min" |
| Lost contact | "Last heard at 09:40" |
| No GPS, no position yet, no position of this phone, not started, arrived | One text for each |
| This rider | "Sharing location with 5 riders" and the other two texts of the notification, or "You are not sharing your location" |

- **An old gap is not in the list.** It is about the last known place, so it stands only in the details, next to the time of that place.
- **The details** open with a tap on a rider, for everyone in the ride. They have the same text, when the phone was last heard, the last known place with its time, and Show on the map. For the leader the actions follow below.
- **The look on the map** shows that rider and this one. It goes to where the rider was when it was opened and does not follow, so it does not move away under a finger. The facts below it go on.
- **Nothing jumps under a finger.** While the page or the details are touched, and for 1.5 seconds after, they show what they showed. After 10 seconds of touching they go on anyway, because old positions must not look new.
- **The lock** of the group pages hides the list, the details and the look on the map as it hides everything else.

**Without precise location** the page says that this rider shares nothing and sees nobody, with a button to the permission. The route, regroup stops and the check-in go on.

**This differs from the plan.** Its section "Permissions" says that withdrawing the permission counts as leaving. The rider stays in the group instead: the sending stops with the next record, and the others see the time of the last one. A rider who changes a setting of the phone has not said that they want to leave, a leader would lose the ride by it, and phase 1 already keeps such a rider in the group.

## The pins on the map

The map shows the others while the directions of the group ride run, and on the page behind Show on the map. [`RiderPins`](../app/src/main/java/net/techbuz/ridehud/map/RiderPins.kt) draws them, and `pins` in `RiderPlaces` decides who has one.

| What the phone knows | The pin |
|---|---|
| Live, on the line or off it | A filled disc |
| Live, without GPS for a minute or more | A filled disc at the last known place, with the age of the place |
| No update, 45 seconds to 3 minutes | A dashed outline at the last known place, with its age |
| Lost contact, over 3 minutes | The same with the time instead of the age |
| Not started, arrived, left, or no position yet | None |
| This phone has no precise location, or the ride no live positions | None |

- **An initial, never a name.** Riders who share an initial have a number after it, "R1" and "R2", in the order in which they joined. The list shows the same marks. A rider without a readable name has the number that the list gives them.
- **Beside the place.** A dot and a short line show the place, and the disc begins where this rider's own arrow would end. The pins are below this rider, the stops and the destination, and the route is drawn once more above them, so none of these is ever covered. Riders who stand together do cover each other, and then the list tells them apart.
- **Colours** come from the map theme, and the initial is black or white, whichever has more contrast. The images are drawn on the phone, because a rider's own basemap may bring no font.
- **A rider who moves changes one source of the map.** `ShowRiderPins` reads the positions in a flow, so no page is composed again. When the style of the map changes, the images and places go into the new one.
- **They cannot be tapped**, and TalkBack does not read them, because the list says the same.
- **The dim view and the locked view have no pins.**

## The notification while sharing

| Header of the notification | When |
|---|---|
| "Sharing location with 5 riders" | A position has gone out on this connection |
| "Location sharing is on" | Connected, but nothing has gone out yet, or nobody else is in the ride |
| "Location sharing is on, no connection" | Without a connection. The phone goes on by itself when it is back. |

- One of them stands there from the first moment in which this phone may send until it no longer does. The notification never looks as if sharing had stopped while it goes on.
- **Leave group** is there the whole time. One tap leaves at any speed and without a signal, and the directions go on. It does not ask again, because leaving must be easier than staying.
- Opened, it begins with the whole sentence, because the header cuts long ones. Then come the road, "Ending the ride also leaves the group." and what is left of the trip. The bar of the trip is left out while sharing: Android 16 gives a Live Update 218 dp, which is not enough for both. `SharingNotificationFitTest` checks the heights in 10 languages.
- It names no rider, place or gap, because anyone can read it on a locked phone.
- The service type stays `location`, with the permissions it had. Sharing needs no other one: the service runs for the directions, which the rider starts on the screen.

A rider who shares nothing has the same notification, location requests and directions as before. `NavigationServiceTest` compares them.

## The line while riding

[`GroupLine`](group-rides-regroup.md#the-line-while-riding) uses the state for two texts only: how old everything is without a connection, and "All 6 together". It does not tell a rider ahead or behind anything about a gap.

## Known limits

- **The watch does not say that End ride also leaves the group.** It would need a new field in the protocol between phone and watch.
- **A rider can swipe the notification away** on Android 14 and later. It comes back with the next turn, and when sharing starts. Without the permission for notifications there is none. The rider list says that sharing is on in both cases.
- **A dead connection is noticed after up to 2 minutes.** Until then the notification still says "Sharing location with 5 riders". Up to about 10 records can be written before the phone asks. Android may still deliver them when the signal returns, also after the rider has left. They are positions from before leaving, for the same group, and the server drops them once it knows that the rider is gone.
- **"All together" can come and go** when somebody rides about 500 m behind the next one, because the limit is one number.
- **Buttons are cut on narrow phones** in some languages, such as "Gruppe verlassen" at 360 dp. TalkBack reads them in full.
- **Without precise location this phone still receives the positions of the others**, if the rider agreed, and shows none of them.
- Nothing of this has run on a real phone or against the real server yet, only with made-up positions.
