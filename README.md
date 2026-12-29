# FrigView — Fast Native Android Viewer for Frigate NVR + Home Assistant

A blazing-fast, battery-conscious native Android app (Kotlin + Jetpack Compose + AndroidX Media3 hardware `MediaCodec`) built as a zero-WebView alternative to the Frigate web UI — designed for **instant camera loading**, **strict multi-site profile isolation**, **reverse proxies / Pangolin / Cloudflare / mTLS**, **Home Assistant Cloud (Nabu Casa)**, and **effortless one-handed scrubbing**.

<p align="center">
  <img src="docs/media/demo.gif" alt="FrigView v2.3.0 Animated Demo" width="320" />
</p>

## Screenshots (v2.3.0 — shadcn Dark Neutral + Geist + Smart Eco & Spacious Scrub)

| Live Wall (Compact Swipe Alert + Eco Mode) | Spacious Vertical Scrub + Camera Switcher | Swipe-to-Dismiss Alerts + Undo |
| :---: | :---: | :---: |
| ![Live Wall](docs/media/live-wall.png) | ![Vertical Scrub + Live Split](docs/media/split-scrub.png) | ![Alerts Inbox](docs/media/alerts-inbox.png) |

| LPR License Plate Recognition | Home Assistant Cloud + Two-Way Intercom | Full-Screen Live + 5x Zoom + PTZ |
| :---: | :---: | :---: |
| ![LPR Plates](docs/media/lpr-plates.png) | ![Intercom + HA Cloud](docs/media/security-ha.png) | ![Full-Screen PTZ](docs/media/fullscreen-ptz.png) |

## Highlights

- **10× Battery & Runtime Performance Architecture (`v2.3.0`)**:
  - **Visible-Only Live Decoder Pool + Instant Snapshot Hydration**: Displays `/api/<cam>/latest.jpg` in `<80ms` while the stream negotiates—zero black tiles or spinner walls. Only allocates hardware decoders for visible cameras (+ a tiny 2-slot LRU warm cache for Scrub/Fullscreen handoff) and releases within 3 seconds of backgrounding.
  - **1-Tap Smart Eco Mode (`Eco` / `Live`)**: Runs idle camera tiles as ultra-low-power 3.5s snapshots (zero hardware video decoders, ~10× less battery & mobile data) and **automatically promotes any camera to full live video the instant motion is detected**.
  - **Push-Driven WebSocket Alert Monitor**: Keeps one lightweight Frigate `/ws` socket per monitored site for sub-second alert delivery with **12× fewer idle HTTP radio wakeups** than polling, plus bounded exponential backoff (`10s → 60s`) when offline.
  - **Shared OkHttp Core + Parallel Home Assistant + Coil Disk/RAM Cache**: Shares a single `ConnectionPool` & `Dispatcher` across all sites (zero REST keepalive pings, 45s WS pings), caches LAN ↔ Proxy resolution with a 5-minute TTL, fetches all Home Assistant security entities in parallel (~5× faster), caches images in 20% RAM + 64 MB disk, and writes settings off the UI thread.
  - **Instant `<1ms` Scrub Mute & 120fps Timeline Ruler**: Toggling playback audio mutates Media3 `DefaultTrackSelector` in-place with zero re-buffering, and a zero-allocation integer clock formatter keeps vertical timeline scrubbing locked at 120fps.
- **Strict Multi-Site Profile Isolation**: Switch between unlimited Frigate servers (`Home`, `Work`, etc.) and keep **Alerts**, unread badge counts, **Clear all**, **Favorites**, **Known vehicles/people**, **Cameras**, and the **Home Screen Widget** cleanly separated per site.
- **2-Way Synced Swipe-to-Dismiss Alerts + Undo**: Flick any alert card left or right in **Review** (or on the slim 1-line Live alert strip) to dismiss instantly with haptic feedback and a 4-second **Undo** bar. Swiping away an Android notification in the phone shade clears it in-app too—and dismissing it in-app clears the phone notification.
- **Spacious UniFi-Style Vertical Scrub Timeline + Live Split + 1-Tap Camera Switcher**:
  - Compact 2-row bottom control deck with an on-demand **Clip Trim** bar (`Start here`, `End here`, frame step `‹`/`›`, Audio ON/Silent, `Save`, `Share`) maximizes vertical scrubbing room.
  - Tap the top-left camera badge (`Driveway ▾`) inside Scrub to jump to any other camera on the same site **at the exact same timestamp**.
  - Includes pinch-to-zoom (`1h` down to `5s`), Date/Time jump picker, 4-camera synchronized playback, and `Timeline | Motion | People | Vehicles | Plates` mode tabs.
- **Reverse Proxies, Custom Header Auth, mTLS & Home Assistant Cloud (Nabu Casa)**:
  - **Custom HTTP Headers (Immich-style)** with 1-tap presets for **Pangolin** (`P-Access-Token-Id` / `P-Access-Token`), **Cloudflare Access** (`CF-Access-Client-Id` / `CF-Access-Client-Secret`), and `X-Api-Key` — applied across REST calls, go2rtc MSE WebSockets, VOD HLS streams, MP4 exports, and thumbnails.
  - **mTLS Client Certificates**: Import `.p12` / `.pfx` client certificates from Android storage with passphrase check and Subject CN / expiry inspection.
  - **Auto LAN ↔ External Proxy Failover**: Supports subpath proxies (`https://host/frigate`), Reverse Proxy Basic Auth, strict CA or LAN self-signed TLS toggle, and automatic failover from LAN RTSP to external MSE WebSockets off-network.
  - **Home Assistant Cloud (Nabu Casa)**: Add `https://<id>.ui.nabu.casa` (or external HA proxy + headers) alongside your local HA URL with automatic LAN ↔ Cloud failover and **Test HA / Cloud**.
- **Two-Way Audio Talk (go2rtc / ONVIF / Reolink Native), PTZ, Biometric Lock & QR Backup**:
  - Full-screen live view with 5× pinch-to-zoom, Picture-in-Picture (PiP), `HD Main / SUB` switch, Two-Way Audio Talk (including native Reolink Baichuan backchannel), per-camera Frigate privacy toggles (`Detect`/`Record`/`Snapshots`), hold-to-move PTZ + presets, trusted Wi-Fi auto-mute, biometric app lock, and secret-safe QR/JSON config backup.

## Quick Start

1. Download the latest APK from [Releases](https://github.com/JakeTheRabbit/frigview/releases) and install on Android 9+ (`minSdk 28`).
2. Open **FrigView** → **Settings** and enter your **Address at home** (e.g. `http://192.168.1.50:5000`) and optional **RTSP** address (`rtsp://192.168.1.50:8554`).
3. *(Optional)* Expand **Away from home** to add an external reverse proxy URL, **Pangolin / Cloudflare / custom headers**, Basic Auth, or a `.p12`/`.pfx` **mTLS client certificate**.
4. *(Optional)* Expand **Home Assistant** to add your local HA URL and/or **Home Assistant Cloud (Nabu Casa)** URL, Long-Lived Access Token, and lock/floodlight/siren/TTS entities.

## Building & Testing from Source

Requires JDK 17+ and Android SDK (API 35):

```bash
# Set sdk.dir in local.properties, then:
gradle testDebugUnitTest   # Runs 46 JVM unit, network & performance tests
gradle assembleRelease     # Outputs app/build/outputs/apk/release/app-release.apk
```
