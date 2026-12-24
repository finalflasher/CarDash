# Vektor v8.0.0 (Monotone Minimal Lite OS)

- **Bloat Stripped (6 Heavy Modules Deleted):** Removed Cockpit/Speedometer panel (`SpeedometerClusterOverlay`), 3D OpenGL Car (`GlCar3DView`, `CarAvatarRenderer`), duplicate `ObdTelemetryManager`, and Weather particle overlay/fetcher (`MapWeatherOverlayView`, `WeatherManager`) + Dock/Map buttons.
- **Pure Flat Minimalistic UI (Zero Frosted Glass):** Removed `FrostedGlassDrawable` and GPU `frostedShaderPool` completely; every panel (Map, Media, Dock, App Drawer, Settings) now uses ultra-fast flat `GradientDrawable` surfaces with subtle `1dp` tonal hairline borders and zero elevation shadows.
- **Dynamic Media-Accent Monotone Theme:** Automatically extracts the dominant hue from the playing media thumbnail and shifts the entire app (Root, Dock, Lite Vector Map, Roads, Route, Media, Settings) into one cohesive monotone tonal palette in Night, Grey, and Day modes (reverts to crisp slate-blue when idle).
- **Maximum Speed:** Zero per-frame `LinearGradient` allocations in `LiteNavCanvasView`, 100% lazy `WebView` with auto-destroy in Lite Mode, and zero background weather network calls.
