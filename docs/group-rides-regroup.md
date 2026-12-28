# Group rides: regroup stops and check-in

This page is for whoever changes where a group waits, how riders check in, or how a rider who left the shared line gets back to it. It covers pull request 5 of [the plan](group-rides-plan.md#pull-requests-in-order), the last part without live positions. The bytes are in [group-rides-encryption.md](group-rides-encryption.md#contents), the functions in [group-rides-connection.md](group-rides-connection.md#functions).

RideHud does not watch over anyone. A rider without a check-in is "not checked in yet", and the phone does not know why.

## Which stop is active

There is nothing to store at the start. Every phone works out the same answer from what all of them have: the shared route, the leader's item and the check-ins. [`Regroup.kt`](../app/src/main/java/net/techbuz/ridehud/data/group/Regroup.kt) has the rules:

1. The regroup stops are the stops of the trip and, if there is one, the stop the leader has set. The order is the distance along the shared line.
2. A stop is done when every rider who is in the ride and has not arrived has checked in there or further along the line. It is also done when the leader clears it, or sets a stop further along.
3. The first stop that is not done is the active one: the group waits there. Before the leader starts the ride, no stop is active.

What follows from this:

- Riders who have joined but not started yet count too. If one of them does not come, the leader clears the stop or the rider leaves the ride.
- A rider who leaves, is removed or arrives does not hold up the others any more.
- A rider who is let in later does not bring back a stop that is done, because the leader's phone writes down first which ones are.
- Clearing a stop makes the next stop of the trip active. A stop that was cleared by mistake can be set again.
- There is one set stop at a time. Setting another one replaces it, and a stop of the trip that is further along stays.

A phone that has missed a change or a check-in can show an older stop until it has a signal again.
