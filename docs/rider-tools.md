# Rider tools

Small features that help before, during and after a ride. All of them are free, keep their data on the phone and make no network request. Trip templates have their own page: [trip-templates.md](trip-templates.md). The Nearby buttons for water and repairs are in [offline-routing-and-search.md](offline-routing-and-search.md#nearby-buttons).

## Test helmet audio

Settings > Navigation has a "Test helmet audio" row under Helmet Voice TTS. Play speaks one sample direction ("In 300 meters, turn right.") in the app language and the rider's units.

- **Same path as a ride**: `HelmetAudioTest` uses its own short-lived `VoiceGuidanceController`, so the sample has the same audio routing, ducking and voice as real directions. It releases audio focus and the speech engine as soon as the sample ends.
- **Problems are named**: no speech engine, an engine that does not answer within 5 seconds, a failed utterance, or no voice for the app language or English all end in the same clear message. When only English is available, the row says that the sample was spoken in English, because a ride does the same.
- **Parked only**: it is refused during a ride or while moving, and starting a ride or leaving the screen ends it, so it never speaks over the voice of a ride.
- **Package visibility**: from Android 11 on, an app only sees speech engines when its manifest declares `android.intent.action.TTS_SERVICE` under `queries`. The manifest does, which matters for the voice during a ride as well.

## Where am I

A "Where am I" button at the end of the shortcut row on Explore, and a row in the ride menu, open a card with the rider's coordinates, the accuracy of the fix and how old it is.

- **Nothing is sent by itself**: the card reads the position the app already has. Send opens the Android share menu and Copy uses the clipboard; both use the same text, with coordinates, accuracy, the time of the fix and a map link.
- **Old positions are labeled**: a fix older than 30 seconds, the same limit the riding lock uses, shows a warning. The age on the card keeps counting while it is open.
- **Accuracy is rounded up**, and an accuracy the phone does not report is called unknown instead of 0 m.
- **Riding lock**: the row in the ride menu is locked while moving, and an open card closes when the lock engages, like the other sheets on the map.

## Reverse a trip

A planned trip has a "Reverse the trip" button under Start and Add stop. It swaps the start and the destination, turns the order of the stops around and plans a new route with the same vehicle, ride style and things to avoid. The old line is never turned around, because one-way roads and turn restrictions differ by direction.

- **Known start only**: the button works once the app knows where the trip starts, which is a shared or saved start, or the position the route was planned from. Without a position it stays disabled. A start without a name becomes "Starting point".
- **Undo**: the message that follows has Undo, which brings back the earlier trip without a new request.
- **Starting it**: the reversed trip begins at the old destination. When the rider presses Start somewhere else, the route is planned again from where they are, as for a shared trip.
- **Cost**: like any other change to a trip, this plans one route and counts as one online request where the plan has a limit.

## Monthly recap

Saved > Ride Log has a "Monthly recap" row. It shows the distance, the number of rides and the elapsed time of one month, for all rides and split into motorcycle and bicycle. The arrows move from the month of the first logged ride to the current one.

- **Source**: only the ride log on the phone. A ride counts for the month it started in, in the time zone of the phone. Replays are never logged, and a deleted ride leaves the totals.
- **Elapsed time** runs from the start to the end of each ride, stops included, because that is what the log records. The page says so.
- **Missing rides**: the log keeps the last 200 rides. `RideLogStore` records the start of the newest ride it had to drop, and the recap warns for that month and earlier ones. A full log written before this field existed is treated as if its oldest month could be incomplete.

## Ride journal

Every ride in Saved > Ride Log opens a journal page for notes and tags. Once a ride has a tag, a row of chips above the list filters past rides by it, the most used tag first.

- **Stored with the ride**: `RideLogEntry` has `note` and `tags`, so they are deleted together with the ride. Deleting a ride that has any asks first. Older logs load without them. They stay on the phone and are never written to a GPX export.
- **Tags**: up to 10 per ride and 24 characters each. A leading `#` and extra spaces are removed, and upper and lower case make no difference. A tag still in the text field is saved too. Notes hold up to 2000 characters.
- **Leaving**: a page with unsaved changes asks before it closes, and looking at another tab keeps them (`JournalDraft`).
- **Riding lock**: while moving on a ride no journal opens. One that is already open stays readable, but its fields and Save are locked. A ride cannot be deleted either, because its notes would go with it.

## Packing lists

Saved > Trips has three packing lists: cycling, commuting and touring. Each starts with a short set of suggestions that the rider can tick, rename, delete or add to. "Uncheck all" prepares a list for the next ride, and "Reset list" brings back the original items after a question.

- **Storage**: `PackingListStore` writes `packing_lists.json` and holds only the lists the rider changed. Suggested items are stored by name of the suggestion, so they follow the app language until they are renamed.
- **Limits**: 100 items per list and 60 characters per item.
- **Riding lock**: while moving on a ride no list opens. One that is already open stays readable, but nothing on it can be changed.

## Data on the phone

The ride journal is part of `ride_log.json`; packing lists have `packing_lists.json`, and [trip templates](trip-templates.md) have `trip_templates.json`. All of these are in the private storage of the app and are never uploaded by RideHud. Android's own backup covers them like the existing ride log and saved places, when the rider has it switched on.
