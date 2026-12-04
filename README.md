# TV Trackpad

Turn your Android phone into a **precision multitouch trackpad with an on-screen cursor** for controlling an external TV or monitor connected via USB-C / HDMI in extended/desktop mode, with no Bluetooth mouse or root required.

## Features

- **Smooth Multitouch Trackpad**:
  - **1-finger drag**: Move the pointer with configurable sensitivity and velocity-based acceleration.
  - **1-finger tap**: Left click.
  - **Double-tap & drag** *(or hold the Left Click button)*: Click-and-drag for selecting text, moving windows, or scrubbing timelines.
  - **2-finger tap**: Right click.
  - **2-finger drag**: Smooth continuous vertical and horizontal scrolling (with optional natural scroll).
  - **3-finger tap**: Middle click.
  - **Shake-to-find cursor**: Quickly wiggle your finger back and forth on the trackpad to temporarily enlarge the pointer (macOS-style) so you can spot it instantly on a large TV.
  - Built-in idle gesture hints directly on the trackpad surface.
- **High-Layer External Display Cursor**:
  - Renders a crisp, hardware-composited arrow pointer directly via **SurfaceFlinger** (`SurfaceControl` + `HardwareBuffer` / `BLASTBufferQueue`) from the Shizuku `shell` process at the top Z-layer (`Int.MAX_VALUE`), drawing above the taskbar, app drawer, and SystemUI without requiring any Accessibility Service.
  - Automatically falls back to a GPU-translated `TYPE_APPLICATION_OVERLAY` cursor sprite (`ExternalCursorOverlay`) if direct SurfaceFlinger attachment is unavailable.
  - Configurable **pointer size** (`0.6x-2.5x`, live preview on the TV) and **auto-hide fade-out** (`Off / 3s / 5s / 10s / 30s`), plus automatic hiding when backgrounding the app or locking your phone.
- **External Display Screenshot**:
  - One-tap camera button in the top bar captures a clean PNG screenshot of the external TV/monitor (automatically hiding the cursor during capture) and saves it straight to `Pictures/TVTrackpad` in your phone's Gallery with zero storage permissions required.
- **Media Remote Mode & Quick TV App Launcher**:
  - Toggle Media Mode to frame the compact trackpad between a **Quick TV App Launcher** strip on top and **Playback** (Rewind / Play-Pause / Fast Forward) + **Volume** (Vol- / Mute / Vol+ with hold-to-repeat) controls below.
  - Auto-detects installed streaming and media apps (Netflix, YouTube, Prime Video, Disney+, Max, Movistar+, Plex, Kodi, Jellyfin, VLC, Twitch, Spotify, and more) via Play-Store-safe `<queries>` declarations (no `QUERY_ALL_PACKAGES`), plus a `+` button to add custom apps and launch them directly onto the external display in fullscreen.
- **Android-Style 5-Icon Navigation & Full Unicode Keyboard Bar**:
  - Clean vector icons for **Media Mode**, **Back**, **Apps** (`KEYCODE_ALL_APPS`), **Recents**, and a collapsible **Keyboard** bar supporting ASCII and full Unicode text (accents, `ñ`, symbols, and emojis) while preserving your clipboard.
- **OLED Dim Mode**: Switches the trackpad UI to pure black (`#000000`) and dims all controls without overriding your system brightness, so your phone doesn't light up a dark room while watching movies.
- **Auto Display Detection & Multi-language UI**: Automatically detects external displays and resolution/rotation changes, with built-in **English** and **Spanish** localization.

## Screenshots

<p align="center">
  <img src="https://github.com/user-attachments/assets/15211acf-2ae3-4886-978c-df3114b2da6f" alt="TV Trackpad screenshot 1" width="260" />
  &nbsp;&nbsp;
  <img src="https://github.com/user-attachments/assets/9aa643e6-e3a5-4996-8487-a995a3d59183" alt="TV Trackpad screenshot 2" width="260" />
</p>

## Requirements

- **Android 10 or higher** (`minSdk 29`) on a device that supports video output over USB-C / HDMI (DisplayPort Alt Mode) in extended/desktop mode.
- **[Shizuku](https://shizuku.rikka.app/)** installed and running (via Wireless Debugging or ADB, no root needed).

> **Note for MIUI / HyperOS (Xiaomi) users:** You may also need to enable **USB debugging (Security settings)** in Developer Options so `shell` can inject input events.

## Installation

1. Download the latest APK from the [Releases](https://github.com/Sirul/tv-trackpad/releases) page and install it on your phone.
2. Start **Shizuku** (via Wireless Debugging or ADB).
3. Open **TV Trackpad** and grant Shizuku permission when prompted.
4. Connect your phone to a TV or monitor over USB-C / HDMI in extended/desktop mode.

## How It Works

TV Trackpad binds a Shizuku `UserService` running with `shell` (UID 2000) privileges to inject `SOURCE_MOUSE` `MotionEvent`s and `KeyEvent`s directly to the external display's `displayId` via `IInputManager.injectInputEvent` (with cached reflection and `oneway` Binder IPC delta coalescing for low-latency 120Hz tracking), and to launch media apps directly onto the external display via `am start --display <id>`. For rendering, `SurfaceFlingerCursorOverlay` creates a `SurfaceControl` directly on the external display's `layerStack` at `Int.MAX_VALUE` (uploading the arrow sprite via `HardwareBuffer` on Android 13+, `BLASTBufferQueue` on Android 12, or `Surface` on Android 10-11) so the pointer sits above the taskbar and SystemUI without any Accessibility Service. If direct SurfaceFlinger attachment is not available on a device, TV Trackpad seamlessly falls back to an app-side GPU-translated `TYPE_APPLICATION_OVERLAY` sprite (`ExternalCursorOverlay`).

## Building from Source

### Prerequisites
- JDK 17+
- Android SDK (API 35)

### Build
```bash
git clone https://github.com/Sirul/tv-trackpad.git
cd tv-trackpad
./gradlew assembleRelease
```
The R8-optimized APK (~2.1 MB) will be located at `app/build/outputs/apk/release/app-release.apk`.

## Contributing

Contributions, bug reports, and feature requests are welcome! Feel free to open an [issue](https://github.com/Sirul/tv-trackpad/issues) or submit a pull request.

## License

This project is licensed under the [MIT License](LICENSE).
