# Group rides: the screens

This page describes what a rider sees of a group ride before and around the ride, and where it is in the code. It covers the second half of pull request 4 of [the plan](group-rides-plan.md#pull-requests-in-order). The approved design is [design/group-rides-prototype.html](design/group-rides-prototype.html), the states and functions below it are in [group-rides-connection.md](group-rides-connection.md), and the web page behind an invite link is in [group-rides-invite-page.md](group-rides-invite-page.md).

The feature is hidden. While the build switch `RIDEHUD_GROUP_RIDES_ENABLED` is off, and always in the FOSS build, the state is `NotAvailable`: no button, card, menu row or page of it exists, and the app does not claim the invite links.

## Parts

| Part | Task |
|---|---|
| [`GroupRideViewModel`](../app/src/main/java/net/techbuz/ridehud/ui/group/GroupRideViewModel.kt) | Holds the drafts and the open page, and calls `AppContainer.groupRides` |
| [`GroupUi`](../app/src/main/java/net/techbuz/ridehud/ui/group/GroupUi.kt) | Everything the pages show. `GroupUi.screen` decides which page it is. |
| [`GroupRideScreens`](../app/src/main/java/net/techbuz/ridehud/ui/group/GroupRideScreens.kt) | The pages. They take `GroupUi`, `GroupPhone` (units, lock, position, maps) and `GroupActions`, so tests and previews need no server. |
| [`GroupRideTexts`](../app/src/main/java/net/techbuz/ridehud/ui/group/GroupRideTexts.kt) | One sentence for each ending, failure and state of the connection |
| [`GroupDirections`](../app/src/main/java/net/techbuz/ridehud/navigation/GroupDirections.kt) | Tells the group what the directions on the shared route do: started, arrived, ended |
| [`GroupInviteActivity`](../app/src/main/java/net/techbuz/ridehud/GroupInviteActivity.kt) | Receives an invite link |

`RideHudApp` shows the pages over the whole app, because they are no part of a tab. Only the leave sheet lies over the page that is open.

## Create and invite

"Ride together" is on the card of a planned trip and on the page of a saved one. The form shows the ride name, the rider's own name, the meeting point, the stops, the destination with the length, and the consent. Nothing is sent before Create ride.

- **The meeting point** has a line of its own that asks the leader to check that it is not their home, and a Change button. The choices are the places of the trip, saved places, and a search in the offline maps. Home is left out of the saved places, and a place that is only where the leader was is never offered.
- **What is missing** stands where the route would be: maps to download, a meeting point, a place that is only where the leader was, a route that is too long, or no route. The route is planned again by itself when a map has arrived. A route from the basic planner can be shared, with a note that the leader should look it over.
- **The consent** says who sees what and for how long, and that nobody is watching the ride. It does not mention positions, because this phase has none.
- **Without the subscription** a page says that leading needs it, and offers the plans and the ordinary link to the trip instead. **Without an account** a page asks the rider to sign in and then comes back to the form.

When the server has created the ride, the invite page opens with a QR code, Send link, Copy link and Make a new link. ZXing calculates the code on the phone, and the app draws it in black on white in every theme. While the page is open, the recent apps list shows no picture of it.

## Join

1. The link opens `GroupInviteActivity`, which has no window. It puts the link into `AppContainer.incomingInvite` and opens `MainActivity` with an intent that does not contain it.
2. `GroupRideViewModel` waits until the stored ride has been read and then opens the invite. It works the same for an app that was closed and one that is open, and the safety notice of a first start comes first.
3. The page shows the ride name, the leader, the length, the free places and the consent. Ask to join leads to the waiting page with Cancel request, and from there to the group page once the leader has let the rider in.

If the rider has to sign in, the page says so and is there again afterwards. An invite to the ride the phone is in opens that ride. An invite to another ride changes nothing and offers Open my ride. Every other reason has its own sentence.

**Where the link can go.** The link is kept only in memory. No page saves a name, a place or the link in saved instance state, `toString()` of the classes that hold them says nothing about them, and a copied link is marked as sensitive. If Android ends the app before the rider has asked to join, the rider opens the link again. Outside the app's control are the browser history when the link opens in a browser, the app the link was sent with, and what Android itself notes about a link that is opened.

## The group page

The same page serves the lobby and the ride. It opens from the card on the map and, during directions, from Riders in the ride menu. It shows the riders with role and state. Riders who left are listed apart.

| Who | Can do |
|---|---|
| Leader | Let in or decline requests, remove, make or take back the sweep, hand over, invite, start the ride, end it for everyone |
| Any rider | Directions to the meeting point before the start, Start riding after it, leave |
| Any rider, after `takeOverAtMs` | Lead the ride. Before that time the page names it. The server also decides who may: the sweep first. |

Removing, handing over, starting, ending for everyone and a new link ask first and say what really happens. The page also shows no signal, an expired sign-in, the ride being open on another phone, the server switch, something not yet sent, a missing key and a refused command.

## Directions

Start riding starts the ordinary directions on the shared route from the visible page, after the same location permission as every ride. `NavigationRoute.groupRouteId` marks the route. It survives a reroute and a restart, and `NavigationService` tells `GroupDirections` what happens:

| What happens | For the group |
|---|---|
| Directions on the shared route start or resume | `reportStarted` |
| They arrive | `reportArrived`. End ride in the 30 seconds after arriving is an arrival too. |
| End ride, in the app, the notification, on the lock screen or the watch | The rider leaves the group. A leader hands over. |
| The rider ends them to plan another place, or the location permission is gone | Nothing. The rider stays in the group and can start again. |

**A limit until phase 2.** The question in the app says that End ride also leaves the group. The buttons in the notification, on the lock screen and on the watch do the same without saying so, because the plan gives the notification its group text in phase 2. Directions to the meeting point are ordinary directions and do nothing to the group.

A shared route keeps the ride style it was planned with, also for a guest without RideHud Pro.

## While moving

At 8 km/h or more, with Lock controls while riding on, the group pages show no list, name, field or code, only Close, I'm a passenger and Leave group. The leave sheet names nobody. Passenger mode opens the pages as it does for other controls. Lead the ride and End the ride for everyone need a rider who has stopped, also in passenger mode.

An ending is one line while directions run, and its page follows when they have ended. A rider who leaves gets one line and no page.

## Texts

All texts are in `strings_group.xml` in the 10 languages. They say what the phone knows and never why, and promise no help. `GroupRideTextsTest` fails when an ending or a failure has no sentence of its own, and when an English text mentions positions or help.

## Tests

| Test | What it checks |
|---|---|
| `GroupRideViewModelTest` | Creating, joining, leading, leaving and every way back, against the fake server |
| `GroupRideScreensTest` | The pages as leader and rider, the lock while moving, TalkBack labels, that a decoder reads the QR code in both themes, and that nothing personal is saved or printed |
| `GroupDirectionsTest`, `NavigationServiceTest` | What the directions tell the group |
| `GroupInviteActivityTest` | The link, and that only the Play build with the switch on claims it. Run it once more with `-PRIDEHUD_GROUP_RIDES_ENABLED=true`. |
| `TextFitTest` | Every page in 10 languages at 360 dp, also with large text. The samples are in `GroupSamples`. |

Not tried yet: a real server, a phone, TalkBack itself, and a camera that reads the code from a screen.
