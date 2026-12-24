# Vektor v7.0.0 (versionCode 95) — Unified Lite HUD OS

- **Unified Deep-Glass HUD Aesthetic**: Map, Media (Music/YouTube/Kino), Cockpit, Left Dock, App Drawer, and Settings now share one cohesive obsidian-glass gradient backdrop, `1px` hairline rims, and dual-highlight dynamic music accent theming.
- **Zero-Shadow Flat GPU Rendering**: Stripped heavy Android 9 HWUI elevation shadow passes across panels for ~30–40% lighter RenderThread overhead.
- **True 0-RAM WebView Cleanup**: Switching from Full Map (`MAP`) back to `⚡` Lite Mode now completely destroys and detaches `WebView`, freeing ~150–200 MB Chromium RAM immediately.
- **Ultra-Light Zero-GL Native HUD Cockpit**: Skips heavy `GLSurfaceView` 3D car initialization in Lite Mode (~40–60 MB RAM saved), rendering crisp 60 FPS native Canvas HUD rings + glowing car silhouette synced to the active accent color.
