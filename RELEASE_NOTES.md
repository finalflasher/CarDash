# Vektor CarDash v10.6.17

### Topway TS9 Steering Wheel Fix & Real-Time GPS Route Updates
- **Steering Wheel Next/Prev Stuck-Seek Fix:** Fixed infinite forward/backward seeking on Topway TS9 resistive SWC learning systems (which emit `ACTION_DOWN` without `ACTION_UP` on single taps). Single tap now reliably fires Next/Previous via a 240ms missing-UP fallback, while Hold-to-Seek only steps while real hardware repeat or `FAST_FORWARD`/`REWIND` events arrive — making stuck seeking impossible.
- **Real-Time Live GPS Route Trimming & Rerouting:** Route ribbon now trims smoothly behind the car's live GPS arrow across active navigation, overview mode, and live-GPS route previews (with 120m snap tolerance); tightened preview live-origin refresh (`25m / 4s` or `80m / 1.5s`) and off-route rerouting (`30m / 45m`, immediate at `> 65m`).
- **Includes all `v10.6.15` & `v10.6.16` Deepfixes:** MediaSession shadow-swap rebind, unified ducking, Kino auto-advance & live reload, Origin Pin-Picker, OpenFreeMap tile race & atomic cache, OBD2 generation guard, OTA/Offline/Zlink/HeadunitSensors stability fixes.
