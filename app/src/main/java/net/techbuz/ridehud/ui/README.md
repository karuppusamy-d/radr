# ui

## Overview
Material 3 phone UI for RideHud: a single `Scaffold` with a four-tab `NavigationBar` (Explore, Saved, Studio, Settings), backed by two `AndroidViewModel`s that read the shared `AppContainer`. Screens keep only local UI state (open sheets, drafts) and receive app state plus an actions holder from `RideHudApp`.

## Interface
- `[RideHudApp.kt:RideHudTab]`: Enum of the bottom tabs `EXPLORE`, `SAVED`, `STUDIO`, and `SETTINGS`, each with a title and `RideHudIcons` icon.
- `[RideHudApp.kt:RideHudApp]`: Root `@Composable` taking `app: RideHudAppViewModel` and `library: LibraryViewModel`; owns tab, Settings subpage, and Saved subtab selection, one `SnackbarHost` fed by both view models' `messages`, location and notification permission requests (with Settings fallback after permanent denial), the PMTiles and GPX file pickers, and the Rider Safety Notice dialog.
- `[AppPermissions.kt:PhonePermissionState]`, `[AppPermissions.kt:requiredStartupPermissions]`, `[AppPermissions.kt:rideStartPermissions]`, and `[AppPermissions.kt:resolvePermissionAction]`: Pure permission-planning helpers plus Android grant-state reader and App Settings / Battery Optimization launchers.
- `[RideHudAppViewModel.kt:RideHudAppViewModel]`: Exposes settings, Theme Studio state, offline regions and the active region, `MapRenderSpec`, route plan, search, ride state mirrored from `NavigationService`, the recoverable route, the idle GPS fix (`currentFix`, every 2 s while location is granted), and watch link status as `StateFlow`s; actions plan routes, start and stop rides, persist settings, edit themes, import and select regions, and resync the watch.
- `[RideHudAppViewModel.kt:RoutePlanState]`, `[RideHudAppViewModel.kt:SearchState]`, `[RideHudAppViewModel.kt:WatchLinkStatus]`: Immutable UI state for the route preview, the search sheet, and the watch connection row.
- `[LibraryViewModel.kt:LibraryViewModel]`: Saved pins, ride log, GPX import and ride export, and the local-first account (`signIn`, `syncNow`, `signOut`, `setAutoSync`, `setScope`), split from `RideHudAppViewModel` to keep each screen's state small.
- `[Formatters.kt:RideHudFormat]`: Pure formatting for distance, speed, preview minutes, clock and ride dates, profile and HUD style names, file sizes, and maneuver instructions.

## Subdirectories & Boundaries
- theme: [./theme/README.md](./theme/README.md) - `RideHudAppTheme` Material 3 light and dark schemes per `AppSeed`, extended warn colors, and `Typography`.
- explore (no README) - `ExploreScreen`: full-screen `MapLibreHudView` with search pill, nearby chips, map buttons, place sheet, trip card and summary, and ride controls, one file per part; `ExploreSheets.kt` holds the inline search. See `docs/map-controls-revamp.md`.
- saved (no README) - `SavedScreen` with Places, Ride Log and Trips tabs (`SavedTab`), and the pages they open: monthly recap, ride journal, packing lists and trip templates.
- group (no README) - `GroupRideScreens` and `GroupRideViewModel`: the pages of a group ride, hidden behind a build switch. See `docs/group-rides-screens.md`.
- studio (no README) - `StudioScreen` Theme Studio: pictures of every theme on the phone map and the watch, `EditColoursScreen` for a rider's own colours, and `PhoneMapPicture`.
- settings (no README) - `SettingsScreen` root plus Account & Cloud Sync, Navigation & Rider, Watch Sidecar & Haptics, Extras/GPX/Diagnostics, and Attribution & Privacy subpages (`SettingsSub`); `AccountScreen`.
- components (no README) - Shared M3 blocks (`SurfaceGroup`, `RideHudListItem`, `SyncBadge`, `AvatarBadge`, `SwatchDot`, `StatRow`, ...) and `RideHudIcons` stroke icons that avoid an icon library dependency.

