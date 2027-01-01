# Map Controls, Place Sheet and Trips

A rider taps anything on the map, sees what it is, and only then decides to go there, add it to a trip, save it or share it. Phases 1 and 2 are in the app.

- Prototype: [design/map-controls-prototype.html](design/map-controls-prototype.html). It shows the design as proposed; where it differs, this page and the app are right.
- Reference: a 77 second screen recording of Google Maps on Android, reviewed frame by frame on 2026-12-25.

## Places

- **What can be tapped**: place names, shops and landmarks, rider stops, saved places, trip stops, the destination and nearby results (`RideHudMapLayers.TAP_LAYERS`). A tap counts within 22 dp of the finger. What the rider put on the map wins over what the map drew. Names of shops and landmarks appear from zoom 15.
- **Long press** drops a pin and opens the same sheet. Search results, Home, Work, saved places and nearby results open it too.
- **Place sheet** (`PlaceSheet.kt`): name, local name, type, area and straight-line distance. The buttons are Directions and Start, or Add stop and Go here instead when a route or ride is open. A place already on the trip offers Back to route and, for a stop in a plan, Remove stop. Save, Share and Copy coordinates are always there.
- **No request to look**: opening a place plans nothing, so it costs a free rider none of the monthly online requests. The sheet therefore shows distance, not riding time. An online search result has no position yet; looking it up costs a request and waits until a button needs it. Closing the place or opening another one while RideHud looks calls off that button (`OpenPlace`). When the sheet closes because the rider moves off, only a stop they just added still arrives.

## Trips

- **Trip card**: start, lettered stops and destination on top. More than three stops fold into one row. The same letters are on the map (`stopLetter`).
- **Minimize**: swipe the card at the bottom down, or tap its time and distance, to leave only those on screen and pick stops on a larger map. Swiping up, the arrow or another tap brings it back. It stays small while stops are added and opens again with the next trip.
- **Add stop**: tap a place on the map, or search. The stop goes where it adds the least distance. A message says how much time it adds and offers Undo for ten seconds. Undo brings the earlier route back without a request.
- **Edit stops** (`StopEditor.kt`): drag the handles, remove, or add. The last row is the destination. The route is planned once, on Done, however many changes were made. TalkBack has Move up and Move down actions on each row. An open place or nearby sheet closes when editing starts, because the draft would overwrite a stop added from it. While an online stop is still being looked up, nothing that would drop it can be tapped: Edit stops, Add stop, Remove stop, Go here instead, Undo and Start from my location wait, and so does Done in the editor, which says what it is finding. The editor's lookup is kept outside the screen (`EditorStop.kt`), so turning the phone does not lose it.
- **Route options**: avoid highways, tolls and ferries. The choice is saved and also used for reroutes. The route is planned once, when the options are closed. Bicycles only get the ferry switch, and a highway choice made for a motorcycle does not count for them. Valhalla treats these as strong preferences, so a road with no alternative is still used. The basic router (`PmtilesRoutingProvider`) never uses ferries and can avoid highways, but the map tiles do not say which roads have tolls; the summary then says that tolls were not checked.
- **Motorcycle and Bicycle** are chosen in directions, not on the home map.

