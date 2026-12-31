# Group rides: choosing the meeting point

**Status: approved on 31 December 2026 and built.** The clickable design is [meeting-point-prototype.html](design/meeting-point-prototype.html). [The shared route](group-rides-route.md#meeting-point) says what a meeting point is and which places never become one.

## The problem

The page behind "Choose meeting point" had a search field and two lists, and no map. For a trip with only a destination and no saved places it was empty. The search looked near the destination, although a group meets near its start. Results were only names, so two places with the same name looked alike. One tap took a place without showing where it is.

## The page

From top to bottom:

1. The title and Back. Back changes nothing. It closes the search first.
2. The search field. It has no focus, so no keyboard opens.
3. The map, flat and with a fixed height of 30 percent of the page, so that it never moves under a finger. It shows the leader's own dot, the previewed route and the suggestions. A tap chooses the place under it, as when setting a regroup stop. A tap on a suggestion chooses that suggestion with its name.
4. A short help text and the list: the place chosen on the map or in the search, places on this trip, suggested public places, saved places. Each row has the name, the type with the area where they are known, and the distance from the leader. A place that would be in two lists is only in the first of them. A place tapped on the map counts as one of the list only within 30 m, because the pump across the road can have the same name.
5. A button that is always there. It is off until something is chosen and then reads "Meet at Hilltop Petrol", in at most two lines.

A tap on a row or on the map only checks the place and moves the pin. The button takes it, and the form plans the route as today. "Change" on the form opens the page with the current place checked. A place chosen on the map becomes the first row, the list scrolls up to it, and TalkBack reads it out.

The search covers the whole page, so the keyboard does not squeeze the map. A result goes back to the map as the checked place.

The map is left out when the list, with its help text and headings, would get less than 160 dp beside it. `meetingMapHeight` decides that from the size of the page and the text, without counting a warning, so that a tap never makes the map disappear. With text of normal size a screen of 360 x 740 dp keeps its map. The help text then does not mention the map. Everything can be done without it.

## What "near" means

The map, the suggestions and the search all use the same place, the first of these that is known: the start of the previewed route, the start of the trip, the leader's position, the destination. Distances in the rows are always from the leader and are left out without a position.

The map opens with an area of 5 x 2 km around that place. When the first suggestions arrive, it moves once so that they fit, unless the leader has already touched it or chosen something. After that it moves only to show a place that was chosen in the list or in the search and lies outside the view. "Change" opens it on the current place. A tap on the map, a new position and later suggestions never move it. A map that opens again, for example after the phone was turned, shows the chosen place.

The previewed route comes only from the card of the planned trip. A saved trip has none, and whatever else is on the main map is never used.

## Suggestions

Fuel stations, tea shops and places to eat, at most two of each, so up to six in one list. Two with the same name within 150 m count as one, and the next one follows. In the offline maps a tea shop is a place of the kind `cafe`, and a place to eat is a `restaurant` or `fast_food`. A shop that OpenStreetMap lists only as `shop=tea` is not in the offline maps.

- **With a previewed route:** places within 100 m of its first 15 km, in the order of the ride, under "Fuel, tea and food along your route".
- **Without one:** when the trip has no start of its own and the position is known, the nearest ones within 15 km, under "Fuel, tea and food near the start". A position that arrives later starts the search. A trip that starts at Home or where the leader was gets them around that start. Any other trip with a start has its meeting point already, and nothing is suggested around a far destination.
- **Left out:** places within 500 m of the leader, of the saved Home or of any place that was only the leader's position, because the nearest pump can hint at a home. They are left out before the two of each type are taken, so a street full of cafes at the leader's door does not hide the ones further on.
- **Never chosen in advance.** Two quick taps would otherwise send a place that nobody looked at.
- **While they load,** the heading and one row hold their place.
- Everything is computed on the phone from the offline maps. The leader's position and the previewed route are used only for this page and never become part of the trip.

## Home

Before, Home was left out of the saved places only. A trip to Home that is reversed starts there, and then the form offered "Meet at Home" by itself. A place within 150 m of the saved Home therefore counts as Home and is left out of the default, of the places on this trip and of the saved places, from the first moment the form is shown. When nothing is left, the form asks for a meeting point.

## Search

The search of the main map merges places with the same name into one. This page asks the offline maps directly (`AppContainer.placesOnPhone`) and shows them one by one, each with its type, area and distance from the leader. It gives at most 15, and leaves out a second one with the same name within 250 m. The distance that the search itself writes into its results is from the place searched around, so it is not shown. Maps without a list of places are still searched the old way, with names only.

## States

| State | What the page does |
|---|---|
| No offline map where suggestions would be, also when another region is installed | The usual rows to download maps and "Manage offline maps" stand where the suggestions would be, also for several regions and for one that is loading. When a map has arrived, the suggestions are looked up again. Saved places, search and the map stay. |
| No location | No dot and no distances. |
| Nothing found | "Nothing found in your offline maps", and the words stay. |
| Nothing to suggest | That part of the list is left out, and no map is offered for it. |
| Within 500 m of the leader, of Home or of a place that was only the leader's position | A warning above the button, for a place from any source. It can still be chosen, because the leader may already be there. |
| A place without an offline map | A line in its row. It can still be chosen, because the form then offers the download. |
| A tap where nothing has a name | The type, such as "Fuel station", or else the name of the road, or else "Dropped pin", which every rider sees in their own language. The area stands only in the leader's row. |

## Texts

"Choose where the group meets. RideHud does not use your home or the place where you are." on the form, because the trip no longer has to start where the leader is. On the page: "Tap the map or pick a public place below, not your home. Every rider you let in sees it.", "This is close to you or to your home. Choose it only if it is a public place.", "No offline map here. You can download it in the next step.", "Download the map of this area to see places here." and "Chosen place", over a place from the map or the search. Without the map the help text is "Choose a public place and not your home. Every rider you let in sees it." TalkBack calls the map "Map to choose the meeting point". The texts are in all 10 languages.

## Code

| File | What it does |
|---|---|
| [`MeetingPlaces`](../app/src/main/java/net/techbuz/ridehud/ui/group/MeetingPlaces.kt) | The state of the page, what is near, what is private, and which places are suggested |
| [`MeetingPointPage`](../app/src/main/java/net/techbuz/ridehud/ui/group/MeetingPointPage.kt) | The page |
| [`GroupRideViewModel`](../app/src/main/java/net/techbuz/ridehud/ui/group/GroupRideViewModel.kt) | Opens it, looks for places, and takes the one that is confirmed |
| [`MapLibreHudView`](../app/src/main/java/net/techbuz/ridehud/map/MapLibreHudView.kt) | `keepsView` is for a map to choose on: it never zooms by itself and leaves a place alone that it already shows |

## Council review

Gemini Neon and Claude Opus first proposed a page each, without seeing the other, and then scored this one. Both proposals had the map, the list and a button to confirm.

| Reviewer | Round 1 | Round 2 |
|---|---|---|
| Gemini Neon | 7/10 | 8/10 |
| Claude Opus | 7.5/10 | 8/10 |

Neither found a blocker in round 2, and both called it good enough to build. The rules they asked for in round 2 were added afterwards. Tea shops and places to eat came with the approval; the design had only fuel stations.
