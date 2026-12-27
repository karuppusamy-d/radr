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
