# app

## Overview
Implements the Android phone application launcher activity (`MainActivity`) and initial Jetpack Compose theme-selector screen scaffolding using the `com.radr.app.ui.theme` package.

## Interface
- `[MainActivity.kt:MainActivity]`: `ComponentActivity` entry point overriding `onCreate(savedInstanceState: Bundle?)` to host `RadrTheme` and `ThemeSelectorScreen`.
- `[MainActivity.kt:ThemeSelectorScreen]`: Public `@Composable` rendering the title, active theme label, and theme selection buttons for `currentTheme: RadrColorTheme` and `onThemeSelected: (RadrColorTheme) -> Unit`.
- `[MainActivity.kt:ThemeButton]`: Public `@Composable` button accepting `text: String`, `onClick: () -> Unit`, and `color: Color`.
- `[MainActivity.kt:ThemeSelectorPreview]`: Public `@Preview` `@Composable` previewing `ThemeSelectorScreen` with `RadrColorTheme.GREEN_CRT`.
- ui: [./ui/README.md](./ui/README.md) - UI presentation package containing Material 3 neon theme definitions.

## Invariants
- `[MainActivity.kt:MainActivity]`: Initializes theme state to `RadrColorTheme.GREEN_CRT` via `remember { mutableStateOf(RadrColorTheme.GREEN_CRT) }`, keeping selection strictly in composition memory without persistence across configuration changes or process death.
- `[MainActivity.kt:ThemeSelectorScreen]`: Exposes exactly three theme buttons mapping `GREEN` to `RadrColorTheme.GREEN_CRT`, `BLUE` to `RadrColorTheme.VECTOR`, and `ORANGE` to `RadrColorTheme.RACE_TRACK`.
- `[MainActivity.kt:ThemeButton]`: Fixes button `contentColor` to `com.radr.app.ui.theme.Black` regardless of the passed `color` container color.

## Side Effects
- `[MainActivity.kt:MainActivity]`: Calls `enableEdgeToEdge()` and `setContent { ... }` in `onCreate` to configure edge-to-edge display and mount the Compose UI hierarchy.
- `[MainActivity.kt:MainActivity]`: Composes `RadrTheme`, which mutates the host `Activity` window `statusBarColor` and sets `isAppearanceLightStatusBars = false` outside edit mode (`[ui/theme/Theme.kt:RadrTheme]`).

## Verification
- Run: `./gradlew :app:testDebugUnitTest`
