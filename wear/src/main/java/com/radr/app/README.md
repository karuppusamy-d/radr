# app

## Overview
Root application package for the Wear OS module (`com.radr.app`), handling incoming Wearable Data Layer messages and data item updates while delegating watch UI rendering to `presentation`.

## Interface
- `[DataLayerListenerService.kt:DataLayerListenerService]` - Public `WearableListenerService` subclass handling Wear Data Layer events.
- `[DataLayerListenerService.kt:DataLayerListenerService.onMessageReceived]` - Public override handling `MessageEvent` callbacks for message path `"/start_activity"`.
- `[DataLayerListenerService.kt:DataLayerListenerService.onDataChanged]` - Public override handling `DataEventBuffer` updates for `DataEvent.TYPE_CHANGED` items at URI path `"/my_path/user_info"` and reading string key `"user_name"`.
- `presentation`: [./presentation/README.md](./presentation/README.md) - Watch `MainActivity`, `WearApp` Compose UI, and theme contracts.

## Invariants
- `[DataLayerListenerService.kt:DataLayerListenerService.onMessageReceived]` only starts `MainActivity` when `messageEvent.path == "/start_activity"` and adds `Intent.FLAG_ACTIVITY_NEW_TASK` when launching from the service context.
- `[DataLayerListenerService.kt:DataLayerListenerService.onDataChanged]` calls `super.onDataChanged(dataEvents)` before iterating events and only extracts `"user_name"` from `DataMapItem.fromDataItem(event.dataItem)` when `event.type == DataEvent.TYPE_CHANGED` and `event.dataItem.uri.path == "/my_path/user_info"`.

## Side Effects
- `[DataLayerListenerService.kt:DataLayerListenerService.onMessageReceived]` launches `MainActivity` via `startActivity(intent)` on receipt of a `"/start_activity"` message.
- `[DataLayerListenerService.kt:DataLayerListenerService.onDataChanged]` emits debug log entries via `Log.d("WatchApp", "Received name: $name")` when receiving changed data at `"/my_path/user_info"`.

## Verification
- Run: `./gradlew :wear:testDebugUnitTest`
