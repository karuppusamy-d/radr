---
description: UI/UX design guidelines for high-contrast visibility.
---

# UI Design & Aesthetics

## Core Philosophy

- **Safety and Glanceability**: The UI must be readable at a glance while riding.
- **High Contrast**: Neon Green on Black.

## Theme Specifications

- **Primary Color**: Neon Green (e.g., `#39FF14`).
- **Background**: Absolute Black (`#000000`) for OLED power saving on Wear OS.
- **Error/State**: Neon Red/Orange for "Reconnecting..." or critical errors.

## Component Guidelines

- **Stateless**: All UI components should be stateless and driven by `uiState` collected from ViewModel `StateFlow`.
- **Previews**: Must include `@Preview` for:
  - Mobile screens.
  - Wear OS screens (Round and Square).

## Theming Support

- **Dynamic Theming**: The app must support multiple color themes (e.g., Neon Green, Neon Blue, Neon Orange) to cater to user preference and visibility conditions.
- **Implementation**: Use Jetpack Compose `MaterialTheme` capabilities.
- **Consistency**: Theme changes must apply instantly across the active screen.
