# Vektor v9.0.0 (Pure Native Lite Nav + Elite i20 OS)

- **100% Native Map (Zero Chromium WebView):** Removed MapLibre GL WebView (`maplibre-gl.js`, `maplibre-gl.css`, `i20.glb`, `ensureWebMapInitialized`, and 2,100+ lines of HTML/JS map bridge) plus the obsolete `⚡` Lite/Full toggle button.
- **Hyundai Elite i20 Multi-Angle Sprite on Native Map:** Baked 3-angle transparent sprites (`0°` top-down, `35°` mid, `64°` 3D rear-chase) directly from `i20.glb` — rotates with heading and switches angle with 2-finger 3D tilt at 60 FPS with 0 OpenGL overhead.
- **Fixed Semantic Route Colors:** Active navigation route stays crisp Nav Blue (clear), Amber (slow), Red (jam), and Green (turn beacon) regardless of dynamic media monotone theme shifts.
- **Minimal Monotone Turn Pill:** Replaced the bulky green turn banner with a clean flat monotone pill matching the active media palette, with compact `Map` + `✕` actions.
- **Dead Settings Stripped:** Removed WebView-only Exhaust Smoke, Headlight Beam, and Offline MapLibre Tile Downloader cards.
