# FrigView — Fast Native Android Viewer for Frigate NVR + Home Assistant

A blazing-fast, battery-conscious native Android app (Kotlin + Jetpack Compose + AndroidX Media3 hardware `MediaCodec`) built as a zero-WebView alternative to the Frigate web UI — designed for **instant camera loading**, **strict multi-site profile isolation**, **reverse proxies / Pangolin / Cloudflare / mTLS**, **Home Assistant Link (Nabu Casa)**, and **effortless one-handed scrubbing**.

<p align="center">
  <img src="docs/media/demo.gif" alt="FrigView v2.3.6 Animated Demo" width="320" />
</p>

## Screenshots (v2.3.6 — Zero-Scroll Home Console, Full-Day Scrub & Smart Eco)

| Live Wall (Compact Alert, Show/Hide & Eco) | Full-Day Vertical Scrub + Always-On In/Out | Review with Camera & Area Filters + Swipe Undo |
| :---: | :---: | :---: |
| ![Live Wall](docs/media/live-wall.png) | ![Vertical Scrub + Live Split](docs/media/split-scrub.png) | ![Alerts Inbox](docs/media/alerts-inbox.png) |

| LPR License Plate Recognition | Zero-Scroll Home Console (Drag/Resize + Doors) | Unobstructed Full-Screen Live + PTZ |
| :---: | :---: | :---: |
| ![LPR Plates](docs/media/lpr-plates.png) | ![Home Security Console](docs/media/security-ha.png) | ![Full-Screen PTZ](docs/media/fullscreen-ptz.png) |

## Highlights

- **Zero-Scroll Home Security Console (`v2.3.6`)**:
  - One-screen dashboard designed for when you're home — pick your outdoor (or any) cameras, **drag and drop to reorder** them, and **expand or shrink individual cameras** (`S / M / L / XL` full-width) while everything stays fit on a single non-scrolling screen.
  - Dedicated **Two-Way Audio (`Talk`)**, **Look back**, **PTZ/Full**, and optional per-camera **Light & Siren** controls right underneath each camera.
  - Fixed bottom 4-key dock for **Front Door**, **Entrance Door**, **All Cameras Siren**, and **All Floodlights** (configurable right on the screen; supports `lock.*`, `button.*`, `switch.*`, `cover.*`, and `script.*` Home Assistant entities).
- **Full-Day (24h) Scrubbing, Always-On Clip In/Out & Double-Tap Maximize**:
  - Tap any camera on the Live wall to open unobstructed **Full-Screen Live** first (PTZ controls sit cleanly below the video, never covering it), then tap **Look back** to enter Scrub. **Double-tap a camera** on the wall to go straight to Scrub.
  - **Double-tap either the Recorded or Live video** inside Scrub to maximize just that feed (double-tap again or press Back to return to Split).
  - Zoom the vertical timeline anywhere from **a whole 24-hour day down to 5 seconds**, **tap or drag anywhere** across continuous or motion recordings (high-contrast blue continuous recording spine). Tap a marker to play what it marks, or let go where nothing was recorded to land on the nearest clip. Mark **`Set In` / `Set Out` / `Save` / `Share`** anywhere on any footage — always visible at the bottom.
  - Tap the camera badge (`Driveway ▾`) inside Scrub to jump to any other camera on the same site at the exact same timestamp.
- **Review Tab with Camera & Area Filters + 2-Way Swipe-to-Dismiss + Show/Hide Cameras**:
  - Filter both **Alerts** and **Everything** by **Camera** or **Area** (Outdoor, Frigate groups, and Frigate zones), swipe alerts left/right to dismiss with a 4-second **Undo** bar (synced two-way with Android notifications), and hide/show individual cameras on the main Live wall per site.
