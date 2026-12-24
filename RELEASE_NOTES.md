# Vektor v6.16.0 (versionCode 93)

- **100% Lazy WebView (Zero Chromium RAM in Lite Mode)**: `WebView` + MapLibre GL HTML are never created or loaded at startup while Lite 60 FPS Native Map is active — saving ~150–200 MB RAM and giving instant cold start. Only initializes on-demand if you tap `⚡` to switch to Full Map.
- **2-Finger Vertical Swipe 3D Tilt (0° ↔ 72°)**: Drag 2 fingers **up** to tilt deeper into 3D driving view or **down** to flatten to 2D top-down, with live `3D Tilt XX°` readout.
