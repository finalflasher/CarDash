## Vektor v6.12.0 — Peak Performance Engine (Android 9 Topway TS9 Tuned)

- **Zero Idle WebGL Repaint Storm**: Added dirty-state gating on `syncCarDynamicStateToMap()` & `updateHeadunitTelemetry()`, plus G-force delta filtering (`>= 0.06g`) so parked/idle CPU & GPU drop to near zero.
- **Zero SELinux `avc: denied` Kernel Spam**: Permanently caches denied/missing sysfs voltage & thermal paths, caches `SystemProperties` reflection once, and moves sensor polling off the main thread with adaptive 10s–30s backoff.
- **Single-Fetch Map Tile Cache**: Eliminated 2x duplicate cold-miss tile downloads, precompiled URL regexes, zero-alloc hex SHA-1 keys, and trimmed RAM tile cache to 16 MB for leaner PSS.
- **30 FPS Smooth MapLibre & Clipped Weather Overlay**: Paced MapLibre interpolation to 30 FPS (eliminating high input latency backlog), clipped sky-only fog/cloud invalidation to top 38%, and added 4 FPS parked idle throttling.
- **Faster Cold Start & On-Demand 3D Car**: Deferred WebView HTML bootstrap by 1 frame, moved `YtExtractor.refreshAuth()` off the main thread, backed off idle media ticks to 4s, and switched `GlCar3DView` to adaptive `RENDERMODE_WHEN_DIRTY`.
