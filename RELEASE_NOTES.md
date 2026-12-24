## Vektor v10.5.1

- **Instant Full-Viewport Places (Split Overpass Engine):** Separated Overpass `node["place"]` (including villages/sectors) from `way["highway"]` into two independent parallel requests so heavy NCR road queries never time out place labels; added immediate fetch on camera preset switch and doubled label pool (48 → 96).
- **Clean Car Avatar:** Removed the tinted halo circle behind the Hyundai Elite i20 avatar so only its crisp baked shadow renders.
- **OTA Version Sync Fixed:** Synced `AppConfig.APP_VERSION` with `10.5.1` to stop repeat update popups.
- **Slimmer Proportional Left Dock & Live Preview:** Slimmed left dock base width (`68dp` → `52dp`) to match search bar & rail scaling; dragging the UI Scale slider temporarily unhides the left dock and resumes auto-hide on release.
- **3D Vehicle Top-First in Appearance:** Moved 3D Vehicle Preview & Car Garage to the top of Settings → Appearance.
