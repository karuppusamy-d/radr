# Watch Ride Screen

What the watch screen does during a ride: when it is awake, what it shows in always-on, and when its menus are locked. The mockup is section 6 of [design/battery-saver-ride-view.html](design/battery-saver-ride-view.html).

## Screen on rides

`Screen on rides` replaces the old `Keep screen on` switch, in the ride controls and in Preferences on the watch. It is stored on the watch only.

| Choice | What it does |
|---|---|
| Always on (default) | Awake for the whole ride, as `Keep screen on` did |
| Wake for turns | Rests in always-on between turns and lights up for them |
| Watch decides | Follows the watch's own screen timeout, as `Keep screen on` switched off did |

A saved `Keep screen on` choice carries over: on becomes Always on, off becomes Watch decides.

## Wake for turns

| Event | Wakes | Back to always-on |
|---|---|---|
| Turn ahead | 180-450 m before on a motorcycle, 100-220 m on a bicycle, by speed (`TurnLead`, shared with the phone's dim view) | 5 s after the turn, unless the next one is already close |
| Arriving | 200 m before | 5 s after arriving |
| Off route or rerouting | At once | 5 s after being back on a route |
| GPS or phone connection lost | At once, one time | After 5 s; the always-on screen then names the problem |

- `WatchTurnWake` holds these rules. Braking or waiting just before a turn keeps the screen on, and a turn stays near until the rider is 50 m farther away than where it woke.
- A window flag cannot light the screen from always-on, so `TurnScreenLock` uses a `SCREEN_BRIGHT_WAKE_LOCK` with `ACQUIRE_CAUSES_WAKEUP`. It is taken once per turn, so covering the screen with a palm keeps it dark until the next turn. A rider who stops for longer than 10 minutes gets the watch's own timeout back; the hold is renewed only while they ride, so riding on beside the same turn lights the screen again.
- After a very short wake, the watch may stay on until its own screen timeout.
- With Always On Display switched off, the screen goes fully dark between turns and still wakes for them. If the rider has left RideHud for the watch face or another app, nothing wakes. When Wear OS itself returns to the watch face while the screen is dark, the next turn lights it once, and `HudPresence` then stops the wakes until RideHud is opened again.

## Always-on looks

- **Chase Radar 2D and 3D:** the route as a thick line, the roads that meet it as short fading stubs, and the next turn with its distance and a progress arc at the bottom. The map is flat for both styles. `RouteBranches` finds the stubs in the road corridor the phone already sends; footpaths and roads that only run alongside are left out.
- **Turn HUD:** the clock, the next turn, its distance and the road name.
- When GPS or the phone is lost, the rider is off route, or the ride service is paused, a short notice replaces the turn and distance, so old guidance never passes for live.
- The picture moves by up to 3 dp every minute, so nothing stays on the same OLED pixels for a whole ride.
- Wear OS may redraw an always-on screen as rarely as once a minute, so the distance there can be old.

## Menus while moving

From 8 km/h (`SidecarConstants.MOTION_LOCK_SPEED_KMH`, the same limit as the phone's search lock), the ride controls, Preferences and the theme switcher do not open, and close if they were open. Tapping the screen shows "Stop to open the menu". The theme button on the Turn HUD and the Preferences button on the free-roam screen are hidden too. The Turn HUD's Stop button stays, with its confirmation; for Chase Radar, end a ride while moving from the phone.

The watch learns its speed from the phone, so the lock works during a ride or with the free-roam map on. It opens again when the phone has been silent for 15 s, or 30 s after GPS is lost, because the last speed is then out of date. When positions stop coming altogether, as in a tunnel, the phone reports GPS as lost after 30 s.

## Files

- Rules: `wear/src/main/java/net/techbuz/ridehud/presentation/WatchTurnWake.kt`, `wear/src/main/java/net/techbuz/ridehud/presentation/WatchKeepScreenOn.kt`, `wear/src/main/java/net/techbuz/ridehud/presentation/WatchMotionLock.kt`, `wear/src/main/java/net/techbuz/ridehud/sidecar/WatchScreenMode.kt`, `core/protocol/src/main/kotlin/net/techbuz/ridehud/core/protocol/TurnLead.kt`
- Drawing: `core/hud/src/main/java/net/techbuz/ridehud/core/hud/RouteBranches.kt`, `core/hud/src/main/java/net/techbuz/ridehud/core/hud/ChaseRadarCanvas.kt`, `wear/src/main/java/net/techbuz/ridehud/presentation/radar/HudOverlays.kt`, `wear/src/main/java/net/techbuz/ridehud/presentation/WatchHudApp.kt`
- Tests: `wear/src/test/java/net/techbuz/ridehud/presentation/WatchTurnWakeTest.kt`, `core/hud/src/test/java/net/techbuz/ridehud/core/hud/RouteBranchesTest.kt`, `core/protocol/src/test/kotlin/net/techbuz/ridehud/core/protocol/TurnLeadTest.kt`
