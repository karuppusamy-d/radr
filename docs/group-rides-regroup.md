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

## Directions

A rider on the shared line rides the shared route like any other, and a regroup stop that is set, cleared or done changes nothing for them. The stops of the trip are arrivals in that route. A stop the leader has set is not: the [line under the turn card](#the-line-while-riding) says it.

[`GroupWay`](../app/src/main/java/net/techbuz/ridehud/navigation/GroupWay.kt) decides what happens away from the line. `RideRerouter` asks it, with the same waiting times as for any ride: 4 seconds off the route, and 12 seconds between two attempts. Without a `GroupWay`, or once the rider has left the group, everything is as in an ordinary ride.

| Situation | Where the new route leads |
|---|---|
| The group has not started | To the meeting point, then along the shared line |
| It is riding | To the active regroup stop, then along the shared line |
| The rider has passed that stop (50 m before it counts), checked in there or skipped it | To the next stop that is not done |
| No stop is left | To the destination |
| No stop is left in the second half of a round trip, and less than half of it is ridden | To the middle of the line, which is not announced, then along the line. The destination would be home. A stop that the rider adds does not change that. |

- **Only the way to the stop is planned.** From there on the route is the rest of the shared line, so the phone needs a map or a signal only for the way back. It uses the vehicle of the shared route, the balanced style and no roads to avoid, because the package has neither.
- **The road after the stop does not count before the rider has been at the stop** (`holdsAtStops`). When a stop that the rider has added lies between two regroup stops, the first one holds, and then the next. An added stop holds nothing. On an out-and-back road the way home would otherwise match at once and lead past the place where everyone waits.
- **When the active stop changes** while a rider is on the way back, the route is planned again, once the GPS says where they are. Behind the stop they are on the shared line, and nothing changes any more. Without a map or a signal there is no new route, so the directions still go to the old stop, also when the leader has cleared it, and nothing says so. The line under the turn card already names the right one. The phone tries again every 12 seconds.
- **No route:** the directions stay as they are, the phone says why there is no new one and tries again after 12 seconds. Coming back to the line works without one.
- **While the phone looks for a route**, which can take up to a minute on a weak signal, it still follows the rider. It drops an answer that comes too late: the rider is back on the line, has been at the stop or has left the group, or the leader has changed the stop. There is only one request at a time. A stop that the rider skips or adds meanwhile is always answered, and on the line a skip needs no route. When that way would lead back to a stop the rider has reached meanwhile, the phone asks again from where they are, and the directions stay as they are until then. An answer that comes after the arrival is not ridden, in any ride. After leaving the group, the answer is an ordinary route.

### Back on the shared line

After 10 seconds and 100 m on the shared line the directions return to the shared route, cut at the distance reached. What is behind the rider is gone, so the tracker cannot match an earlier leg. "On the line" means at most 30 m from it and riding the way the line goes, all the time. Someone who crosses it, waits on it at a red light, or rides it in the other direction is not back. Nobody is brought back beyond the active stop, except by skipping it.

- **It begins again** after more than 5 seconds without a fix and after a fix that is too inaccurate, so one look at the line is never enough. A new route changes nothing about where the rider is, so it does not begin again with one. A slow rider would otherwise never get there while the phone keeps finding another road.
- **Less than 100 m of the line before the stop or the destination** ends on the way back itself. It leads through the stop and on along the line, and the 100 m are ridden behind the stop. At the destination the rider arrives.
- **A road beside the line** counts as the line when it is within 30 m for 100 m, because GPS cannot tell them apart. The turns stay the same there, and where the roads part the way is planned again.

[`GroupProgress`](../app/src/main/java/net/techbuz/ridehud/domain/group/GroupProgress.kt) knows how far along the line the rider is. It follows [the rules of the plan](group-rides-plan.md#gaps-and-order): it looks near the last distance, and where the way out and the way back are one road, the direction decides.

### Stops, arrival and a restart

- **Skip stop** on the line needs no new route: the arrival goes, the line stays. Away from it, the way leads to the next stop. A skipped stop does not come back when the shared route does.
- **A stop the rider adds** is visited in the order that lengthens the way least. The shared route comes back only after it, or when the rider skips it.
- **Arriving and End ride** mean the same as before, because every route of a group ride carries `groupRouteId`. On a round trip nobody arrives before they have ridden half of it, since arriving is final for the group. Whoever has been on the second half of the shared line once may arrive, whatever way they take home and however long it was planned.
- **After a restart** the saved route goes on, also a way back. `active_route.json.group` beside it has the distance along the line (written every 500 m), whether half of a round trip is ridden, where the way back leads, how many stops are behind the rider and on which route they were counted, the skipped stops and the added ones. It is deleted with the saved route.
- **Where a restarted ride goes on** along the shared route is the place near the rider that is closest to the stored distance (`resumesAtMeters`), so the way home is not taken for the way out. Without that file, or with one that cannot be read, the direction decides after a short piece of road. Only someone who starts again less than 150 m from the start of a round trip then counts as setting off, and has to tap End ride at home.

A known limit: a rider who turns for home on the shared line before the end of an out-and-back road is still on the line, and the ordinary tracker leads them home. Only when they leave the line does the way lead to the stop.

## The line while riding

While the directions follow the shared route, one line stands under the turn card. [`GroupLine`](../app/src/main/java/net/techbuz/ridehud/ui/group/GroupLine.kt) has these cases of [the plan](group-rides-plan.md#on-the-phone). The first one that is true counts:

| When | Line |
|---|---|
| Live positions, and this phone has had no connection long enough that they are old | "No signal. Riders as of 4 min ago", or "Not connected. Riders as of 4 min ago" when the phone does not try again by itself |
| The next stop where this rider has to go is at most 2 km away | "Regroup at Hill Cafe, 1.9 km" |
| It is less than 50 m away, up to 50 m behind the rider, or the phone does not know the distance | "Regroup at Hill Cafe" |
| Live positions, and everybody in the ride who has not arrived is [together](group-rides-positions.md#freshness-gaps-and-order) | "All 6 together" |
| The next stop is further away | "Everyone regroups at Hill Cafe, 4.0 km" |
| No stop is left | "Group ride, 6 riders" |

A rider who has checked in, or has ridden more than 50 m past the stop, sees the next one. The distance is the way that is really left, also on a way back to the line. It is left out when that way skips the stop, or goes to a stop the rider has added before it is back on the line. The line names no rider and never tells anyone that they are behind. The first and the "together" case need [live positions](group-rides-positions.md#consent).

The turn card comes first and is measured without the line, so nothing about the group moves or covers a turn, a warning or the speed. The line cannot be tapped, does not announce itself, and shortens a name after 24 characters so that the distance stays in view. While this phone shares its position, [a sign](group-rides-positions.md#the-sign-that-this-phone-shares) stands in the place of the icon. The [dim view](battery-saver-ride-view.md#group-rides) has the first case, and a regroup stop within 2 km, on an unlocked phone only. The locked view, the notification and the watch show nothing of the line. What the notification says while sharing is in [group-rides-positions.md](group-rides-positions.md#the-notification-while-sharing).

## Screens

[`RegroupScreens`](../app/src/main/java/net/techbuz/ridehud/ui/group/RegroupScreens.kt) has the parts, and the rules for [pages while moving](group-rides-screens.md#while-moving) hold for them: the lock closes them, nobody sees a list or a name while it is on, and they do not open again at the next halt. No page opens by itself for a regroup stop or a check-in.

- **The group page** shows the active stop, how far it is ahead and how many have checked in, and leads to the check-in page. The leader also has the button Regroup stop, once the ride has started.
- **Regroup stop**, for a leader who has stopped, offers the stops of the trip, up to 8 fuel stations, toilets and water points within 100 m of the line from the maps on this phone, and Pick on the map. Only what is ahead of the leader is offered, with its distance, and neither the start nor the end of the route. On a way back it counts from where the leader left the line (`leftLineAtMeters`) or, if the phone never saw them on it, from where they come to it. When the phone does not know where on the line the leader is, it says how far each place is from the start. A tap on the map counts within 100 m of the line. Where the line passes twice, the leader chooses which time.
- **The check-in page** belongs to the stop it was opened for. When the group no longer waits there it closes to the group page, which says so when everyone has checked in, and a tap never checks in at the next stop. It lists who has checked in, with the time, and who is "not checked in yet". Riders who have arrived are left out, because nobody waits for them. The button "I am here" is there for everyone who has not checked in, and also on the group page within 500 m of the stop. Further away the phone asks once more, but it never refuses: its position can be old, and a rider without one can check in too.

A stop that is behind the rider has no distance on these pages. A stop or a check-in without a signal counts at once on the phone that made it, and says "Will be sent later".

**Decided differently from the prototype.** It says "4 of 6 are here", "Here since 09:51" and "Not here yet". The app says "have checked in", "Checked in at 09:51" and "Not checked in yet", because the phone knows only who has tapped the button and not who is there.

## Tests

| Test | What it checks |
|---|---|
| `RegroupTest` | The rules above with several phones and a fake server: a handover, a removal with a key change, an older item, lost answers, odd contents |
| `GroupProgressTest`, `GroupWayTest`, `SharedRouteCutTest` | Made-up GPS through the real tracker and rerouter: loops, out-and-back roads, turning just before the end of a leg, the way back, a restart, added and skipped stops, no route |
| `NavigationServiceTest`, `GroupDirectionsTest` | The same through the service, and that ordinary rides reroute as before |
| `LinePlaceTest`, `GroupLineTest`, `GroupOnMapTest` | The distance to a stop, the words of the line, and that it never moves the turn |
| `GroupRideViewModelTest`, `GroupRideScreensTest`, `GroupPlacesTest` | The pages, without a signal, while moving, after a handover, and what is offered |
| `GroupRideTextsTest`, `TextFitTest` | No text judges a rider or promises anything, and every page fits in 10 languages |

Not tried yet: real roads, a real phone and server, the map of Pick on the map, and TalkBack itself.
