---
description: Standard workflow for implementing new features in Radr.
---

# Feature Implementation Workflow

When asked to implement a feature (e.g., "Add speedometer"), follow this process:

## 1. Domain Analysis

- Define the data models involved.
- Define the repository interfaces needed in the Domain layer.

## 2. Data Layer implementation

- Implement the repository on the **Phone** side.
- Implement data transmission logic to the **Watch** side using the Wearable Data Layer API.

## 3. Presentation Layer

- Create/Update `ViewModel` logic to expose a `StateFlow`.
- Ensure data from the repository is properly mapped to UI state.

## 4. UI Implementation

- Build the Composables.
- Adhere to the Neon/Black HUD aesthetic.
- Add `@Preview` annotations for validation.
