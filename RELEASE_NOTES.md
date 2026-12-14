# Vektor v3.6.0

## What's New
- **Single Unified Map Engine (OpenFreeMap)**: Removed Google Road, Google Satellite, and the `osmdroid` dependency (~2,500+ lines of dual-engine bloat removed for faster startup, lower RAM, and smaller APK).
- **Performance Mode (2D Top-Down) vs 3D Toggle (Default ON = 2D)**: Map opens strictly top-down (`pitch: 0`, tilt locked off, 3D buildings hidden, lighter WebGL load) for smooth FPS on Android 9 headunits. Toggle `2D / 3D` directly on the map bar or in Navigation Settings to enable 3D buildings & tilted chase camera anytime.
- **Liquid Glass & Blur Completely Removed**: Removed all Liquid Glass drawables, real-time backdrop bitmap blur loops, and blur sliders for noticeably snappier UI rendering.
- **Minimalist Modern Material You UI + 6 Color Palettes**: Crisp hairline-bordered tonal surfaces and 6 curated automotive palettes (Cobalt Blue, Emerald Mint, Sunset Amber, Crimson GT, Violet Dusk, OLED Mono) with tailored Dark & Light themes.
- **Keep Screen Always On**: Prevents headunit/tablet sleep while driving.
