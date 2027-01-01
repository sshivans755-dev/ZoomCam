# ZoomCam 📸

A minimal Android camera app with **zoom on both the front and back cameras**.

## Features

- **Pinch-to-zoom** on the viewfinder (works on front *and* back cameras)
- **Zoom slider** with a live zoom-level readout (e.g. `2.4x`), range taken from the camera hardware
- **Switch button** 🔄 between front and back cameras
- **Shutter** 📸 — photos are saved to your gallery in `Pictures/ZoomCam`
- **Flash toggle** ⚡ (off → on → auto)
- Runtime permissions handled (camera; storage only needed on Android 9 and below)

## Requirements

- **Android Studio** (Koala or newer) — install from https://developer.android.com/studio
  - It bundles a JDK, so no separate Java install is needed
- A phone with Android 7.0 (API 24) or newer
- A USB cable (or wireless debugging) to install the app

## Build & run

1. Open Android Studio → **Open** → select this `ZoomCam` folder.
2. Wait for Gradle sync to finish (it downloads dependencies on first run).
3. Plug in your phone (enable **Developer options → USB debugging**).
4. Press **Run ▶** and pick your device.

Or from a terminal (with Android SDK + a device connected):

```powershell
.\gradlew assembleDebug
adb install app\build\outputs\apk\debug\app-debug.apk
```

## How the zoom works

- `CameraX` exposes `CameraInfo.zoomState` (min/max/actual zoom ratio) for whichever
  camera is bound — front and back alike — so the slider range adapts automatically.
- Pinch gestures go through Compose's `detectTransformGestures`, whose `zoom`
  parameter is the per-event scale change; we multiply the camera's current
  `zoomRatio` by it and clamp to the hardware limits.
- `CameraControl.setZoomRatio()` applies the value; the `zoomState` observer keeps
  the UI in sync if the camera clamps it.

## Project layout

```
ZoomCam/
├── app/src/main/java/com/zoomcam/app/
│   ├── MainActivity.kt     # permissions + app entry
│   └── CameraScreen.kt     # preview, pinch zoom, slider, capture, camera switch
├── app/src/main/AndroidManifest.xml
└── build.gradle.kts / settings.gradle.kts
```
