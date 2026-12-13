# CarDash v1.0 (Android 9+ Car Infotainment Launcher)

## Features
- **Left/Main Panel (osmdroid):** Lightweight 2D map, Dark/Light mode toggle, Live GPS Speedometer (km/h), Recenter button.
- **Right Panel (Media Hub):**
  - **YT Music:** Built-in audio player powered by NewPipeExtractor + Media3 ExoPlayer.
  - **YouTube:** Ad-free 480p/720p video search & playback via NewPipeExtractor.
  - **Kino:** Google Photos shared album & DASH `.mpd` playback with automatic Hindi audio priority.
- **Car UI:**
  - Auto-hiding left dock (5s) with left-edge tap/swipe pill.
  - Draggable split-screen divider (25%–75%) + **Double-Tap to Swap** left/right panels.
  - Tap-to-show onscreen video controls + **Fullscreen** toggle.

## Build APK
1. Extract `CarDash-v1.0.zip`.
2. Open folder in **Android Studio** (or run `gradle assembleDebug` with Gradle 8.7 + JDK 17).
3. Install `app/build/outputs/apk/debug/app-debug.apk` on your Android 9+ car headunit.
