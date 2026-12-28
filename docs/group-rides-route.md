# Group rides: the shared route

This page describes how the leader's phone plans the route of a group ride and the exact bytes in which it sends it. It covers pull request 3 of [the plan](group-rides-plan.md#the-shared-route). Nothing in the app uses it yet: the screens and the network code come later. [group-rides-encryption.md](group-rides-encryption.md) says how the package is encrypted, and [group-rides-server.md](group-rides-server.md) how it travels.

## Planning

[`SharedRoutePlanner`](../app/src/main/java/net/techbuz/ridehud/data/group/SharedRoutePlanner.kt) plans a trip again on the leader's phone. Routes from the hosted router may not be shared, so it never asks for one, also when the leader has a subscription and a signal. It takes the native router first and the basic one after it, with the usual rules for ride styles. `NavigationRoute.source` says which of the two answered ([where a route was planned](offline-routing-and-search.md#where-a-route-was-planned)).

| Answer | Meaning |
|---|---|
| `Planned` | The route and its meeting point. Only this can become a package. |
| `NeedsMeetingPoint` | The trip has neither a start nor a first stop, so the leader has to pick a place. |
| `UsesOwnPosition` | The meeting point, a stop or the destination is where the leader was while planning. They have to pick another place. |
| `MissingMaps` | Parts of the way have no offline map. The gaps are a `LineMapGaps`, which also finds the regions to offer. When no route was found at all, they are measured along straight lines between the places, and `isEstimate` is true. |
| `NoRoute` | The maps are there, but no router found a way. |

As everywhere in the app, a gap counts from about 5 km.

### Meeting point

The shared route starts at the meeting point. The default is the start of the trip, or else its first stop, which is then no longer a stop on the way. The leader can pick any other place.

The leader's own position is never offered and never sent, because it is often their home. A trip without a start of its own starts from there, and other ways lead to it too: reversing such a trip makes the position its destination, reversing it twice makes it the start, and a template can keep it with "Always start where this trip starts now". `RoutePlanState.ownPositions` and `TemplatePlace.wasPosition` therefore remember which places are only a position. They do not cover a place that the leader picked or saved by hand, even when it is their home, nor the start of a trip that somebody else sent them.

## Why this format

The content is a short row of fixed fields, like the other contents of a group ride, and is packed with zlib because the standard libraries of all platforms can read that. JSON was the other choice. It would need rules for repeated names, number formats and unknown fields before two phones could agree on what a package says, and the line would still need an encoding of its own.

Turns and stops are stored as distances along the line, without coordinates. Nothing in a package can then lie beside the line, and it holds no place except points on a planned road. The marker of a stop is therefore on the road next to the cafe and not on its roof.

## Package

The package is one byte for the version, 1, and then a zlib stream (RFC 1950) with nothing after it. The version is outside, so that an older app can say that it needs an update. The stream holds these fields in this order. Numbers are big-endian and unsigned unless the table says otherwise.

| Field | Bytes | Rules |
|---|---|---|
| Route revision | 2 | 0 for the first route |
| Rider profile | 1 | 0 unknown, 1 motorcycle, 2 bicycle |
| Hash of the line | 32 | SHA-256 of the bytes of all points |
| Number of points | 4 | At least 2 |
| Points | 8 each | Latitude, then longitude, each a signed 32-bit number in millionths of a degree. The first point counts from 0, 0 and every other one from the point before it. After adding up, latitudes are within 90 degrees and longitudes within 180. |
| Meeting point | text | Its name. Its place is the first point. |
| Number of turns | 2 | 1 to 2,000 |
| Turns | varies | In riding order |

Each turn:

| Field | Bytes | Rules |
|---|---|---|
| Type | 1 | See below |
| Direction | 1 | See below |
| Distance | 4 | Centimetres along the line. Never less than that of the turn before, and never more than the length of the line. |
| Name | text | For an arrival the name of the place, otherwise the road to turn into, which may be empty |

- **Text** is one byte for its length in UTF-8 bytes, then the text: at most 60 Unicode characters, with the rules for [names](group-rides-encryption.md#contents), except that it may be empty.
- **Types**: 0 unknown, 1 depart, 2 arrive, 3 straight, 4 left, 5 right, 6 slight left, 7 slight right, 8 sharp left, 9 sharp right, 10 U-turn, 11 merge, 12 fork, 13 roundabout, 14 leave the roundabout.
- **Directions**: 0 unknown, 1 none, 2 straight, 3 left, 4 right, 5 slight left, 6 slight right, 7 sharp left, 8 sharp right, 9 U-turn.
- **The last turn is an arrival**, the destination. Every arrival before it is a stop of the trip and becomes a regroup stop at the start of the ride. There are at most 8.
- **Length** is the sum of the haversine distances between neighbouring points on a sphere with a radius of 6,371,000 m: `2 * r * atan2(sqrt(h), sqrt(1 - h))`. A place at a distance lies on the straight line between its two points, in proportion. All phones must measure in this way.

### Limits

| Limit | Value |
|---|---|
| Package, once encrypted | 524,288 bytes, so 524,248 before |
| Unpacked | 2,097,152 bytes. Stop unpacking there. |
| Length of the line | More than 0 and at most 10,000 km |

A route beyond a limit gives `TooLong` before anything is sent. A 300 km route with five stops and 28 points per km, which is what Valhalla draws in the hills, has 8,400 points and takes about 25 KB. A package that breaks any rule on this page is `Damaged`, and a version above 1 is `NewerVersion`. Decoding never throws.

[`group-ride-route-package-v1.json`](../app/src/test/resources/group-ride-route-package-v1.json) holds an example, made from this page with Python's standard library and not by the app. Two phones may pack the same content into different bytes, so compare what is inside.

## Navigating on it

[`RoutePackage`](../app/src/main/java/net/techbuz/ridehud/data/group/RoutePackage.kt) turns a package into a `SharedRoute`: a `NavigationRoute` that the engine rides like any other, the meeting point, the regroup stops with their distance along the line, the revision and the hash. The leader's phone also uses this decoded route and not the one it planned, because rounding the points changes the length of the line.

- The route does not carry the ride style or what the leader wanted to avoid.
- It counts as planned online, because this phone cannot know where it is from. Sharing it again means planning it again.
- Names that were too long are cut, and characters that are not allowed become spaces, before the package is made.
