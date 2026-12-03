# PausePlay

A lightweight, modern Android sleep timer that automatically pauses playing media (YouTube, Spotify, podcasts, etc.) during Bedtime / Do Not Disturb mode—without bothering you during waking hours.

## Features

- **Bedtime / DND-aware by default:** Automatically arms when Bedtime / Do Not Disturb mode turns on and disarms when it turns off.
- **Simple manual override:** Toggle the sleep timer off for a single night or turn it on during the day (with optional one-shot auto-disarm after pausing once). Bedtime mode transitions cleanly restore the automatic default.
- **Silent countdown notification:** Optional `IMPORTANCE_LOW` notification with a live native countdown chronometer and **+10 min** / **Turn off** quick actions—never beeps or pops up over videos.
- **Playlist & buffering friendly:** Includes a 10-second pause grace period and treats buffering/track transitions as active playback so advancing between videos never resets your countdown.
- **Reliable media pausing:** Uses monotonic `elapsedRealtime` timing with `AlarmManager` wakeup, pauses active `MediaSession` controllers, and falls back to transient audio focus if a player ignores transport pause controls.
- **Material 3 UI:** Built with Jetpack Compose, Dynamic Color, edge-to-edge layout, a large easy-to-grab duration slider (`1–90` min), quick preset chips, and Material You themed launcher icons.

## Permissions

- **Notification Access (`BIND_NOTIFICATION_LISTENER_SERVICE`):** Required by Android to monitor active media sessions, pause playback, and observe Bedtime / Do Not Disturb interruption filter changes.
- **Notifications (`POST_NOTIFICATIONS`, Android 13+):** Optional; only needed if you want the silent ongoing countdown notification in the shade.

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
