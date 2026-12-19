---
description: Standard workflow for debugging and refactoring Radr.
---

# Debugging & Refactoring Workflow

## 1. Analysis

- Analyze the provided stack trace or described behavior.
- Understand the context: Phone vs. Watch vs. Communication.

## 2. Identification

Identify if the issue is:

- **Logic**: (Phone side calculation or state management).
- **Transmission**: (Data Layer API sync issues).
- **Rendering**: (Watch side UI/Compose issues).

## 3. Resolution

- Propose a fix that respects the battery constraints of the Wear OS device.
- Ensure the fix maintains the "Sidecar" architectural pattern (Phone as Brain, Watch as Display).
