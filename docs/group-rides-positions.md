# Group rides: live positions

This page is for whoever shows where the riders of a group ride are. It says who sends a position and when, and what the phone keeps. It covers pull request 7 of [the plan](group-rides-plan.md#pull-requests-in-order). The bytes of a record are in [group-rides-encryption.md](group-rides-encryption.md#position-records), and what the server does with it in [group-rides-server.md](group-rides-server.md#position-records).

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
