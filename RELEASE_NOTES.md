## Vektor v10.5.2

- **3-Tier 3D Tilt i20 Sprites:** Added 12 mid-tilt (36°) sprites (`i20_3d_mid_0..11.png`) between max-tilt (21° Close) and high-tilt (52° Far/Zoom-Out) for smooth progression across every camera preset.
- **Full Sector & Colony Coverage (`nwr["place"]` + `out center;`):** Fetches both point nodes and polygon centroids so Noida & Greater Noida West sectors/societies load across all 4 corners.
- **Zero Road Disappearance:** Guarded `cachedRoads` & zone cache so slow/empty road fetches never wipe already-loaded roads.
