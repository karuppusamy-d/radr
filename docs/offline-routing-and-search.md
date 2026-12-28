# Offline Routing, Search and Rerouting

Implemented on 2026-12-19. RideHud now plans routes, finds places and reroutes from the installed `.pmtiles` map alone, using the rider's real GPS position. Routes still use Stadia Maps (Valhalla) first when online access is configured, and the on-device code takes over when it is not, the request fails or the answer is slow ([Choosing a router](#choosing-a-router)). Place search works the other way round: installed maps first, online when the rider asks.

This replaces two stand-ins from M1 and M2: the two-leg "local corridor preview" route that ignored the road network, and the hard-coded Chennai origin used when no GPS fix was available.

## Pieces

| Piece | File | Role |
|---|---|---|
| `PmtilesRoutingProvider` | [PmtilesRoutingProvider.kt](../app/src/main/java/net/techbuz/ridehud/data/map/routing/PmtilesRoutingProvider.kt) | `RoutingProvider` that reads road tiles around the trip, builds a graph and runs `OfflineRouter` |
| `RoadGraphBuilder` | [RoadGraphBuilder.kt](../app/src/main/java/net/techbuz/ridehud/data/map/routing/RoadGraphBuilder.kt) | Turns clipped tile road lines into a junction graph |
| `OfflineRouter`, `ManeuverPlanner` | [OfflineRouter.kt](../app/src/main/java/net/techbuz/ridehud/data/map/routing/OfflineRouter.kt) | A* shortest-time search and turn instructions |
| `RoadClass`, `WorldUnits` | [RoadNetwork.kt](../app/src/main/java/net/techbuz/ridehud/data/map/routing/RoadNetwork.kt) | Road classes with per-profile speeds, and the shared web-mercator coordinate space |
| `PmtilesPlaceSearch` | [PmtilesPlaceSearch.kt](../app/src/main/java/net/techbuz/ridehud/data/map/search/PmtilesPlaceSearch.kt) | `Geocoder` over the map's `places` and `pois` layers |
| `FallbackRoutingProvider`, `OfflineFirstGeocoder` | [FallbackProviders.kt](../app/src/main/java/net/techbuz/ridehud/data/navigation/FallbackProviders.kt) | Routing goes online first and brings in the offline routers when the answer fails or is slow; place search stays offline until the rider asks for online results |
| `RouteTracker` | [RouteTracker.kt](../app/src/main/java/net/techbuz/ridehud/data/navigation/RouteTracker.kt) | Distance-along-route progress and off-route detection for `ReplayNavigationEngine` |
| Rerouting | [RideRerouter.kt](../app/src/main/java/net/techbuz/ridehud/navigation/RideRerouter.kt), [NavigationService.kt](../app/src/main/java/net/techbuz/ridehud/navigation/NavigationService.kt), [NavigationSessionCoordinator.kt](../app/src/main/java/net/techbuz/ridehud/navigation/NavigationSessionCoordinator.kt) | Replans from the live fix and publishes the next route revision |

`AppContainer` wires both fallbacks. Every downloaded region is used at once, and the rider never picks one:

- **Routes inside one region** use that region's Valhalla tiles. When several regions hold both ends of the trip, each is tried in turn.
- **Routes across a region border** use `PmtilesRoutingProvider`, which joins the roads of every region the trip touches into one graph. This basic router has no Curvy or Scenic styles, because each Valhalla tile set stops at its own region.
- **Search** goes through `InstalledPlacesSearch`, which asks every region's `places.sqlite`, merges the results and lists a place that neighbouring regions share only once. Between two regions, roads with the same name and type count as one when their rows are under 50 km apart, and other places with the same name when they are under 250 m apart. The nearest-place buttons use 50 m instead, so two stations of one brand on either side of a border both show. Imported `.pmtiles` files have no `places.sqlite`; `PmtilesPlaceSearch` searches only one of them, preferring a region that covers the rider.

## Routes with stops