How routes with stops are planned is in [offline-routing-and-search.md](offline-routing-and-search.md#routes-with-stops).

## Sharing

The share sheet sends a place or a trip as names plus a Google Maps link, which opens in any browser. A trip can also go as a GPX file.

`https://www.google.com/maps/dir/?api=1&destination=...&waypoints=...&travelmode=two-wheeler`, with coordinates only.

- It needs no key, and RideHud contacts nobody to make it. Without `origin` the directions start where the other person is.
- The rider's own position is left out unless they turn on "Include where I am now", in the link and in the GPX file.
- Google supports up to 3 waypoints in mobile browsers and 9 elsewhere, and 2,048 characters. It has no way to name a coordinate, so the names are in the message text and the sheet points to GPX above three stops. Source: https://developers.google.com/maps/documentation/urls/get-started, read 2026-12-25.
- `SharedLocationParser` reads this form, so another RideHud rider can share the message into RideHud and get the trip, without the stop names.
- GPX files are written to the cache folder `shared_trips`, one at a time, and handed over through a `FileProvider` that exposes only that folder.

## Map buttons and layers

- **Map layers** (`MapLayersSheet.kt`): one button. Tiles for what to show, then pictures of the phone map and watch themes; one tap applies each. Quick presets, 3D buildings, hazards on the watch, map source and Theme Studio are behind More map settings, at the end. See [theme-previews.md](theme-previews.md#map-layers).
- **Two-finger tilt**: drag two fingers up for the 3D view and down for the flat view. See [theme-previews.md](theme-previews.md#two-finger-tilt).
- **Compass**: appears under Layers when the map is turned; a tap returns to north. MapLibre's own compass is off, because the search bar covered it.
- **Home map**: one row with Home, Work and the nearby types.
- **Nearby** opens in a sheet with the map visible. With a route or ride it lists places along the route instead; see [offline-routing-and-search.md](offline-routing-and-search.md#nearby-buttons).

## While riding

- Three 56 dp buttons: compass (north up or facing forward), voice for this ride only, and the whole route.
- The bottom bar shows arrival time and distance. Its arrow opens Skip next stop, Add stop, Share trip, Map layers and Dim view, plus Lock while riding when passenger mode is on. While locked at 8 km/h or more, Add stop, Share trip and Map layers stay tappable and open the passenger unlock card instead.
- The cross opens a sheet with Skip, End ride and Keep riding. It replaces the double tap in the open app. The lock screen keeps the double tap.
- Go here instead during a ride looks for the new route first. The ride ends only when that route is there, and goes on when there is none or the rider sets off before it is found.
- Add stop during a ride plans the trip again with the new stop and keeps riding. A place that is already on the trip is not added again. A replay keeps its own route and says so.
- A stop the rider has been to leaves the map, the stop count and Share trip, and the letters start again at the next stop, as after a reroute.

## Rules

- **Motion lock**: controls lock only during active navigation at 8 km/h or more, when Lock Controls While Riding is on and passenger mode is off (`RiderSafetyPolicy.isRideLocked`). Outside navigation (including watch free roam) and below 8 km/h, nothing is locked. Locked controls are search, opening places, nearby lists, adding or editing stops, Save, opening shared locations and GPX files, Share trip and Map layers. Voice, compass, whole route, dim view, Skip stop and End ride are never locked. Tapping a locked control or a place on the map (not empty map) shows a "Locked while riding" card above the ride bar with a 56 dp "I'm a passenger" button that dismisses itself after a few seconds (with live-region announcement and extra time for TalkBack, and never over dim view or the lock screen). Confirming passenger unlocks only for that ride in memory (`NavigationService.passengerUnlocked`), survives screen rotation, reroutes and added stops, clears when the ride ends or a new ride starts, and adds a "Lock while riding" row to the ride menu. When the lock engages, open place, nearby, search, Map layers, Share and Save windows close (a stop just added still arrives); for a confirmed passenger they stay open until passenger mode is switched off while moving.
- **Touch targets**: 48 dp at least, 56 dp while riding.
- **Back** closes one layer at a time: sheet, then place, then route, then the map.
- **Low screens**: with a landscape phone, cards sit in a panel on the left, and the map and its buttons use the rest.
- The map credit stays visible in every state.

## Left out on purpose

- **Traffic, Terrain and Satellite.** RideHud has no data source for them. The old Traffic and Terrain switches drew nothing and are gone.
- **Photos, ratings, opening hours, phone numbers.** Not in the region packs.
- **Live location sharing outside of a group ride.** Inside one, riders who agreed to it see each other on the map while they ride, end to end encrypted and behind a switch that is off. The decision is in [group-rides-plan.md](group-rides-plan.md), and how it works in [group-rides-positions.md](group-rides-positions.md).
- **Alternative routes on the map.** The routing interface returns one route. Ride styles cover part of this.

## Where the code is

| Part | Files |
|---|---|
| Tap detection, markers, bearing | `app/.../map/MapTap.kt`, `MapLibreHudView.kt`, `RideHudMapLayers.kt` |
| Open place, separate from the route plan | `app/.../ui/SelectedPlace.kt`, `RideHudAppViewModel.kt` |
| Stops, undo, one request per edit | `app/.../ui/RoutePreviewPlanner.kt`, `domain/navigation/TripStops.kt` |
| Sheets, cards and ride controls | `app/.../ui/explore/` |
| Share text, link and GPX | `app/.../data/share/TripShare.kt`, `ui/ShareOut.kt`, `data/gpx/GpxCodec.kt` |
| Places along a route | `app/.../data/navigation/NearbyPlaces.kt`, `RouteLine.kt` |

Checks still to do on real phones are in [todo/progress.md](../todo/progress.md).