- **10× Battery & Runtime Performance Architecture**:
  - **Visible-Only Live Decoder Pool + Instant Snapshot Hydration**: Shows `/api/<cam>/latest.jpg` in `<80ms` while streams connect, decodes only visible cameras (+ 2-slot LRU warm cache), and releases decoders within 3s of backgrounding.
  - **1-Tap Smart Eco Mode (`Eco` / `Live`)**: Runs idle tiles as low-power snapshots (~10× less battery & mobile data) and **automatically promotes any camera to live video the instant motion is detected**.
  - **Push-Driven WebSocket Alerts + Shared OkHttp Core + Parallel Home Assistant**: Persistent Frigate `/ws` alerts (12× fewer idle HTTP radio wakeups), 5-minute TTL LAN ↔ Proxy cache, parallel Home Assistant entity sync, Coil 20% RAM + 64 MB disk cache, `<1ms` in-place Scrub mute, and 120fps integer timeline ruler.
- **Easy Bare-Hostname Setup, Reverse Proxies, mTLS & Home Assistant Link**:
  - Just type `frigate.home` or `homeassistant.local` (no need to type `https://` or port numbers on a phone keyboard — FrigView tries the common ports for you, or skips guessing if you enter a full URL). Your login is never sent while it looks. Addresses outside your home network must use `https://`. If a home server only offers `http://`, type the full `http://` address or turn on **Allow unencrypted logins**.
  - Custom HTTP headers (**Pangolin**, **Cloudflare Access**, `X-Api-Key`), `.p12`/`.pfx` **mTLS client certificates**, Reverse Proxy Basic Auth, subpath proxies, strict per-site profile isolation, **Home Assistant Link (Nabu Casa)** failover, two-way talk (go2rtc / ONVIF / native Reolink), biometric lock, password-protected backups, and settings sharing by QR code.

## Quick Start

1. Download the latest APK from [Releases](https://github.com/JakeTheRabbit/frigview/releases) and install on Android 9+ (`minSdk 28`).
2. Open **FrigView** → **Settings** and enter your Frigate hostname or URL (e.g. `frigate.home` or `http://192.168.1.50:5000`).
3. *(Optional)* Expand **Away from home** to add an external proxy URL, **Pangolin / Cloudflare / custom headers**, Basic Auth, or a `.p12`/`.pfx` **mTLS client certificate**.
4. *(Optional)* If your server uses its own (self-signed) certificate, tap **Test**. FrigView shows you the certificate to check and accept once, and asks again if it ever changes.
5. *(Optional)* Expand **Home Assistant** to add your local Home Assistant hostname/URL and/or **Home Assistant Link (Nabu Casa)** address, Long-Lived Access Token, and door/light/siren entities.
6. *(Optional)* Use **Settings** → **Back up or move settings** to save everything, logins included, to a file that only opens with your password.

## Building & Testing from Source

Requires JDK 17+, Gradle 8.11.1 and Android SDK (API 36):

```bash
# Set sdk.dir in local.properties, then:
gradle testDebugUnitTest   # Unit and network tests, on this computer
gradle connectedDebugAndroidTest   # On-device tests against a fake server. Emulator only: wipes FrigView's settings
gradle assembleRelease     # Outputs app/build/outputs/apk/release/app-release-unsigned.apk
gradle bundleRelease       # Outputs app/build/outputs/bundle/release/app-release.aab (for Google Play)
```

### Signing a release

Without a release key the APK and bundle come out unsigned. They are never signed with the debug key. To sign them, create `signing.properties` in the project root (git ignores it):

```properties
storeFile=C:/path/outside/the/repo/frigview-upload.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Or set `FRIGVIEW_STORE_FILE`, `FRIGVIEW_STORE_PASSWORD`, `FRIGVIEW_KEY_ALIAS` and `FRIGVIEW_KEY_PASSWORD`.

Releases up to v2.3.6, and the v2.4.0 test builds, were signed with a debug key, so Android won't install a properly signed version over them. Export your settings (with logins included), uninstall the old version, install the new one, then import. That export has no password, so delete it once the import has worked, and save a password-protected backup from the new version instead.

Known problems in the libraries are listed in [docs/dependencies.md](docs/dependencies.md).

## Privacy

FrigView talks only to the servers you add. Read the [privacy policy](docs/privacy.md), also in the app under Settings.
