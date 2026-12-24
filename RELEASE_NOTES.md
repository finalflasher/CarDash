## Vektor v10.5.0

- **Clean Overview / Route Preview:** Removed off-route ambient traffic/road clutter in Overview mode — shows only places, active route, and live traffic on the route.
- **Instant Return to Car Tracking:** Pressing Close on route preview or X on navigation smoothly exits overview and recenters on your car.
- **3D Cube Toggle Promoted:** 2D/3D toggle moved out of `•••` to always-visible above Recenter with a crisp isometric 3D cube icon.
- **Full Places Coverage (2D Zoom Out + 3D Far/Zoom Out):** Expanded Overpass & offline NCR/UP regional place coverage, additive zoom cache merging, and duplicate label deduplication.
- **Dual-Pitch 3D Elite i20 Sprites (Option A):** Added 12 low-tilt (~21°) chase-cam sprites (`i20_3d_low_0..11.png`) for Close/Medium 3D chase view with zero FPS cost.
- **Simplified Display Sizing & Settings:** Reduced Display Sizing to 2 sliders (`UI Scale` + `Font Scale`) with live scaling for Search Bar, Time Pill, and Left Dock; merged Vehicle into Appearance for 3 clean Settings tabs (`Appearance`, `Navigation`, `Media`).
- **Gesture-First Dock & Auto-Slimming Divider:** Removed left-edge `>` arrow in favor of a left 100px edge swipe-to-open gesture; split divider stays slim (6dp) at rest with a generous invisible ±22dp touch hitbox that expands while dragging and shrinks back automatically.
