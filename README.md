# Toxon

Toxon transforms a spare Android tablet or phone into a high-contrast driving and riding HUD dashboard linked to your primary phone over **Classic Bluetooth RFCOMM** — with zero Google Play Services dependency.

---

## Features

### Navigation & Live Map
- **MapLibre Vector Map Background**: Renders live OpenFreeMap vector tiles (`Night Dark`, `Midnight Blue`, and `Day Light` styles) with dynamic HUD camera padding so the vehicle puck stays cleanly positioned between overlays.
- **Built-in Turn-by-Turn Routing**: Search destinations or share Google Maps links (`geo:`, `maps.google.com`, `maps.app.goo.gl`) directly to **Toxon Companion**. Computes routes via **Valhalla** / **OSRM** and geocodes via **Nominatim** with travel profiles for **Motorcycle (No Tolls)**, **Car (Fastest)**, **Car (No Tolls)**, **Bicycle**, and **Walking**.
- **Google Maps Route Sync (Optional)**: A read-only `AccessibilityService` (`MapsAccessibilityService`) and notification parser (`NavigationNotificationParser`) can mirror active Google Maps turn cues, maneuvers, ETA, and remaining distance.
- **Automatic Off-Route Detection**: `OffRouteMonitor` on the dashboard tracks cross-track distance and travel heading divergence, automatically requesting a fresh route from the phone when off-route or heading the wrong way.
- **GPS & Compass Telemetry**: Uses Android's built-in `LocationManager` (`GPS_PROVIDER` / `FUSED_PROVIDER` / `NETWORK_PROVIDER` fallback) and hardware rotation sensors for live speed (`km/h` or `mph`), bearing, and tilt-compensated True-North heading.

### Media & Notifications
- **Now Playing & Remote Transport Controls**: Bridges active `MediaSession` metadata, playback progress, and Play/Pause/Next/Previous commands from the dashboard back to the phone. Collapses into a compact bar or side rail to free map space.
- **Glanceable Notification Banners**: Forwards phone notifications to a top-of-screen alert banner with single-tap remote dismissal.

### Reliable Bluetooth Link
- **Classic Bluetooth RFCOMM (`ToxonLink`)**: Framed with a 4-byte length-prefixed UTF-8 JSON wire protocol (`WireCodec`) and 5-second heartbeats (`15s` timeout).
- **Always-Ready Companion Daemon**: `CompanionLinkService` supports exponential reconnect backoff, partial wake locks, `CompanionDeviceManager` association, and automatic startup on boot or Bluetooth ACL connection.

---

## Architecture

Toxon is a multi-module Gradle project:

| Module | Package | Role |
| :--- | :--- | :--- |
| `:shared-protocol` | `com.toxon.protocol` | Pure Kotlin JVM library defining `BluetoothConstants`, `TelemetryPacket`, `CommandPacket`, and the length-prefixed JSON `WireCodec`. |
| `:companion-phone` | `com.toxon.companion` | Phone app (**Toxon Companion**) hosting `CompanionLinkService`, `OsrmRouteEngine`, `RouteTelemetryTracker`, `CompassTelemetryTracker`, `DriveNotificationListener`, `MapsAccessibilityService`, `MediaControllerBridge`, and `CompanionSetupActivity`. |
| `:dashboard-tablet` | `com.toxon.dashboard` | Dashboard app (**Toxon Dashboard**) hosting `DashboardLinkService`, `DashboardStateHolder`, `OffRouteMonitor`, and the adaptive Jetpack Compose HUD (`DashboardScreen`, `MapLibreNavigationBackground`, `MapTurnCard`, `MediaCard`, `NotificationBanner`, `DashboardSettingsSheet`). |

### Protocol Overview

- **RFCOMM Service Name**: `ToxonLink`
- **Service UUID**: `7c8c5b40-9f12-4a6b-9d3e-8f2a1b4c6d01`
- **Phone → Dashboard (`TelemetryPacket`)**: `Handshake`, `Heartbeat` (with battery & charging state), `MediaState`, `NotificationEvent`, `NotificationSnapshot`, `NavigationState`
- **Dashboard → Phone (`CommandPacket`)**: `HandshakeAck`, `HeartbeatAck`, `MediaCommand`, `DismissNotification`, `SyncRequest`, `RerouteRequest`

---

## Tech Stack

- **Language**: Kotlin (`2.4.21`), JVM 11
- **UI**: Jetpack Compose & Material 3 (adaptive portrait / landscape HUD)
- **Async & Serialization**: Kotlin Coroutines & `kotlinx.serialization` JSON
- **Maps & Routing**: MapLibre Android SDK (`13.8.0`), OpenFreeMap styles, Valhalla, OSRM, Nominatim
- **Android SDK**: `minSdk 24` (Android 7.0), `targetSdk 37`, AGP `9.3.1`

---

## Build & Test

Run unit tests and assemble debug APKs using the Gradle wrapper:

```bash
# Run protocol unit tests
./gradlew :shared-protocol:test

# Run Android unit tests
./gradlew :companion-phone:testDebugUnitTest :dashboard-tablet:testDebugUnitTest

# Build debug APKs
./gradlew :companion-phone:assembleDebug :dashboard-tablet:assembleDebug

# Build signed release APKs (requires keystore.properties or TOXON_KEYSTORE_* env vars)
./gradlew :companion-phone:assembleRelease :dashboard-tablet:assembleRelease
```

### Release Signing

Release builds read signing credentials from a gitignored `keystore.properties` file at the project root (or `TOXON_KEYSTORE_PATH`, `TOXON_KEYSTORE_PASSWORD`, `TOXON_KEY_ALIAS`, and `TOXON_KEY_PASSWORD` environment variables):

```properties
storeFile=keystore/toxon-release.jks
storePassword=<your-store-password>
keyAlias=toxon
keyPassword=<your-key-password>
```

---

## Pairing & Setup

1. **Pair Devices**: Pair your primary phone and dashboard tablet/phone in Android Bluetooth settings (or tap **Make Discoverable** in **Toxon Dashboard** settings).
2. **Set Up Dashboard (`:dashboard-tablet`)**:
   - Install and open **Toxon Dashboard** on the mounted device.
   - Grant Bluetooth & Notification permissions (and optionally disable battery optimization for uninterrupted background service).
   - Ensure the Bluetooth RFCOMM server is running (`Listening`).
3. **Set Up Companion (`:companion-phone`)**:
   - Install and open **Toxon Companion** on your primary phone.
   - Grant **Bluetooth**, **Location** (fine + background for reliable GPS telemetry), and **Notification Access** (required for notification forwarding and `MediaSession` controls).
   - Optionally enable **Google Maps Route Reader** (`AccessibilityService`) if you want automatic turn-card mirroring from Google Maps.
   - Select your paired dashboard device (or associate via Companion Device Manager) and tap **Start Dashboard Link**.
4. **Navigate**:
   - Search a destination inside **Toxon Companion** or share a location/route link from Google Maps to **Toxon Companion** to start turn-by-turn navigation on the dashboard.
