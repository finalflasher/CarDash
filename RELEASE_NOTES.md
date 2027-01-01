# Vektor CarDash v10.6.18

### Audio-First Mini Player Startup & Uninterrupted Background Playback
- **Audio-First Compact Startup + Last Played Playlist:** App now always launches on the **Music (Audio)** tab with the **compact mini player** at the top and your **last played playlist** (account playlist or Offline Downloads) automatically open below.
- **Audio Songs Prioritized:** Music tab feeds and search results now prioritize pure audio songs ahead of music video uploads (and prefer your listening history over random tracks when signed out).
- **True Background Playback (Music & Videos):** Added `VektorPlaybackService` foreground media service (`mediaPlayback` type) plus clean `SurfaceView` detach/re-attach in `onStop`/`onStart`, so both **songs and YouTube/Kino videos** continue playing uninterrupted when switching to Home or any other app on Topway TS9 / Android 9.
