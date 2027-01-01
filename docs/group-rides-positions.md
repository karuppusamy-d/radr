# Group rides: live positions

This page is for whoever shows where the riders of a group ride are. It says who sends a position and when, what the phone keeps, and what a screen can observe and may claim. It covers pull requests 7 and 8 of [the plan](group-rides-plan.md#pull-requests-in-order). The bytes of a record are in [group-rides-encryption.md](group-rides-encryption.md#position-records), and what the server does with it in [group-rides-server.md](group-rides-server.md#position-records).

## Consent

A phone sends its position only when both of these are true:

- **The ride has live positions.** The leader's phone asks the server for them in `create`, only when the leader agreed, and the server never changes it afterwards.
- **This rider agreed to live positions for this ride.** `create` and `join` take that as `agreesToPositions`, and it is stored with the ride. It is `false` for every ride that an earlier version stored.

**What is shown is what is agreed.** The page for creating and the page for joining both have the text about positions and the box for being 18 or older. Right above the button a line says that pressing it is the agreement to share the live position. There is no second choice: a rider who does not want to share does not join. The text also says that sharing ends shortly after arriving, once the rider has stopped, and not at the moment of arriving. Which text a page shows is one value, `showsPositions` in `CreateDraft` and in `JoinStep.Ready`, and `GroupRideViewModel` passes the same value on as `agreesToPositions`.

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
- A dead connection is noticed after at most 80 seconds, before the 3 minutes after which a rider counts as lost.

## Sending

[`GroupPositionSender`](../app/src/main/java/net/techbuz/ridehud/navigation/GroupPositionSender.kt) runs in `NavigationService` while the directions of the group ride run. It listens to the positions that the directions already get and asks Android for none itself, so sharing adds radio use but no location requests.

| The rider | What goes out |
|---|---|
| Has not tapped Start riding | Nothing |
| Rides | The newest position every 2 seconds, or every 5 or 10 when the rider chose that |
| Stands: at most 2 km/h and within 25 m of one place for 5 seconds | The same every 30 seconds, marked as standing |
| Has had no position better than 50 m for 10 seconds | The last good one every 30 seconds, marked "no GPS" and with its age. Nothing if there never was one. |
| Stops, sets off, or loses or finds GPS | One as soon as the phone knows, at most 2 seconds after the last one. It calls a rider standing after 5 seconds, and GPS lost after 10. |
| Is back on the connection | The newest one at once, and only that one |
| Arrives | The same as before for 30 seconds, and then until the rider has stopped (`ArrivalCountdown`). Then one last record with the arrived flag, and nothing more |
| Leaves, ends the ride, or no longer allows precise location | Nothing from that moment |

- **How often is the rider's choice**, [`PositionRate`](../app/src/main/java/net/techbuz/ridehud/data/settings/GroupRideSettings.kt), under **Settings > Navigation & Rider > Group ride**. It is read before every record, so it can be changed during a ride. It says how smoothly the others see this rider, and not how this rider sees them. There is no choice of 1 second, because the order of the records is in whole seconds.
- **A position goes out at the moment it comes.** The sender waits for the next place that `GroupWay` has found, and looks by itself only after 1.5 seconds without one. A fixed rhythm would send places that are up to a second old, which is 25 m at 90 km/h.
- **Along and on or off the route** come from the `GroupProgress` that [`GroupWay`](group-rides-regroup.md) already runs, never from the route of the directions, which may be a way back to the line.
- **Leaving stops the sending first**, before anything is stored or told to the server, so it also works without a signal.
- **Precise location is checked before each record.** An approximate location counts as none. When it is gone, the sharing ends within 2 seconds, and the notification no longer says that it is on.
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

Both are apart from `GroupRideRepository.state`, which does not change with a position. `live` looks when a position comes, at most four times a second, and at the clock once a second, only while a screen collects it, and publishes only what is different. It is null in a ride without live positions and for a rider who has not agreed to them. Join it with `state` by the rider's number to get names and roles.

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
- **The look on the map** shows that rider and this one, and only that rider when both are within 60 m. It goes to where the rider was when it was opened and does not follow, so it does not move away under a finger. The facts below it go on.
- **Nothing jumps under a finger.** While the page or the details are touched, and for 1.5 seconds after, the positions, gaps and order stay as they were. A rider who joins or leaves still changes the list. After 10 seconds of touching they go on anyway, because old positions must not look new.
- **The lock** of the group pages hides the list, the details and the look on the map as it hides everything else.

**Without precise location** the page says that this rider shares nothing and sees nobody, with a button to the permission. The route, regroup stops and the check-in go on.

**This differs from the plan.** Its section "Permissions" says that a phone whose permission was taken away leaves the group the next time RideHud starts. The rider stays in the group instead. Android normally ends the app at that moment, so the sending has stopped already, and the others see how old the last position is. A rider who changes a setting has not said that they want to leave, a leader would lose the lead by it, and phase 1 works without a position.

## The pins on the map

The map shows the others while the directions of the group ride run, also above the lock screen and in the dim view, and on the page behind Show on the map. [`RiderPins`](../app/src/main/java/net/techbuz/ridehud/map/RiderPins.kt) draws them, and `pins` in `RiderPlaces` decides who has one.

| What the phone knows | The pin |
|---|---|
| Live, on the line or off it | A filled disc, in the look that this rider chose |
| Live, without GPS for a minute or more | A filled disc at the last known place, with the age of the place |
| No update, 45 seconds to 3 minutes | A dashed outline at the last known place, with its age |
| Lost contact, over 3 minutes | The same with the time instead of the age |
| Not started, arrived, left, or no position yet | None |
| This phone has no precise location, or the ride no live positions | None |

- **An initial, never a name.** Riders who share an initial have a number after it, "R1" and "R2", in the order in which they joined. The list shows the same marks. A rider without a readable name has the number that the list gives them.
- **Five looks.** [`RiderLook`](../app/src/main/java/net/techbuz/ridehud/data/settings/GroupRideSettings.kt) is under **Settings > Navigation & Rider > Group ride** and behind "Riders on the map" on the page of the ride, each with a picture drawn by the same code as the map. It changes only this phone.

| Look | What it is |
|---|---|
| On the road, the default | A dark green disc with a light rim right on the place. Not from the theme, or it would vanish on a route of the same colour. |
| Pin | The disc beside the place, which leaves the road free |
| Direction | As On the road, with a tip where the rider is heading. Only for a live rider who moves, because a phone that stands does not know where it points. The initial stays upright, so the tip is a layer of its own, `RIDER_HEADINGS`. |
| Colors | As On the road, with one of 8 colours by the number of the rider. None is red or amber, which mean a warning. |
| Dot | Small and without an initial |

- **Pin stands beside the place.** A dot and a short line show the place, and the disc is up and to the right of it. There it clears the road ahead, a road that crosses, and this rider's own arrow at the same place. A road that runs up to the right goes under the disc. There the route is drawn once more above it, but faintly, so that both the route and the initial can be seen. The other looks sit on the road, so the route is not drawn over them.
- **Below this rider, the stops and the destination** in every look, so none of these is ever covered. Riders who stand together do cover each other, and then the list tells them apart.
- **Colours of Pin** come from the map theme, and the initial is black or white, whichever has more contrast. The images are drawn on the phone, because a rider's own basemap may bring no font.
- **A pin is where its rider should be by now.** [`PlaceAhead`](../app/src/main/java/net/techbuz/ridehud/data/group/PlaceAhead.kt) goes on from the last position with its speed, along the shared line or straight on away from it, and the pin takes a second to glide there. This is a guess, so only the pins use it. The list, the gaps and the last known place stay with what was heard.
- **A rider who moves changes one source of the map.** `ShowRiderPins` reads the positions in a flow, so no page is composed again. When the style of the map changes, the images and places go into the new one.
- **They cannot be tapped**, and TalkBack does not read them, because the list says the same.
- **In the dim view** the pins follow "Map movement between turns": they glide with Smooth, and otherwise step at most twice or once a second, because each update draws the whole map. While the map is hidden nothing is worked out. The discs are as dim as the rest, and the initial only as bright as it must be to be read. Near a turn they are bright. Turn-Only has no map, so it shows nobody, and the setting says so. It gives no distances instead: a rider is never told that they are behind. For a map of the rider's own that cannot be made black, `BatterySaverRideView` draws the same images over the route by hand.
- **On a locked phone** they are the same initials, only on the shared route, and only when Show Ride on Lock Screen is on. That setting says that the group can be seen, and the consent says it to the others. No name, gap or group line is there.

The guess of where a rider should be has these limits:

| The guess | Why |
|---|---|
| At most 4 seconds from the last fix on the line, and 2.5 away from it | Nobody knows more about a bend, a junction or a traffic light. Somebody who sends every 10 seconds therefore waits on the map in between. |
| Within 60 degrees of the line goes forward, within 60 of its opposite goes back, anything between stays | A speed has no direction. Somebody who comes back to help must not seem to ride away. |
| Searched only within 100 m of the reported distance | A line can pass a place twice |
| Keeps its distance from the line | A pin would jump sideways whenever its rider stops |
| None for somebody who stands, has no GPS, has arrived or was not heard for 45 seconds, and away from the line none below 10 km/h | The last position is all there is |
| Its age counts from when it came, or by the server's time when that says over 2 seconds more | A phone knows the server's time only roughly. What waited in a dead connection is still old when it comes. |
| A way of more than 300 m is a jump | Nobody saw them ride it |

## On the watch

The radar of a connected watch shows the others while the directions of the group ride run. [`WatchRiderSender`](../app/src/main/java/net/techbuz/ridehud/navigation/WatchRiderSender.kt) sends them, and [`RadarRiders`](../core/hud/src/main/java/net/techbuz/ridehud/core/hud/RadarRiders.kt) draws them.

- **The same riders as on the map**, from the same `pins`: the initial, whether the place is old, and where the rider should be by now. No names and no ages go to the watch.
- **With each tick, right after it**, so the radio wakes once for both: about once a second while riding and every 2.5 seconds while standing. All of them go each time, also when nobody has moved.
- **Only as a message**, never as a data item, because those are stored on both devices. See [the protocol](specs/sidecar-protocol.md#46-riders-of-a-group-ridehudv1riders).
- **Nobody stays by mistake.** When this rider leaves, ends the ride or takes the precise location away, the phone says that there is nobody. In case that gets lost, the watch draws everybody as old after 5.5 seconds without a message and removes them after 7. While this rider stands, a message comes every 2.5 seconds, so one lost message changes nothing.
- **The look is the one of the phone**, with one change: Pin is a disc on the road too, because a small screen has no room beside it. An old place is a dashed outline without its age.
- **The edge shows who is not in the picture**, with a small tip that points to them: only the nearest one ahead and the nearest one behind, or it would be full of discs. Somebody whose place is under the words of the next turn, a status or the speed counts as outside. Nobody at the edge is under those words or the N either: the disc moves along the edge to the nearest free place, and its tip still points to the rider. A live rider comes before one with an old place. There is no distance, because a rider is never told that they are behind.
- **Riders slide for as long as the map does**, so while this rider moves both mostly share their frames. While this rider stands, only riders who move make the screen draw.
- **Not in always-on**, where Wear OS may draw only once a minute, and not in Turn-Only, which has no map.
- A watch with an older version does not know the message and shows nobody.

## The sign that this phone shares

A round sign with a pin stands at the start of the line under the turn card, in the dim view, and on the locked phone. It is there for as long as this phone shares, also without the permission for notifications. It is full while the phone is connected and a ring without a connection, so it needs no reading. TalkBack reads the words of the notification for it. It names nobody, so a locked phone may show it.

The dim view also has [a line about the group](battery-saver-ride-view.md#group-rides), and only on an unlocked phone.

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
- **A rider can swipe the notification away** on Android 14 and later. It comes back with the next turn, and when sharing starts. Without the permission for notifications there is none. The [sign](#the-sign-that-this-phone-shares) and the rider list say that sharing is on in both cases.
- **A dead connection is noticed after up to 80 seconds.** Until then the notification still says "Sharing location with 5 riders". Up to about 30 records can be written before the phone asks. Android may still deliver them when the signal returns, also after the rider has left. They are positions from before leaving, for the same group, and the server drops them once it knows that the rider is gone.
- **"All together" can come and go** when somebody rides about 500 m behind the next one, because the limit is one number.
- **Buttons are cut on narrow phones** in some languages, such as "Gruppe verlassen" at 360 dp. TalkBack reads them in full.
- **Without precise location this phone still receives the positions of the others**, if the rider agreed, and shows none of them.
- **Riders at the same place cover each other's pins**, for example at a regroup stop.
- **Nothing says that a rider is in the list but shares nothing.** A rider who has not agreed has "No position received yet", like one whose first position has not come.
- Nothing of this has run on a real phone or against the real server yet, only with made-up positions. The pins were seen on MapLibre in an emulator, over the app's own map style. On the watch they were only seen in pictures made by a test, not on a real watch.

## Facts for the privacy policy and the data safety form

These are facts about the code, for whoever writes those texts. They cover rides with live positions. While `RIDEHUD_GROUP_POSITIONS_ENABLED` is off, a phone sends no positions.

**What leaves the phone**

- A position record every 2 seconds while riding, or every 5 or 10 when the rider chose that, and every 30 seconds while standing, from Start riding until the rider leaves, ends the ride, takes the precise location away, or has arrived. After arriving it goes on for 30 seconds, and then until the rider has stopped.
- Encrypted in it: latitude and longitude, distance along the shared route and away from it, speed, heading, accuracy, whether the rider is on the route, has no GPS, stands or has arrived, and the age of the GPS position.
- Readable in it: format version, key number, the rider's number in the ride, and the time it was sent.
- For the ride itself, encrypted: the names riders typed, the ride name, the shared route with its places, regroup stops and check-ins.
- For the ride itself, readable: the ride ID, the sign-in of the account, and the commands such as join, start, arrive and leave.
- Nothing before Start riding has a position in it, apart from the places in the route that the leader shares.
- The directions, the search and the online map make requests of their own, as in a ride without a group. They are not part of this.

**Who can read it**

- The phones of the riders whom the leader has let in and who have not left or been removed. They have the key. A rider who has not agreed to live positions has it too, and their app throws the positions away.
- A rider who left keeps the key until the leader removes them, but the server sends them nothing any more.
- RideHud's server does not have the key. Any rider can take a picture of the screen.

**What the server can see**

- Which accounts are in one ride, as a hash of each account, and their number, role, and state.
- When the ride was created and started, and when each rider joined, started, arrived and left.
- When each record is sent. The time between two records shows whether a rider rides or stands.
- The IP address of each request and connection, as for every request to the server.
- The size of what it passes on. Records always have the same size.

**How long it is kept**

- On the server only the newest record of each rider, no earlier ones. It is replaced by the next one. After arriving, the last one stays until the ride ends.
- On the server the ride itself until the leader ends it, everybody has arrived or left, 12 hours after the start, or 7 days after creation if it never started.
- In the server's logs the first 8 characters of the account hash and the path without the ride ID. No position, name or ride ID.
- On the other phones the newest position of each rider and those of the minute before it, in memory only and in no file, backup or log. Closing the app's process ends that too.
- On the phone the ride with its keys and names, encrypted and outside of backups, until the rider leaves or the ride is over. No positions of others.
- On the phone the rider's own ride log, as for every ride with directions, also without a group: it has their own track, never the one of another rider, and stays until they delete the entry.

**How it is deleted**

- A rider who leaves or is removed: the server deletes their newest record at once, and the other phones drop it when they hear of it. A phone without a signal hears of it later.
- The end of the ride: the server deletes the ride with everything in it. Nothing of it can be asked for later.
- Leaving works without a signal: the sending stops at once, and the server hears of it when there is a connection again.
- The other rider's phone and the server delete by themselves. There is no request to make, because nothing is kept after the ride.
