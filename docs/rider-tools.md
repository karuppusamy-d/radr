# Rider tools

Small features that help before, during and after a ride. All of them are free, keep their data on the phone and make no network request. Trip templates have their own page: [trip-templates.md](trip-templates.md). The Nearby buttons for water and repairs are in [offline-routing-and-search.md](offline-routing-and-search.md#nearby-buttons).

## Test helmet audio

Settings > Navigation has a "Test helmet audio" row under Helmet Voice TTS. Play speaks one sample direction ("In 300 meters, turn right.") in the app language and the rider's units.

- **Same path as a ride**: `HelmetAudioTest` uses its own short-lived `VoiceGuidanceController`, so the sample has the same audio routing, ducking and voice as real directions. It releases audio focus and the speech engine as soon as the sample ends.
- **Problems are named**: no speech engine, an engine that does not answer within 5 seconds, a failed utterance, or no voice for the app language or English all end in the same clear message. When only English is available, the row says that the sample was spoken in English, because a ride does the same.
- **Parked only**: it is refused during a ride or while moving, and starting a ride or leaving the screen ends it, so it never speaks over the voice of a ride.
- **Package visibility**: from Android 11 on, an app only sees speech engines when its manifest declares `android.intent.action.TTS_SERVICE` under `queries`. The manifest does, which matters for the voice during a ride as well.
