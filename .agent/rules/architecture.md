---
description: Architectural patterns and Wear OS integration rules.
---

# Architecture & Integration

## Core Architecture

- **Pattern**: MVVM with Clean Architecture.
- **Layers**:
  1. **Presentation**: ViewModels, Composables.
  2. **Domain**: UseCases, Entities, Repository Interfaces.
  3. **Data**: Repository Implementations, Data Sources, API/DB.

## Wearable Integration Rules (The Sidecar Pattern)

- **Concept**: The Phone app is the "Brain"; the Watch app is the "Display."
- **Data Sync**: Use the **Wearable Data Layer API** strictly.
- **Logic Distribution**:
  - _Do not_ run heavy navigation logic on the watch.
  - The Phone calculates the route/position and transmits simplified `Polyline` and `Instruction` data objects to the Watch.
- **Optimization**: Ensure data payloads are small to preserve battery life.
