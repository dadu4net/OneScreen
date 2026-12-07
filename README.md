# OneScreen — USB Second Display for OnePlus 3T (Windows & macOS)

Turn your **OnePlus 3T** into a crisp **1920×1080 @ 60 FPS** low-latency second monitor over USB for both **Windows** and **macOS**, complete with touchscreen mouse & scroll control.

---

## Features

- **Tailored for OnePlus 3T**:
  - `minSdk 24` (Android 7.0) → works on stock OxygenOS (7/8/9) and custom ROMs (LineageOS Android 10–14+).
  - Hardware-accelerated H.264 decoding via Snapdragon 821's `MediaCodec` (`OMX.qcom.video.decoder.avc`) with realtime priority.
  - Pure `#000000` AMOLED black standby UI to protect the OnePlus 3T's Optic AMOLED display.
- **USB-Only Low Latency**: Streams over USB-C via `adb forward` (no Wi-Fi lag, no router required).
- **Windows & macOS Host**: Single cross-platform host using FFmpeg (`gdigrab` on Windows, `avfoundation` + Apple `h264_videotoolbox` on macOS).
- **Touchscreen Control**:
  - **1-finger tap / drag**: Left-click and drag
  - **2-finger tap**: Right-click
  - **2-finger drag**: Scroll wheel
  - **3-finger tap**: Open HUD menu (toggle Touch, FPS/Bitrate Stats, Portrait/Landscape, Disconnect)

---

## 1. Install on OnePlus 3T

1. On your OnePlus 3T, enable **Developer Options**:
   - **Settings → About phone → tap Build number 7 times**.
2. Enable **USB Debugging**:
   - **Settings → Developer options → USB debugging → ON**.
3. Connect the OnePlus 3T to your PC/Mac via USB-C and accept the **"Allow USB debugging"** prompt on the phone.
4. Install the prebuilt APK:
   ```bash
   adb install android/app/build/outputs/apk/debug/app-debug.apk
   ```
5. Open **OneScreen** on your OnePlus 3T. It will show `Waiting for USB host on port 27183…`.

---

## 2. Install Desktop Prerequisites

### Windows
1. Install **Python 3.9+**, **FFmpeg**, and **ADB (Android Platform Tools)**:
   ```powershell
   winget install Python.Python.3.12 Gyan.FFmpeg Google.PlatformTools
   ```
2. Install optional touch-to-mouse support:
   ```powershell
   pip install -r host/requirements.txt
   ```
3. *(Recommended for Extended Display)* Install the free open-source **Virtual Display Driver** ([Virtual-Display-Driver](https://github.com/itsmikethetech/Virtual-Display-Driver)) to add a virtual `1920×1080 @ 60 Hz` second monitor in Windows Display Settings.

### macOS
1. Install **FFmpeg** and **ADB** via Homebrew:
   ```bash
   brew install ffmpeg android-platform-tools
   ```
2. Install optional touch-to-mouse support:
   ```bash
   pip3 install -r host/requirements.txt
   ```
3. Grant **Screen Recording** (and **Accessibility** for touch control) permission to your Terminal app in **System Settings → Privacy & Security**.
4. *(Recommended for Extended Display)* Install **BetterDisplay** (free virtual screen feature) and create a `1920×1080` virtual display to extend your Mac desktop onto your OnePlus 3T.

---

## 3. Start Streaming Over USB

- **Windows**: Double-click `host/start-windows.bat` (or run `python host/onescreen_host.py --display 2`).
- **macOS**: Run `./host/start-macos.sh` (or `python3 host/onescreen_host.py --display 2`).

### Useful Host CLI Options
```bash
# List all physical and virtual displays
python3 host/onescreen_host.py --list-displays

# Stream display #2 at 1920x1080 @ 60 FPS, 15 Mbps using NVIDIA NVENC on Windows
python3 host/onescreen_host.py --display 2 --resolution 1920x1080 --fps 60 --bitrate 15M --encoder h264_nvenc

# View-only mode (disable touch input forwarding)
python3 host/onescreen_host.py --display 2 --no-input
```

---

## Building from Source

```bash
cd android
gradle assembleDebug testDebugUnitTest
```
The APK is generated at `android/app/build/outputs/apk/debug/app-debug.apk`.