- A trip can have up to eight stops (`MAX_STOPS`). With a route or ride open, tapping a place on the map or finding one in search offers **Add stop**. Each new stop goes where it makes the trip longer by the least, measured in straight lines, so riders can add them in any order, and **Edit stops** changes the order by hand ([map-controls-revamp.md](map-controls-revamp.md#trips)). Shared directions and GPX files keep their own order.
- Valhalla gets the stops as extra locations and answers with one leg for each. `PmtilesRoutingProvider` routes leg by leg. `joinLegs` makes one `NavigationRoute` of them, in which every stop has its own ARRIVE maneuver before the final one.
- The hosted router accepts two stops from riders without a subscription (`backend/worker/src/validation.ts`), so longer trips go straight to the downloaded maps for them.
- A stop counts as visited once the rider passes it on the route or comes within 25 m of it. A reroute only visits the stops that are left, and the ride cannot end before all of them are visited. **Skip next stop** in the ride options, or Skip in the sheet behind the cross, replans without the stop it names; tapping again before the screen shows the next stop does nothing.
- An ARRIVE maneuver with more than 30 m of the trip left after it is a stop (`arrivesAtStop` in `:core:protocol`). Phone, voice and watch then say "stop"; a watch app from before this change says "DEST".
- An out-and-back trip lies on top of itself. `RouteTracker` keeps the rider on the first pass unless the later one is clearly nearer.

## Road graph from tiles

- **Source**: the Protomaps v4 `roads` layer. Routing needs zoom 14 or higher, because `oneway` is not present at zoom 13. The provider reads zoom 15 and drops to zoom 14 when the trip would need more than 1,600 tiles.
- **Long trips**: from 30 km in a straight line, tiles more than 5 km from both ends contribute only through roads (tertiary and larger), because every street along the way outgrows a small phone's memory. If those roads do not connect, the provider tries again with every road. A shorter trip that still runs out of memory, for example across a dense city, is retried the same reduced way.
- **Tile set**: a capsule around the straight line from start to destination, with a margin of 30% of the distance plus 2 km, capped at 10 km. An archive is used only if it has vector tiles to zoom 14 or more. Where regions overlap, each tile is read from one region that fills it, so border roads are not doubled.
- **Coordinates**: everything is converted to web-mercator units at zoom 15 with a 4,096 extent (about 0.29 m per unit at Chennai), so lines from neighbouring tiles share one space.
- **Attributes**: `kind` and `kind_detail` pick a `RoadClass`; `name` falls back to `ref`; `oneway` (`yes`, `-1`); `is_bridge` or `is_tunnel` marks a line as layered. Roads with `access` `no` or `private`, steps, corridors, platforms, rail, ferries and airport lines are skipped.
- **Banned turns**: points of the `restrictions` layer (see [the region builder](region-builder-pipeline.md)) are matched to the nearest junction within 12 m that has a road within 30 degrees of each bearing, counting only roads the rider's vehicle may use, and the search then skips that pair of roads (`TurnRestrictions.kt`). A point that matches nothing is ignored.
- **Clipping**: each tile's lines are clipped to the exact tile square (Liang-Barsky), dropping the 64-unit buffer so a road is not read twice.
- **Junctions**: the tiles are simplified, so roads that meet often have no shared vertex. The builder adds a node where two lines properly cross, snaps vertices within 1.5 units of another line and dangling ends within 8 units (nearest only), and merges points within 1 unit. Bridges and tunnels only join other roads at their own ends, so a flyover does not become a junction with the road below.
- **Graph**: junction-to-junction edges with length, class, name and oneway, kept in flat arrays with a compressed adjacency list. Built graphs are cached and reused while the next trip falls inside the same tiles.

## Choosing a router

`FallbackRoutingProvider` decides which router answers a new plan, a reroute, or a stop added or skipped during a ride. All times count from the start of the online request, including the wait for a sign-in token.

| When | What happens |
|---|---|
| 0 s | The online request starts alone. If it fails, or online access does not apply, the installed Valhalla tiles are tried at once |
| 3 s without an answer | Valhalla starts on the phone while the online request keeps running, and the first route found is used |
| Valhalla has failed, and the online request has failed or run for 10 s | The basic PMTiles router starts. Its route is used unless the online one arrives first |
| PMTiles has failed too | The phone keeps waiting for the online answer, so a rider without an offline map still gets a late route |
| 60 s | The phone gives up on the online request. If nothing else worked, the rider sees the PMTiles error, as after any other failure |

- **The losers stop**: as soon as a route is chosen or the caller cancels, the other routers are cancelled. For the online request this closes the HTTP call. Valhalla is interrupted, which also frees its engine for the next request, and the answer never waits for it to stop.
- **Dead connections**: a cancelled request leaves its connection open for the next one. The routing client therefore pings it every 10 s and closes it when no answer comes, so requests do not keep going into a connection that died without closing.
- **Monthly requests**: an online request that loses may still use one of a free rider's monthly requests, because the server may have handled it already.
- **Access**: the plan is checked again when each Valhalla answer arrives, so a paid route that arrives after a downgrade is not used ([pro plans and ride styles](pro-plans-and-ride-styles.md#routing-and-access)).

### Where a route was planned

`NavigationRoute.source` names the router: `PHONE` for the installed Valhalla tiles, `PHONE_BASIC` for the map tiles, or `ONLINE`. Every router sets it. Routes from the hosted router may not be shared, so whatever is unclear counts as online: a route that nobody marked, a route saved by an older version, and a trip in which any leg came from online. A trip with a basic leg counts as basic. The value is saved with the active route.

[Group rides](group-rides-route.md) use `FallbackRoutingProvider.onPhoneOnly()`, which chooses in the same way but has no online router.

## Route search

- **Snapping**: start and destination snap to up to 6 candidate roads within 25 m of the nearest one (600 m at most). Each candidate adds 0.5 s per metre of snap distance, so a slightly farther but better road can win.
- **Search**: A* over travel time on directed edges, with a heuristic of straight-line distance divided by the profile's top speed, which keeps it admissible. Oneway edges are honoured in the travel direction.
- **Turn costs**: going from one edge to the next costs nothing under 45 degrees, 5 s for a turn, 15 s for a sharp turn over 135 degrees, and 120 s for a U-turn over 165 degrees or back along the same edge. The course from before an edge shorter than 30 m is carried across it, so turning round through a median gap counts as one U-turn rather than two right angles. Without these costs the router turned round in side streets to save a few hundred metres, where riders and other routers stay on the main road to a proper turnaround.
- **Profiles** (`RoadClass` speeds in km/h):

| Class | Motorcycle | Bicycle |
|---|---|---|
| Motorway | 80 | not allowed |
| Motorway link | 45 | not allowed |
| Trunk / link | 55 / 35 | 13 |
| Primary / link | 45 / 30 | 14 |
| Secondary / link | 38 / 28 | 15 |
| Tertiary / link | 32 / 25 | 16 |
| Unclassified | 25 | 16 |
| Residential | 22 | 16 |
| Living street | 12 | 13 |
| Service | 12 | 12 |
| Track | 8 | 9 |
| Cycleway | not allowed | 18 |
| Path | not allowed | 9 |
| Pedestrian | not allowed | 5 |

- **Output**: a `NavigationRoute` with id `offline-<uuid>`, the full geometry, distance, duration and maneuvers, so the rest of the app (preview, Start GPS, Replay, watch Sidecar) does not care where it came from.

## Turn instructions

`ManeuverPlanner` emits DEPART, the turns and ARRIVE (named after the destination):

- Bearings are measured 15 m before and after each junction along the whole path, because very short edges near junctions give random bearings.
- The turn angle picks the maneuver: under 25 degrees is straight, under 45 slight, under 135 a turn, under 165 sharp, and anything more a U-turn. A slight turn with another road within 40 degrees on the other side becomes a fork.
- A straight or slight bend that stays on the same named road is not announced. A name change is announced as "Continue onto" only when the new name lasts at least 400 m, and the current name is carried across short unnamed stubs.
- Turns closer than 30 m are merged into one instruction.

## Progress and rerouting

- `RouteTracker` projects each fix onto the route and measures progress as distance along the line, searching a window from 60 m behind to 2 km ahead of the furthest point reached. That keeps out-and-back and looping routes on the right leg, and a rider heading the wrong way along the route goes off route after about 100 m instead of dragging progress back with them. A maneuver counts as passed when the rider is within 3 m of it along the line.
- Where more than one stretch of the route is inside the 45 m corridor, as where a cloverleaf loop crosses its own route or a U-turn brings the return carriageway alongside, the tracker takes the stretch just ahead of progress. A match more than 50 m plus twice the straight-line distance moved since the last on-route fix ahead of the furthest point reached counts each extra metre as a metre of offset. The first fix is measured from the start of the route, so a round trip on a dual carriageway does not begin on its way back and arrive at once.
- Arrival is within 25 m of the end of the route, or within 25 m of the destination at any point, because one-way streets and reroutes can make a route pass the destination and loop back to it. On a route that ends where it starts, the second rule waits until the rider is past halfway.
- Off route (more than 45 m from the line) on a live ride, `NavigationService` waits 4 s, then asks the routing provider for a new route from the current fix to the original destination, with a 12 s cooldown between attempts. The status line reads "Off route - rerouting", or "Off route - reroute failed: <reason>", until the rider is back on a route.
- Above 8 km/h the reroute passes the rider's course. The offline router adds up to 300 s for starting across or against it (free within 30 degrees, full at 90), so the new route begins on the road and in the direction the rider is already going instead of behind them. Valhalla gets it as the origin `heading`.
- A new route goes through `NavigationSessionCoordinator.replaceRoute`, which keeps the session id, increments `routeRevision`, republishes `/ridehud/v1/route`, and restarts the engine. The watch redraws its route line on the higher revision, and the persisted active route is saved with it for crash recovery. Replay rides never reroute.

## Real location

- Route planning uses the live fix if it is under 30 s old, otherwise asks the fused provider for a fresh high-accuracy fix (6 s timeout), then the last known location. With none of those, planning stops with "Current location unavailable. Allow location access and wait for a GPS fix." There is no default origin.
- Explore listens for fixes every 2 s while location is granted, so the rider marker and the first camera position follow the real GPS before a ride starts. The permission is requested once after the safety notice and re-checked on resume.
- Search ranks places by distance from the current fix.

## Offline search

`PmtilesPlaceSearch` indexes the `places` layer at zoom 12 within 40 km and the `pois` layer at zoom 14 within 6 km of the search focus, cached per archive and 0.05 degree cell. Matches score exact over prefix over word-prefix over contains, plus a bonus by place kind, minus 0.6 points per km. Up to 8 results are returned, de-duplicated by name, with a subtitle like "Suburb - 17 km (offline map)". `OfflineFirstGeocoder` returns the offline map results followed by the bundled Chennai list.

## Nearby buttons

Explore has Fuel, Charging, Hospital, Police, Toilets, Water, Bike repair and Motorcycle workshop buttons under the search bar, and again inside search. The results open in a sheet with the map visible, marked on the map as well; tapping one opens its place sheet. A button lists the 15 nearest places of that type, nearest first, from the `places.sqlite` of every installed region, so a closer place across a border comes first. It needs no typing and never goes online, so it uses no monthly requests.

- **One type only**: `NearbyPlaces` asks `SqlitePlaceSearch.nearest` for an exact `category` and `kind`. The kind alone is not enough, because a shop that sells firewood also has the kind `fuel`. Typed words match a whole category instead, so "hospital" also lists clinics and pharmacies, and "police" also lists fire stations.
- **Water and repairs**: Water lists drinking water, Bike repair lists public repair stands (`bicycle_repair_station`), and Motorcycle workshop lists places that repair (`motorcycle_repair`). Bicycle and motorcycle shops that OpenStreetMap only knows as sellers are left out, because the map data cannot promise a repair there. A region pack without these rows gives an empty list, and the sheet says that there are none in the installed maps.
- **Range**: 10 km, then 50 km, then 250 km, stopping once the list is full.
- **Along the route**: with a route or ride open, the list has up to 15 places within 5 km of the route, with the distance along it (`NearbyPlaces.findAlong`). Places within 200 m of the route come first, in the order the rider reaches them, so the next pump is never pushed out by ones far ahead. The others follow, closest to the route first. During a ride it only looks at the part still ahead, cut by the distance left in the ride and not by the closest point of the line, which on a round trip can be the way back. Off the route, the cut stays where the rider left it. It looks around points 5 km apart, at most 40 of them. Where the 15 closest places around two points leave a gap between them, as in a city, it looks again in the middle, from the rider on, until the points are 500 m apart or closer, or 80 looks are used up. It can still miss a place far ahead on a trip that is long and crowded, or one between more than 15 places packed closely together.
- **While riding**: nearby lists lock only during active turn-by-turn navigation at 8 km/h or more when Lock Controls While Riding is on and passenger mode is off. Without a ride (including watch free roam) or below 8 km/h, nearby buttons and typed search stay open at any speed. An open list closes when the riding lock engages, unless a passenger unlocked controls for that ride.
- **Location**: distances are measured from a GPS fix under 30 s old, else a new fix, else the last known location, as for routes.
- **Missing data**: without a location fix or a downloaded region, the list says what to do. An imported `.pmtiles` file has no `places.sqlite`, so the buttons need a downloaded region.
- **Markers**: the map draws the same types, plus clinics, pharmacies, railway stations, bus stations and airports, as circles from zoom 13 (`MapTokenPaint.POI_KIND_COLORS`). The dot on each button repeats its marker colour. Food, lodging, ATM and bank markers wait until zoom 15 and are drawn underneath, so a busy street does not hide fuel or a hospital (`OfflineMapStyleBuilder.STREET_ZOOM_POI_KINDS`). The "Fuel, Emergency & Rider Stops" layer is on by default; a rider who has already changed a layer or picked a preset keeps that choice (`DEFAULT_MAP_OVERLAYS`). Outside downloaded regions the OpenFreeMap tiles supply the same markers by the same rules, except airports, which they keep in a separate layer, and metro stations, which have their own kind. In downloaded regions, markers other than fuel, charging, water, repair, parking and hospitals appear only in packs built with those kinds in `tools/region-builder/config/tile-profile.json`.

## Online search

Every online request uses up the monthly allowance, so typing never goes online. The rider presses Search on the keyboard or taps "Search online for ..." under the results. Repeating the same text does not send a second request unless the first one failed.

- **Suggestions**: `StadiaPeliasGeocoder` calls [`GET /v1/search`](backend-proxy.md#get-v1search) with `mode=autocomplete` and the phone's language. Online places come first, followed by installed-map places with other names.
- **Coordinates**: autocomplete results have none, so `SearchResult.point` is null until `Geocoder.locate` calls `GET /v1/place` when a button on its place sheet needs the position. A search, that lookup and the online route therefore use three requests, and opening the sheet uses none. If the lookup fails, the sheet and the search results stay so the rider can try again without another search.
- **Problems**: a used-up allowance, too many requests in a minute, an expired sign-in or no connection each show a message above the installed-map results. A limit never looks like "no places found".

A local debug build with its own `STADIA_MAPS_API_KEY` still calls Geocoding v1 search directly, whose results have coordinates.

## South India map

The emulator test map is `south-india.pmtiles` (1.09 GB, zoom 0 to 15, bbox 73.9,7.9 to 84.9,20.0), cut from the Protomaps 2026-12-18 build:

```bash
pmtiles extract https://build.protomaps.com/20261218.pmtiles south-india.pmtiles --bbox=73.9,7.9,84.9,20.0 --maxzoom=15
```

It covers Tamil Nadu, Kerala, Karnataka, Andhra Pradesh, Telangana, Puducherry and Goa. Import it in Saved > Offline Maps and select it. The storage line there now shows the space the maps use and the free space left on the device, instead of a fixed 50 MB budget.

## Verification

- Unit tests: `OfflineRouterTest` (crossing becomes a left turn, flyover is not a junction, oneway forces a detour, dangling ends and tile seams join, profiles, slip-road forks, clipping), `PmtilesRoutingProviderTest` (routes across a tile seam in a generated archive, outside-region failure, offline place search), `RouteTrackerTest` (wide junction, out-and-back route, riding back along the route, arriving on a route that loops past the destination, no arrival at the start of a round trip, a loop that crosses its own route, a round trip whose first fix is nearer the return carriageway), the heading and median-gap U-turn tests in `OfflineRouterTest`, the Valhalla heading field in `ValhallaAndPersistenceTest`, `FallbackProvidersTest`, and a reroute revision test in `CoordinatorHudExtensionsTest`.
- Real map, against the emulator's recorded Google routes between Vandalur and Guindy, motorcycle profile:

| Trip | Offline route | Google route | Points within 40 m of Google | Time |
|---|---|---|---|---|
| Guindy to Vandalur | 21.2 km, 12 maneuvers | 21.1 km, 16 steps | 99.3% | 0.3 to 0.5 s cold on a laptop JVM, about 50 ms cached |
| Vandalur to Guindy | 23.4 km, 17 maneuvers | 23.6 km | 100% | same |

Before turn costs, the Vandalur to Guindy route left the recorded one for its last 1.8 km (up to 490 m away) by turning round on Vishnu Street and at the Maduvankarai Bridge median gap (90.9% within 40 m). Replaying the recorded track now needs one reroute, where it turns round past a junction near Marmalong Bridge, likely a turn restriction that the tiles do not carry; the return trip needs none. A second reroute on the Kathipara cloverleaf turned out to be the tracker rather than the route (see the pinned ride below).

- Live emulator ride along the recorded Vandalur to Guindy route: the route line matched the roads on the phone and the watch, and rerouting replaced the route with new revisions. It also showed three bugs, now fixed and covered by `RouteTrackerTest` and `OfflineRouterTest`: after a U-turn near Guindy the distance to the next turn grew while the app still showed the rider on route, because progress could slide back 60 m per fix; reroutes ignored the rider's direction, so near Kathipara each new route started behind the rider and was abandoned within seconds; and the recorded track ended 18 m from the destination without an arrival, because the rerouted route still looped round the block.
- Replaying the same recorded track at 1 fix per second through the engine, the real map and the reroute rules on the JVM: reroutes at Kathipara dropped from 5 to 2 with the heading, and both directions arrive at the destination.
- Emulator ride to a pin at the recorded route's end point (imported with Saved > Import GPX Waypoints), replayed at 4x through `adb emu geo fix`: the planned route matched the recording within 40 m for 99.4% of its length and ended 7 m from it, the only gap being a 160 m turn-round near Marmalong Bridge. The first ride arrived at the pin but also went off route and rerouted on the Kathipara cloverleaf, although every fix there was within 8 m of the route: where the loop crosses its own route, one fix matched the later pass 370 m ahead, and the fixes on the loop then fell behind the back window. The same replay at 1x and 2x showed the same fault. With the ahead-of-progress rule above, the repeat ride rerouted only at Marmalong and arrived at the pin.
- The same emulator playback was later sped up to about 76 mph. The app then trailed the GPS through the Guindy U-turn, because the route it had planned (from before the turn costs) turned round in different places from the recording. That is what led to the turn costs above.

## Limitations

- Banned turns are known only from RideHud's own regional packs built after December 2026, which carry a `restrictions` layer. Older packs and imported Protomaps files have none, so there a route can include a turn that is banned on the ground. Bans that depend on the time of day, or that run through a connecting road, are never known.
- Turn costs are the same everywhere; they do not yet favour left turns where traffic drives on the left, as in India.
- Instructions use `ref` when a road has no name, so some read like "SHU88" rather than a local street name.
- At most 1,600 tiles per trip: about 90 km in a straight line at zoom 15 and about 350 km at zoom 14. Beyond that the provider fails with "Destination is too far for offline routing". Bengaluru to Chennai (339 km) plans within a 128 MB heap, measured on a Mac JVM with an extract of the public Protomaps build; before, it failed on 256 MB. The routes stayed within 2% of the length found with every road loaded. The time on a phone has not been measured.
- No live traffic.
