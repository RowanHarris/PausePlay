# PausePlay

A lightweight, modern Android app built with Jetpack Compose and Material 3 featuring:
1. **Bedtime Sleep Timer:** Automatically pauses playing media (YouTube, Spotify, podcasts, etc.) during Bedtime / Do Not Disturb mode—without bothering you during waking hours.
2. **Local Ecobee HomeKit (`HAP-IP`) ↔ Cloudflare WebSocket Bridge:** Bridges remote commands from a Cloudflare Worker WebSocket directly to an already-paired ecobee thermostat over local LAN HomeKit (`HAP-IP`), with direct manual Fan ON / Fan OFF controls from the phone.

## Sleep Timer Features

- **Bedtime / DND-aware by default:** Automatically arms when Bedtime / Do Not Disturb mode turns on and disarms when it turns off.
- **Simple manual override:** Toggle the sleep timer off for a single night or turn it on during the day (with optional one-shot auto-disarm after pausing once). Bedtime transitions restore the automatic default.
- **Silent countdown notification:** Optional `IMPORTANCE_LOW` notification with a live native countdown chronometer and **+10 min** / **Turn off** quick actions—never beeps or pops up over videos.
- **Playlist & buffering friendly:** 10-second pause grace period + buffering/track-skipping awareness so advancing between videos never resets your countdown.
- **Reliable media pausing:** Monotonic `elapsedRealtime` timing with `AlarmManager` wakeup, `MediaSession` pause, and transient audio-focus fallback.

## Ecobee Fan Bridge Features

- **Local HAP-IP Client:** Implements HomeKit Accessory Protocol `Pair-Verify` (M1–M4: X25519, Ed25519, HKDF-SHA512, ChaCha20-Poly1305) and encrypted HAP session framing (1024-byte chunks with 2-byte LE length AAD) over Wi-Fi, with automatic `_hap._tcp.` mDNS (`NsdManager`) fallback if the thermostat's LAN IP/port changes.
- **Cloudflare Worker WebSocket Client:** Outbound `wss://` bridge with Bearer auth, 25s plain-text `"ping"` keepalive (WebSocket Hibernation compatible) + pong watchdog, command deduplication, `ack` responses, exponential backoff (`2s → 30s`), and `/v1/health` verification.
- **Daily Scheduled Fan Run:** Independent configurable daily Fan ON / Fan OFF schedule (default `5:35 AM` → `6:00 AM`) fired directly over local LAN HAP-IP via `AlarmManager` (with reboot & timezone rescheduling), working even if the Cloudflare Watch Bridge is off.
- **Flexible Schedule & Reliability:** Runs in a `connectedDevice` Foreground Service with Wi-Fi `NetworkCallback`, `BOOT_COMPLETED` auto-start, configurable Start/Stop active window (default `04:00–06:30`; set equal for 24/7), and one-tap Battery Optimization (**Unrestricted**) helper.
- **On-Device Encrypted Credentials:** Import your HomeKit pairing JSON and Worker Bearer token at runtime inside the app—stored exclusively on-device in private storage encrypted with an `AndroidKeyStore` AES-256-GCM key and excluded from Android backups. Zero credentials, IPs, or personal identifiers are stored in this repository.

## Permissions

- **Notification Access (`BIND_NOTIFICATION_LISTENER_SERVICE`):** Required to monitor active media sessions, pause playback, and observe Bedtime / Do Not Disturb interruption filter changes.
- **Notifications (`POST_NOTIFICATIONS`, Android 13+):** Used for the silent countdown notification and persistent foreground service status.
- **Network & Foreground Service (`INTERNET`, `ACCESS_NETWORK_STATE`, `CHANGE_NETWORK_STATE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `RECEIVE_BOOT_COMPLETED`, `WAKE_LOCK`):** Used by the Ecobee Fan Bridge when enabled.

## Building & Testing

Requires **JDK 17** and Android SDK **API 36** (`minSdk = 31`, `targetSdk = 36`).

```bash
# Run unit tests
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug

# Build minified release APK
./gradlew assembleRelease

# Run Android Lint
./gradlew lintDebug
```
