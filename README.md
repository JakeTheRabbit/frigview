# FrigView — Fast Native Android Viewer for Frigate NVR + Home Assistant

A blazing-fast, native Android app (Kotlin + Jetpack Compose + AndroidX Media3 hardware `MediaCodec`) designed as a zero-WebView alternative to the Frigate web UI — built for **one-handed bottom-thumb use**, instant camera loading over LAN or WireGuard, **unlimited Frigate instances**, and optional **Home Assistant** security controls.

<p align="center">
  <img src="docs/media/demo.gif" alt="FrigView Animated Demo" width="320" />
</p>

## Screenshots (v2.0.0 — shadcn Dark Zinc + Vertical Scrubber)

| Live Wall (Bottom-Thumb Dock) | Vertical Scrub Timeline + Live Split | LPR License Plate Recognition |
| :---: | :---: | :---: |
| ![Live Wall](docs/media/live-wall.png) | ![Vertical Scrub + Live Split](docs/media/split-scrub.png) | ![LPR Plates](docs/media/lpr-plates.png) |

| Intercom Quick-Actions + HA Access | Bottom-Docked Detections & Alerts | Full-Screen Live + 5x Zoom + PTZ |
| :---: | :---: | :---: |
| ![Intercom + HA](docs/media/security-ha.png) | ![Alerts Inbox](docs/media/alerts-inbox.png) | ![Full-Screen PTZ](docs/media/fullscreen-ptz.png) |

## Highlights

