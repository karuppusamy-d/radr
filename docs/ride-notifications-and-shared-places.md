# Ride Notifications, Lock Screen and Shared Places

How a ride shows outside the app, and how places from other apps get in. Sending places and trips out is in [map-controls-revamp.md](map-controls-revamp.md#sharing).

## Ride notification

- `NavNotificationFormatter` turns each tick into a `NavNotificationContent` (title, road, trip summary, status bar chip, icon, progress). It is plain Kotlin, so the wording is unit tested. `RideNotifications` builds the Android notification from it.
- `NavNotificationGate` posts only when that content changes. After the rider dismisses the notification it stays away until the next turn or ride state, and it is not promoted again for that ride.
- On Android 16 and later the notification asks to be a Live Update. That rules out custom layouts, so the map cannot be drawn inside it.
- Samsung shows a Live Update in its Now Bar only for apps on its own list. Until RideHud is on it, riders have to turn on Developer options > Live notifications for all apps; with that on, the ride shows there, checked on a Galaxy phone on 2026-12-25.
- Rides use the `ridehud_ride` channel at normal importance with sound and vibration off. Android 17 hides low-importance notifications from the lock screen by default, checked on an emulator. The watch-only map stays on the older low-importance channel `ridehud_navigation`.
- The ride notification is visible on a locked phone, so it never names the destination, even when a router uses that name for an unnamed road. The arrival notification names it only where the phone allows private content.
- While a rider shares their position with a group, the notification says so, has the button Leave group and shows no progress bar ([group-rides-positions.md](group-rides-positions.md#the-notification-while-sharing)).
- The watch app shows the ride itself. The phone tags its notifications with `RIDE_NOTIFICATION_BRIDGE_TAG` and the watch app excludes that tag, so a Wear OS 7 watch should not show the same ride twice. If the watch's system service for this is missing, the watch app still starts and the notification may show twice.
- Thirty seconds after arriving the ride ends by itself, which stops the GPS. Parking, walking away or losing GPS does not stop that countdown; riding on past the destination does (`ArrivalPolicy`), and the ride never ends while the rider is still moving at 8 km/h or more. Until then the phone and the watch both keep showing the arrival. Riding on raises the route revision, because the watch treats an arrival as final for its revision.
- `NavigationService` starts, changes and ends rides on the main thread, and every delayed stop names the ride it belongs to (`RideSlot`), so a finished ride cannot end the one that replaced it.

## Screen and lock screen

Both switches are in Settings > Navigation & Rider.

| Setting | Default | Effect |
|---|---|---|
| Keep Screen On | On | The phone does not sleep during a ride while RideHud is open. Above the lock screen this needs the phone to be in the open, not in a pocket |
| Show Ride on Lock Screen | On | If RideHud was open when the phone was locked, waking it shows the ride above the lock screen |

- `RideLockScreenController` allows `MainActivity` above the lock screen only while a ride runs and the setting is on. While the phone is locked, `MainActivity` composes `LockedRideScreen` instead of the app: map, next turn, speed, remaining distance, arrival time, Unlock and End Ride. Saved places, search, account and the destination name are not there.
- End Ride needs a second step, because the screen stays on and one stray touch in a pocket would end the ride: a second tap above the lock screen, and a sheet with End ride and Keep riding in the open app.
- Android keeps the permission to show above the lock screen when the app crashes or the phone rotates. A new controller therefore treats a locked phone as locked until the ride and the setting are known.
- Android does not always tell an activity in front that the phone was locked or unlocked, so the controller also checks twice a second while RideHud is on screen and a ride may show above the lock screen. It checks right before showing the content again and every 50 ms for the first second after that, because some phones report their lock late.
- The activity content is hidden when the screen turns off and shown again after the first new frame, so the full app cannot flash above the lock screen. Open dialogs, sheets and menus are separate windows, so they are hidden in the same step.
- Above the lock screen the proximity sensor decides (`PocketSensor.kt`). With nothing in front of it the screen stays on, as on a handlebar. Once it has been covered for five seconds the phone's own timeout applies, so a message that wakes a phone in a pocket does not leave the map lit. The timeout also applies on phones without that sensor, and when a case, a mount or water covers it.
- Android has no public way to draw a map on the always-on display, and full-screen intents are reserved for calls and alarms.

## Shared places

`ShareReceiverActivity` accepts shared text, `geo:` links, `google.navigation:` links and GPX files. `SharedLocationParser` reads them on the phone without any network request, and the result waits in `AppContainer.incomingLocation` until the rider can look at it.

| Input | Result |
|---|---|
| `geo:` links (Telegram, Element and others) | The place |
| Map links with written coordinates: Google, Apple, OpenStreetMap, OsmAnd, Waze (WhatsApp and Signal send a Google one) | The place, and the start and stops when a directions link gives them as coordinates |
| Coordinates with at least four decimals in a message, or pasted into search | The place |
| A name or address, with or without a link | A search of the downloaded maps, for the rider to pick from |
| A GPX file, sent to RideHud or opened with it | A question: plan a route through its places, or save them |
| Only a short link such as `maps.app.goo.gl` | An explanation of what to copy instead |

- Opening a shared place plans a route at once, unless that would use one of the rider's free online requests: a signed-in rider without the subscription, whose limit for the month is not used up. RideHud then asks first, because another app or a web page may have sent the place. `OnlineTrial` learns that the limit is used up from the server's `X-RideHud-Quota-*` headers and keeps that until the limit resets. When it does not know, RideHud asks. A shared name is only looked up in the downloaded maps, so it opens without asking.
- A share never starts, changes or ends a ride by itself. During a ride it asks first; a shared name only opens a search, and the ride goes on until the rider picks a result. While controls are locked during a moving ride (navigating at 8 km/h or more with Lock Controls While Riding on and passenger mode off), the share waits until the rider stops or confirms "I'm a passenger", which opens it straight away. Without a ride (including free roam), or when Lock Controls While Riding is off, shares open at once at any speed. After 30 seconds without a new GPS fix, as in a car park, the ride's last speed no longer counts, which lifts the riding lock.
- A stop that a directions link only names is left out, because RideHud has no coordinates for it, and the rider is told.
- A live ride needs the rider near its first point. If a shared start is more than 200 m away, Start first plans the route again from where the rider is. A GPS fix older than 30 seconds does not count, so RideHud asks the rider to try again.
- All input is untrusted: it is cut to 4 KB, coordinates are range checked, links must match a known host exactly, and control and text-direction characters are removed from names.

### GPX files

- Chat and file apps often send a GPX file as XML or as unknown data, so RideHud is offered for those types too and says so when the file is not GPX. File managers can also use a type of their own or none, so when opening a file RideHud goes by a name ending in `.gpx` as well. The file is read at once, because the permission to read it may not last; during a locked moving ride the question waits until the rider stops or confirms being a passenger.
- **Plan route** visits the points of the file's route, or its waypoints when it has neither a route nor a track, in file order. The first one is left out when the rider is already within 200 m of it.
- RideHud always picks its own roads. A recorded track, or a list of more than nine places, cannot be followed exactly, so the question says that RideHud only plans a route to its end.
- **Save places** does the same as Saved > Import GPX Waypoints. It never replaces places already saved; when the list of 500 is full, the rest are left out and the message says so.

A GPX file that arrives while Battery Saver Ride View is showing closes that view once the rider has stopped, so the question can be read.

### Why short links are not opened

A short link can only be resolved by asking Google. Google's Maps terms do not allow using "any part of Google Maps with other people's products or services for or in connection with real-time navigation" (https://maps.google.com/help/terms_maps/, section 2, read 2026-12-25). Whether that covers a place the rider shares is unclear, so RideHud does not contact Google. It also does not read the data block or the `@` map position in full Google links. Google's official APIs cannot be used with a non-Google map.
