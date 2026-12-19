# presentation

## Overview
Provides the Wear OS launcher activity and Compose for Wear OS UI root for the Radr watch module, wrapping the starter scaffold screen in `RadrTheme`.

## Interface
- `[MainActivity.kt:MainActivity]` - Public `ComponentActivity` launcher entry point overriding `onCreate(savedInstanceState: Bundle?)` to render `WearApp("Android")`.
- `[MainActivity.kt:WearApp]` - Public `@Composable` accepting `greetingName: String` and rendering `RadrTheme`, `AppScaffold`, `ScreenScaffold` (with an `EdgeButton` labeled `"More"`), and a `TransformingLazyColumn` containing a `ListHeader` and three placeholder buttons (`"Button A"`, `"Button B"`, `"Button C"`).
- `[MainActivity.kt:DefaultPreview]` - Public `@Composable` preview annotated with `@WearPreviewDevices` and `@WearPreviewFontScales` rendering `WearApp("Preview Android")`.
- `theme`: [./theme/README.md](./theme/README.md) - Wear Compose Material 3 color constants, `RadrColorTheme`, `RadrTheme`, and `Typography`.

## Invariants
- `[MainActivity.kt:MainActivity.onCreate]` invokes `super.onCreate(savedInstanceState)` before calling `setContent { WearApp("Android") }`.
- `[MainActivity.kt:WearApp]` wraps its UI tree in `RadrTheme` and shares a single `listState` from `rememberTransformingLazyColumnState()` across `ScreenScaffold(scrollState = listState)` and `TransformingLazyColumn(state = listState)`.
- `[MainActivity.kt:WearApp]` formats the header text via `stringResource(R.string.hello_world, greetingName)`, requiring `R.string.hello_world` to accept one string format argument.

## Side Effects
- `[MainActivity.kt:MainActivity.onCreate]` sets the Activity content view to the Compose hierarchy via `setContent`.

## Verification
- Run: `./gradlew :wear:testDebugUnitTest`
