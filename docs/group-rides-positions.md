# Group rides: live positions

This page is for whoever shows where the riders of a group ride are. It says who sends a position and when, what the phone keeps, and what a screen can observe and may claim. It covers pull request 7 of [the plan](group-rides-plan.md#pull-requests-in-order). The bytes of a record are in [group-rides-encryption.md](group-rides-encryption.md#position-records), and what the server does with it in [group-rides-server.md](group-rides-server.md#position-records).

## Consent

A phone sends its position only when both of these are true:

- **The ride has live positions.** The leader's phone asks the server for them in `create`, only when the leader agreed, and the server never changes it afterwards.
- **This rider agreed to live positions for this ride.** `create` and `join` take that as `agreesToPositions`, and it is stored with the ride. It is `false` for every ride that an earlier version stored.

The pages for creating and joining do not mention positions yet, so they pass `false` for everyone. **No phone of a rider sends a position until the consent pages say so and pass `true`.** `GroupRideViewModelTest` proves it through the real pages, and has to change together with their text.

A rider who has not agreed, in a ride that has live positions, sends nothing and also gets nothing: the phone throws the records of the others away. `Invitation.hasLivePositions` tells the page for joining which of the two texts to show.

## Where positions are

Only in memory, in [`LivePositions`](../app/src/main/java/net/techbuz/ridehud/data/group/LivePositions.kt), which `GroupRideRepository.positions` holds. They are not in the stored ride, a log, a saved state or a `toString`. A position goes when its rider leaves or is removed, and all go when the ride ends, this rider leaves, or the app's process ends.

`LivePositions` checks every record again, because a server could be dishonest: it must open with a key of this ride, be newer than the last one of that rider, not be from the future, not be under an older key, and come from another rider who is in the ride.

## The connection

- Records come and go as binary messages, and the hello has the newest of each rider. One that does not open is skipped, and the connection stays.
- **Nothing is kept to be sent later.** `RecordLine.send` writes at once or answers false. It answers false without a network, and from a "ping" until anything is heard. The next record is made when it can be sent.
- A dead connection is noticed after at most 2 minutes, before the 3 minutes after which a rider counts as lost.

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

What a screen must not claim:

- **Never why.** "No update for 2 min", not "no signal" or "has stopped". The phone knows only that it has not heard anything.
- **`staleMinutes` before everything else.** While it is not null this phone has no connection and all it shows is that old.
- **The rider behind is never told that they are behind.** A gap above 0 may be shown in a list that the rider opens. It is never a message.