## Invariants
- `[RideHudApp.kt:RideHudApp]`: `ExploreScreen` stays composed (with semantics cleared) under the other tabs so the MapLibre view and its camera survive tab switches; the bottom bar is hidden on Explore while navigating.
- `[RideHudApp.kt:RideHudApp]`: A ride, live GPS or replay, starts only after `ACCESS_FINE_LOCATION` is granted because `NavigationService` is a location-typed foreground service; startup after the safety notice requests missing location and (on API 33+) `POST_NOTIFICATIONS` permissions once, ride start still requests `POST_NOTIFICATIONS` once per session even when fine location is already granted, and permission callbacks re-read actual grant state so notification-only prompts never clear location state. `ExploreScreen` shows a non-blocking permission banner when idle and routes Recenter taps to the location request when fine location is missing; `SettingsScreens.kt` shows Precise Location, Ride Notifications, and Battery Optimization status under Watch Sidecar & Haptics.
- `[RideHudApp.kt:RideHudApp]`: The safety notice appears once settings have loaded and `safetyNoticeAccepted` is false, and cannot be dismissed until accepted.
- `[RideHudAppViewModel.kt:RideHudAppViewModel.isMotionLocked]`: Single source of truth for the riding lock (`RiderSafetyPolicy.isRideLocked`): true only while navigating at `RiderSafetyPolicy.MOTION_LOCKOUT_SPEED_KMH` (8 km/h) or more with `settings.motionLockout` on and `NavigationService.passengerUnlocked` off. When it turns on, `clearForRiding()` hides open places, nearby lists, and stop selection (while a stop already added still arrives) and `ExploreScreen` closes open search, Map layers, Share, and Save windows.
- `[RideHudAppViewModel.kt:RideHudAppViewModel.search]`: Ignores search requests and emits on `lockedPrompts` without a network call while `isMotionLocked` is true; outside locked rides, ignores queries under 2 characters and debounces by `SEARCH_DEBOUNCE_MS` (350 ms).
- `[RideHudAppViewModel.kt:RideHudAppViewModel.openNearby]`: Lists the nearest places of one exact type from every installed region, or those along the open route or ride, never online; around the rider it measures from the same location as `planRouteTo`; blocked with a `lockedPrompts` signal only while `isMotionLocked` is true.
- `[RideHudAppViewModel.kt:RideHudAppViewModel.openPlace]`: Opens a place sheet without planning a route or using an online request; blocked with a `lockedPrompts` signal while `isMotionLocked` is true (empty map taps do not emit a locked prompt). Only Directions, Start, and changes to a trip plan a route.
- `[RideHudAppViewModel.kt:RideHudAppViewModel.planRouteTo]`: Routes from a live fix under 30 s old, else a fresh fused fix, else the last known location; with none it reports that location is unavailable instead of guessing an origin. `setRiderProfile` re-plans the current destination with the new profile. During a ride the ride goes on until the new route is found, and is kept when there is none or when the rider sets off first. An online result without coordinates opens its place sheet and is looked up only when a button needs its position.
- `[RideHudAppViewModel.kt:RideHudAppViewModel.openTemplate]`: Plans a saved trip again and reports a style or option it could not keep; refused during any ride and while `isMotionLocked` is true.
- `[RideHudAppViewModel.kt:RideHudAppViewModel.offerSupport]`: Called only after the rider has the result of a free feature; `mayAskForSupport` decides whether the shared popup may show.
- `[RideHudAppViewModel.kt:RideHudAppViewModel.setCamera3d]`: One switch drives the phone 3D camera and the watch HUD style (`CHASE_RADAR_3D` or `CHASE_RADAR_2D`), unless the HUD style is `TURN_ONLY`.
- `[LibraryViewModel.kt:LibraryViewModel.savePin]`: Skips points within `0.00005` degrees of an existing pin; GPX files with no waypoints import a single pin at the track end.

## Side Effects
- `[RideHudApp.kt:RideHudApp]`: Launches activity result contracts for permissions, `OpenDocument` (PMTiles and GPX import), and `CreateDocument("application/gpx+xml")` (ride export).
- `[RideHudAppViewModel.kt:RideHudAppViewModel]`: `startRide` and `stopRide` start and stop `NavigationService`; routing and search call Stadia Maps with `BuildConfig.STADIA_MAPS_API_KEY` when set, then fall back to the on-device PMTiles router and place search; `refreshWatchLink` queries the Wearable `CapabilityClient` for `SidecarCapabilities.WATCH`, falling back to `NodeClient.connectedNodes`; `forceWatchResync` calls `SidecarStatePublisher.republish()`.
- `[LibraryViewModel.kt:LibraryViewModel]`: Reads and writes user-picked documents through `ContentResolver`; `IOException`s become snackbar messages instead of crashing.

## Verification
- Run: `./gradlew :app:testDebugUnitTest`
