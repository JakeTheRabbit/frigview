# FrigView — Fast Native Android Viewer for Frigate NVR + Home Assistant

A blazing-fast, native Android app (Kotlin + Jetpack Compose + AndroidX Media3 hardware `MediaCodec`) designed as a zero-WebView alternative to the Frigate web UI — built for **one-handed bottom-thumb use**, instant camera loading over LAN or WireGuard, **unlimited Frigate instances**, and optional **Home Assistant** security controls.

<p align="center">
  <img src="docs/media/demo.gif" alt="FrigView Animated Demo" width="320" />
</p>

## Screenshots

| Live Wall (One-Handed Thumb UI) | Split Scrub + Live Simultaneously | Security + Home Assistant |
| :---: | :---: | :---: |
| ![Live Wall](docs/media/live-wall.png) | ![Split Scrub + Live](docs/media/split-scrub.png) | ![Security + HA](docs/media/security-ha.png) |

| Full-Screen Live + 5x Zoom + PTZ | Persistent Alerts Inbox |
| :---: | :---: |
| ![Full-Screen PTZ](docs/media/fullscreen-ptz.png) | ![Alerts Inbox](docs/media/alerts-inbox.png) |

## Highlights

- **Zero WebView — Hardware `MediaCodec` Decoding**: Streams live cameras directly via RTSP TCP (`rtsp://host:8554/<stream>`) or Frigate's native go2rtc MSE fMP4 WebSocket (`/live/mse/api/ws`), with automatic self-signed TLS and Frigate login cookie/Bearer auth support.
- **Unlimited Frigate Instances**: Starts with one clean instance; add, rename, or remove as many Frigate servers as you like (e.g. *Home*, *Work*, *Cabin*) and flick between them with a single horizontal swipe or bottom pill tap.
- **One-Handed Bottom-Thumb UI**: Every control — server switcher, Day/Night mode, camera group filters, recent clips, scrub timeline, Home Assistant security buttons, and Back buttons — lives in the bottom thumb zone.
- **Simultaneous Split Scrub + Live & Custom Range Export**: Scrub Frigate VOD HLS recordings (`-10s`, `+10s`, `1x/2x/4x`, Prev/Next event jump, multi-day quick picker, event-marked timeline bar) while watching the live feed right underneath. Tap **Set Start** / **Set End** to highlight any custom time range on the timeline and export/share MP4 clips **with audio** or **losslessly muted (No Audio)** via native `MediaMuxer`.
- **Full-Screen Landscape + 5x Pinch-to-Zoom + Two-Way Audio + PTZ**: Double-tap any camera for full-screen live video with pinch-to-zoom & pan, `HD Main / SUB` stream toggle, live audio listen, **Two-Way Audio Talk** (RTSP ONVIF/go2rtc G.711 backchannel), snapshot/MP4 clip save & share, and an automatic PTZ joystick + preset bar for PTZ cameras.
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
