---
description: Technical stack and coding standards for Radr.
---

# Technical Stack & Standards

## 1. Language

- **Kotlin**: Strictly typed.
- **Async**: Use **Coroutines** and **Flow** for all asynchronous operations.
- **Style**: Follow standard Kotlin coding conventions.

## 2. UI Framework

- **Mobile**: Jetpack Compose (Material3).
- **Wearable**: Compose for Wear OS.
- **Theme**: Custom `RadrTheme` focusing on high-contrast dark mode (OLED optimization).

## 3. Architecture

- **Pattern**: MVVM with Clean Architecture (Presentation -> Domain -> Data).
- **Dependency Injection**: Hilt.
- **Navigation**: Compose Navigation (Type-safe routes).

## 4. Map & Location

- **SDK**: Mapbox Navigation SDK.
- **Optimization**: Aggressive caching and offline-first handling for low-connectivity zones.

## 5. Coding Guidelines

- **State Management**: Use `StateFlow` in ViewModels.
- **UI State**: UI must be stateless and driven by `uiState` data classes.
- **Composables**: Small, reusable, and preview-friendly. Always include `@Preview` annotations for both mobile and square/round watch faces.
- **Error Handling**: Fail gracefully. If the Watch loses connection to the Phone, show a clear "Reconnecting..." status indicator (Neon Red/Orange) rather than crashing.
