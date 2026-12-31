# Group rides: the screens

This page describes what a rider sees of a group ride before and around the ride, and where it is in the code. It covers the second half of pull request 4 of [the plan](group-rides-plan.md#pull-requests-in-order). Regroup stops, the check-in and the line while riding are in [group-rides-regroup.md](group-rides-regroup.md). The approved design is [design/group-rides-prototype.html](design/group-rides-prototype.html), the states and functions below it are in [group-rides-connection.md](group-rides-connection.md), and the web page behind an invite link is in [group-rides-invite-page.md](group-rides-invite-page.md).

The feature is hidden. While the build switch `RIDEHUD_GROUP_RIDES_ENABLED` is off, and always in the FOSS build, the state is `NotAvailable`: no button, card, menu row or page of it exists, and the app does not claim the invite links.

## Parts

| Part | Task |
|---|---|
| [`GroupRideViewModel`](../app/src/main/java/net/techbuz/ridehud/ui/group/GroupRideViewModel.kt) | Holds the drafts and the open page, and calls `AppContainer.groupRides` |
| [`GroupUi`](../app/src/main/java/net/techbuz/ridehud/ui/group/GroupUi.kt) | Everything the pages show. `GroupUi.screen` decides which page it is. |
| [`GroupRideScreens`](../app/src/main/java/net/techbuz/ridehud/ui/group/GroupRideScreens.kt) | The pages. They take `GroupUi`, `GroupPhone` (units, lock, position, maps) and `GroupActions`, so tests and previews need no server. |
| [`RegroupScreens`](../app/src/main/java/net/techbuz/ridehud/ui/group/RegroupScreens.kt), [`GroupLine`](../app/src/main/java/net/techbuz/ridehud/ui/group/GroupLine.kt) | Regroup stops, the check-in, and the line under the turn card |
| [`RiderHalt`](../app/src/main/java/net/techbuz/ridehud/ui/group/RiderHalt.kt) | Decides when a rider has really stopped |
| [`BlockedRidersSheet`](../app/src/main/java/net/techbuz/ridehud/ui/group/BlockedRidersSheet.kt) | The list of blocked riders, on the page of the account |
| [`GroupRideTexts`](../app/src/main/java/net/techbuz/ridehud/ui/group/GroupRideTexts.kt) | One sentence for each ending, failure and state of the connection |
| [`GroupDirections`](../app/src/main/java/net/techbuz/ridehud/navigation/GroupDirections.kt) | Tells the group what the directions on the shared route do: started, arrived, ended |
| [`GroupInviteActivity`](../app/src/main/java/net/techbuz/ridehud/GroupInviteActivity.kt) | Receives an invite link |

`RideHudApp` shows the pages over the whole app, because they are no part of a tab. Only the leave sheet lies over the page that is open.

## Create and invite

"Ride together" is on the card of a planned trip and on the page of a saved one. The form shows the ride name, the rider's own name, the meeting point, the stops, the destination with the length, and the consent. Nothing is sent before Create ride.

- **The meeting point** has a line of its own that says how far it is from the rider, asks the leader to check that it is not their home, and has a Change button. It opens [a page with a map, suggested public places, the places of the trip, saved places and a search](group-rides-meeting-point.md). Home and a place that is only where the leader was are never offered.
- **What is missing** stands where the route would be: maps to download, a meeting point, a place that is only where the leader was, a route that is too long, or no route. The route is planned again by itself when a map has arrived. A route from the basic planner can be shared, with a note that the leader should look it over.
- **See the route** shows the planned route on the map of the app, only to look at: a pin at the meeting point, the letters of the stops and the destination. The list below it takes the height it needs, at most half of the page, and the map gets the rest. `RideHudApp` hands the map in as `routeMap`, so the pages, their tests and the pictures need none.
- **The consent** says who sees what and for how long, and that nobody is watching the ride. It mentions positions only when this phone asks for them, see [group-rides-positions.md](group-rides-positions.md#consent).
- **The terms of use** have a link in the consent, and before the first ride a box to tick. See [Terms of use](#terms-of-use).
- **Without the subscription** a page says that leading needs it, and offers the plans, and the ordinary link to the trip unless the trip ends where the leader was. **Without an account** a page asks the rider to sign in and then comes back to the form. Manage maps comes back to it as well, with everything that was typed.
- **A refusal** goes back to the form with its reason, also when it comes later and the page is closed. An expired sign-in and a missing subscription have their button there.

When the server has created the ride, the invite page opens with a QR code, Send link, Copy link, Make a new link and Open my ride. ZXing calculates the code on the phone, and the app draws it in black on white in every theme. While the page is open, the recent apps list shows no picture of it.

## Join

1. The link opens `GroupInviteActivity`, which has no window. It takes only `https` links of the invite address, because any app can start it. It puts the link into `AppContainer.incomingInvite` and opens `MainActivity` with an intent that does not contain it.
2. `GroupRideViewModel` waits until the stored ride has been read and then opens the invite. It works the same for an app that was closed and one that is open, and the safety notice of a first start comes first.
3. The page shows the ride name, the leader, the length, the free places and the consent. Ask to join leads to the waiting page with Cancel request, and from there to the group page once the leader has let the rider in.

If the rider has to sign in, the page says so and is there again afterwards. An invite to the ride the phone is in opens that ride. An invite to another ride changes nothing and offers Open my ride. The phone knows both by itself, so they are said without a signal. Every other reason has its own sentence. Back on an invite drops only the invite and shows the form that was open before it. A request that is cancelled before it could be sent leaves nothing behind.

**Where the link can go.** The link is kept only in memory. No page saves a name, a place or the link in saved instance state, `toString()` of the classes that hold them says nothing about them, and a copied link is marked as sensitive. If Android ends the app before the rider has asked to join, the rider opens the link again. Outside the app's control are the browser history when the link opens in a browser, the app the link was sent with, and what Android itself notes about a link that is opened.

## The group page

The same page serves the lobby and the ride. It opens from the card on the map and, during directions, from Riders in the ride menu. It shows the riders with role and state, and in a ride with live positions [where each of them is](group-rides-positions.md#the-rider-list-and-the-details). Riders who left are listed apart.

| Who | Can do |
|---|---|
| Leader | Let in or decline requests, remove, make or take back the sweep, hand over, invite, start the ride, set and clear regroup stops, end it for everyone. [Report or block](#report-and-block) a waiting guest. |
| Any rider | Directions to the meeting point before the start, Start riding after it, check in at a regroup stop, leave. Open the details of another rider, also of one who has left, to [report or block](#report-and-block) them, and with live positions to see where they are. |
| Any rider, after `takeOverAtMs` | Lead the ride. Before that time the page names it. The server also decides who may: the sweep first. |

Removing, handing over, starting, ending for everyone, a new link and cancelling a request ask first and say what really happens. A question closes by itself when it no longer fits: the leader sets off or loses the lead, the ride starts, the rider is gone, or nobody else is left.

The buttons of the leader are off while a command is being sent. A command that was not done says so on the page, or in one line on the map when the page is closed.

The leave sheet has one first choice, to leave and keep the directions. The ways that end something are in the error colour, and in the ride menu Leave group is the first row. The page also shows no signal, an expired sign-in, the ride being open on another phone, the server switch, something not yet sent, a missing key and a refused command.

## Terms of use

The page is [`web/terms/index.html`](../web/terms/index.html), served at `https://ridehud.techbuz.net/terms` by the [invite page Worker](group-rides-invite-page.md). It says in short words what is not allowed in names and in a ride, what happens after a report, and that a group ride is no safety service. It is separate from the privacy policy, and each links to the other.

The forms for creating and for joining link to it. Until it is accepted on this phone they also have a second box, "I accept the terms of use", and their button is off without it. Ticking the box stores nothing. Create ride or Ask to join stores the version of the terms (`RideHudPreferencesRepository.acceptGroupTerms`), and after that the box is gone from both forms. It is stored per phone and not per account, so another phone asks again.

**When the terms change** in a way that riders must accept, raise `GROUP_TERMS_VERSION` and the date on the page. Every rider is then asked once more, before their next ride.

## Report and block

The sheet of another rider ends with two rows, for every rider and in every kind of ride. Google Play asks for both and wants them clearly apart, so each does only what its name says: a report blocks nobody, and a block reports nobody. Neither tells the other rider.

- **Report rider** opens an email to support in the rider's own email app (`reportRider` in [`ShareOut.kt`](../app/src/main/java/net/techbuz/ridehud/ui/ShareOut.kt)). It asks what happened and names the rider, the ID of the ride with the rider's number in it, and the version of the app. The rider can change everything before sending it. The server never learns names, so only the ride and the number lead to an account, and only while the ride exists. Without an email app the address is shown.
- **Block rider** asks first and needs a signal. From then on the two are never let into the same group ride, [whichever of them comes second](group-rides-server.md#blocking). What it means in this ride is one more sentence in the question. When a leader blocks, the phone also removes the rider or declines the guest, under the new number if they left and came back. Afterwards the leader has no row to report them from, so the question says to report first, and so does the one for removing. For everyone else nothing changes in this ride, and a note on the page says so and offers Leave group.

A leader who lets in a guest who is blocked by a rider, or has blocked one, hears that the guest cannot be in the ride with one of the riders. It does not say which one.

A rider who left and came back also has an old row under the riders who left. The phone cannot tell that it is their own, so it offers both there too, and the server refuses to block oneself.

**The list of blocked riders** is in the settings, on the page of the account, because blocks belong to the account and not to a ride. Unblock asks first, because a rider can block somebody only while they are in a ride together. The names are only on the phone that blocked, so another phone shows a date and "Rider without a name". An invite to a ride with somebody blocked says so and leads to that page. Who was blocked reads that the ride is gone.

## Directions

Start riding starts the ordinary directions on the shared route from the visible page, after the same location permission as every ride. `NavigationRoute.groupRouteId` marks the route. It survives a reroute and a restart. A rider who leaves the shared line is led [back to the group](group-rides-regroup.md#directions), and `NavigationService` tells `GroupDirections` what happens:

| What happens | For the group |
|---|---|
| Directions on the shared route start or resume | `reportStarted`, unless the group knows it already |
| They arrive | `reportArrived`. Ending them in the 30 seconds after arriving is an arrival too, whether with End ride or to plan another place. |
| Leave group and end directions | The app leaves the group itself and then ends the directions, so it also works after arriving |
| End ride, in the app, the notification, on the lock screen or the watch | The rider leaves the group. A leader hands over. |
| Leave group in the notification, which is there only while sharing | The rider leaves the group and the directions go on. |
| The rider ends them to plan another place, or the location permission is gone | Nothing. The rider stays in the group and can start again. |

**End ride says that it also leaves the group** in the question in the app and in the second step on the lock screen, and in the notification while this rider [shares their position](group-rides-positions.md#the-notification-while-sharing). The button in the notification of a rider who shares nothing and the one on the watch do the same without saying so. The watch would need a new field in the protocol. Directions to the meeting point are ordinary directions and do nothing to the group.

A shared route keeps the ride style it was planned with, also for a guest without RideHud Pro.

## While moving

Nothing of the group covers the map of a rider who sets off, and nothing opens by itself over it. `RideHudApp` tells `GroupRideViewModel.onMotion` how the rider moves, and two rules follow from it:

- **The lock** closes an open page at once. It is the lock of all controls: 8 km/h or more, with the setting Lock controls while riding and without a passenger.
- **A halt** opens what waits. [`RiderHalt`](../app/src/main/java/net/techbuz/ridehud/ui/group/RiderHalt.kt) calls it a halt after 5 seconds at 2 km/h or less without a break. Between that and 8 km/h nothing opens by itself and nothing closes. A phone that has not moved yet, or never had a position, is at a halt from the start, so an invite link opens its page without a wait.

| What happens | While not at a halt | At the next halt |
|---|---|---|
| The lock comes while a page is open | The page closes. A form or an invite leaves one line. | The form, the invite or the ending opens again as it was. The group page does not. |
| An invite link is opened | One line, as for a shared place. For a passenger, or with the lock switched off, the invite opens at once. | The invite opens |
| The ride ends, or the server refuses a ride or request | One line, also without the lock and without directions. A page that is open and not locked shows it. | Its page or the form with the reason opens |
| The rider leaves | One line | Nothing |

**Once and not at every traffic light.** An invite, a form or an ending opens by itself at one halt only. When the rider sets off again it closes without a line, is not dismissed, and from then on waits on the card of the map and in the ride menu until the rider taps it. A new invite, a new refusal and a new ending are news and may open once themselves.

**Without a position.** After 30 seconds without one, such as in a tunnel, the directions report a speed of 0 and the state `GPS_UNAVAILABLE`, and the last position of the phone is too old to count. `riderSpeedKmh` therefore reads it as unknown. During directions unknown is never a halt. Without directions it changes nothing: a rider who had stopped stays at a halt, and one who was moving is not at one before the next position. A position that is off by more than 100 m counts as unknown too, because Android reports a speed of 0 for positions without a speed.

**While the app is hidden** nothing opens, or a page could use up its one opening behind a dark screen. `RiderMotionEffect` tells the view model when the window is gone. When the rider comes back, 5 seconds pass before anything opens by itself, because the first speed the app has then can be the old one. During directions they need a halt too. An invite that the rider has just tapped does not wait for them at home. A page that the rider opened and closed at home counts as waiting, so it opens once more after a visit to another app.

A rider who is in the settings on the way from a group page hears nothing and keeps that page. The group page closes when they come back while locked.

The card on the map says that an invite or a form is waiting. During directions the same words stand in the ride menu, where the row says Riders only in a ride. A rider who opens a group page while it is locked sees no list, name, field or code, only Close, I'm a passenger and Leave group. Close leaves the group pages in one tap and dismisses nothing. The leave sheet works at any speed and names nobody. Lead the ride and End the ride for everyone need a rider who has stopped, also in passenger mode.

## Texts

All texts are in `strings_group.xml` in the 10 languages. They say what the phone knows and never why, and promise no help. `GroupRideTextsTest` fails when an ending or a failure has no sentence of its own, when an English text promises help, says why a rider is silent, or mentions positions without being one of the `group_live_` texts, which only riders with live positions see.

## Tests

| Test | What it checks |
|---|---|
| `GroupRideViewModelTest` | Creating, joining, leading, leaving and every way back, what waits while moving, and late refusals, against the fake server |
| `RiderHaltTest` | What counts as a halt, with speeds and times, and what the speed reads without a position |
| `GroupRideScreensTest` | The pages as leader and rider, the terms and the consent, report and block, the lock while moving, TalkBack labels, that a decoder reads the QR code in both themes, and that nothing personal is saved or printed |
| `ReportRiderTest`, `GroupTermsTest` | The email to support, and that new terms are asked for again |
| `GroupDirectionsTest`, `NavigationServiceTest` | What the directions tell the group |
| `GroupOnMapTest` | Leave group and what waits in the ride menu, and Resume for a shared route after a restart |
| `GroupInviteActivityTest` | The link, and that only the Play build with the switch on claims it. CI runs it once more with `-PRIDEHUD_GROUP_RIDES_ENABLED=true`. |
| `TextFitTest` | Every page in 10 languages at 360 dp, also with large text. The samples are in `GroupSamples`. |

Not tried yet: a real server, a phone, the map with the planned route, TalkBack itself, and a camera that reads the code from a screen.