- **shadcn/ui Dark Zinc Design + 100% Bottom-Thumb Ergonomics**: Crisp `zinc-950` (`#09090B`) obsidian background, `1dp` `zinc-800` borders, high-contrast white primary actions, and **zero top buttons** — Frigate instance switcher (`Home | Work`), Day/Night, Grid `1x/2x/3x`, Detections search & filters, and Scrub controls all sit within effortless one-handed thumb reach.
- **Zero WebView — Hardware `MediaCodec` Decoding**: Streams live cameras directly via RTSP TCP (`rtsp://host:8554/<stream>`) or Frigate's native go2rtc MSE fMP4 WebSocket (`/live/mse/api/ws`), with high-concurrency OkHttp dispatching (`maxRequestsPerHost = 48`), automatic Bearer/cookie auth, and muted-tile audio track disabling for instant `<0.4s` loading over LAN or WireGuard.
- **UniFi Protect-Style Vertical Scrub Timeline + Simultaneous Live Split**: Swipe effortlessly up/down with one thumb through hours of recorded footage while watching the live camera side-by-side. Features a left vertical tick ruler, continuous recording spine, color-coded event dots & duration bars, connector lines → detection icons → live event thumbnail cards, pinch-to-zoom (`1h` down to `5s` frame level), 1-tap Date/Time jump picker, `Start Here`/`Finish Here` clip export (with audio or losslessly muted), and `4x` multi-cam synchronized playback.
- **Verkada-Style Camera Mode Tabs (`Timeline | Motion | People | Vehicles | LPR`)**: Flip between the vertical timeline, 2-column visual clip thumbnail grids (with timestamp & duration pills), and a dedicated **LPR License Plate Recognition** feed with monospace plate search and 1-tap `Mark Plate Known`.
- **Reverse Proxies, Custom Header Auth, mTLS & Home Assistant Cloud (Nabu Casa)**:
  - **Custom HTTP Headers (Immich-style)** with 1-tap presets for **Pangolin** (`P-Access-Token-Id` / `P-Access-Token`), **Cloudflare Access** (`CF-Access-Client-Id` / `CF-Access-Client-Secret`), and `X-Api-Key` — sent automatically on all REST calls, go2rtc MSE WebSockets, VOD HLS streams, MP4 exports, and thumbnails.
  - **mTLS Client Certificates**: Import `.p12` / `.pfx` (PKCS#12) client certificates directly from Android storage with passphrase verification and Subject CN / expiry inspection.
  - **Reverse Proxy & Auto LAN ↔ External Failover**: Supports subpath reverse proxies (`https://host/frigate`), Reverse Proxy HTTP Basic Auth, strict CA or self-signed TLS toggle, and automatic failover from local LAN URL to External Proxy URL (and auto-switching RTSP → MSE WebSocket when off LAN).
  - **Home Assistant Cloud (Nabu Casa)**: Enter your local HA URL and/or your `https://<id>.ui.nabu.casa` Cloud URL (plus optional HA proxy headers) with automatic LAN ↔ Nabu Casa failover and built-in **Test HA / Cloud** verification.
- **Verkada Intercom Quick-Action Cards + Home Assistant Access**: Tap circular floating **Intercom Talk** and **Door Lock/Unlock** buttons directly on Outdoor/HA camera cards, monitor live `Online · Closed · Locked` status, trigger Camera TTS phrases, and toggle sirens, floodlights, and smart locks per Frigate site.
- **Full-Screen Live + PiP + Landscape Thumb-Edge Layout + Two-Way Audio + PTZ**: Double-tap any camera for full-screen live video with 5x pinch-to-zoom, **Picture-in-Picture (PiP)** floating mode, right-edge thumb controls in landscape, `HD Main / SUB` toggle, live audio listen, **Two-Way Audio Talk** (RTSP ONVIF/go2rtc G.711 backchannel), per-camera Frigate privacy toggles (`Detect`/`Record`/`Snapshots`), snapshot save & share, and automatic PTZ joystick + presets.
- **Known Vehicles & People + Event Search + Smart Snooze & Wi-Fi Auto-Mode**: Tap **Mark Known** on any unknown vehicle or person to label it (and sync sub-label to Frigate) and choose whether to be notified next time or silenced. Search & filter Frigate events by camera/label/text/date, star/retain or delete clips, snooze alerts in one tap (`15m`/`1h`/`4h`), and auto-mute on trusted Wi-Fi SSIDs (zero GPS drain).
- **Multi-Site Favorites, Custom Order, System Health, Biometric Lock & QR Backup**: Pin favorite cameras across all Frigate servers onto a unified **★ Favorites** wall, reorder cameras, monitor Frigate detector inference speed (`ms`) & storage, lock the app with fingerprint/face/PIN, and share/back up configs via **QR code or JSON**.
- **Optional Home Assistant Security Controls (Per Instance)**: Connect each Frigate instance to its own Home Assistant server (URL + Long-Lived Access Token) to toggle camera sirens/alarms, outdoor & indoor floodlights, smart locks, view door sensors, and trigger Camera TTS phrases.
- **Smart Background Notifications & Allowed Vehicles**: Configurable foreground alert monitor (per-instance, outdoor-only, people/vehicles/other, Night Mode schedule, per-camera mute, lock-screen quick action buttons) plus an **Allowed Vehicles** list supporting license plates, gallery car photos (visual matching), and 1-tap parked-car ignore.
- **Home Screen Widget**: Live outdoor snapshot + alert count + Home Assistant alarm/floodlight status right on your Android home screen.

## Quick Start

1. Download the latest APK from [Releases](https://github.com/JakeTheRabbit/frigview/releases) and install on Android 9+ (`minSdk 28`).
2. Open **FrigView** and tap **Configure Frigate** (or go to the **Settings** tab).
3. Enter your **Frigate URL** (e.g. `http://192.168.1.50:5000` or `https://192.168.1.50:8971`), optional **RTSP Base URL** (e.g. `rtsp://192.168.1.50:8554` for lowest latency), and optional Frigate login credentials.
4. *(Optional)* Expand **Connect Home Assistant** to add your HA URL, Long-Lived Access Token, and entity IDs for alarms, floodlights, locks, or TTS.
5. *(Optional)* Tap **+ Add** in **Settings → Frigate Instances** to add additional Frigate servers.

## Building from Source

Requires JDK 17+ and Android SDK (API 35):

```bash
# Set sdk.dir in local.properties, then:
gradle assembleRelease
```

The APK will be generated at `app/build/outputs/apk/release/app-release.apk`.
