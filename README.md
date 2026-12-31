# ČEZAR Camera 0.1.1 — Phase 1 hardening

This archive contains a hardened Phase 1 camera foundation. It is still an early prototype and has **not been device-tested** in this environment.

## Build

### GitHub Actions
1. Upload the contents of this directory to a GitHub repository (include the hidden `.github` directory).
2. Open **Actions → Build APK**.
3. Download the `cezar-camera-apk` artifact.

The workflow installs Android SDK 35, uses JDK 17 and builds both debug and release variants with the checked-in Gradle Wrapper.

### Local build
Requirements: JDK 17 and Android SDK Platform 35.

```bash
chmod +x ./gradlew
./gradlew assembleDebug
```

Debug APK: `app/build/outputs/apk/debug/app-debug.apk`.

The current release variant is signed with the debug signing configuration for test distribution only. Do not publish it to an app store. Configure a private release keystore before public distribution.

## Phase 1 functionality

- Camera2 camera enumeration, including physical camera IDs exposed by the device.
- Preview via `TextureView`, with rotation and aspect-ratio transform rather than stretching a landscape buffer into a portrait view.
- JPEG capture and optional DNG capture.
- RAW output is added to the capture session only when RAW saving is enabled; switching RAW on/off reconfigures the session.
- Manual ISO and exposure time when the selected camera advertises manual sensor support.
- Exposure compensation, manual focus where supported, and available AWB presets.
- Digital/Camera2 zoom where exposed by the camera characteristics, including API 29 crop-region fallback.
- Torch, grid and timer.
- Photo/DNG writes run on a dedicated I/O executor instead of the Camera2 callback thread.
- Camera callbacks that update UI status are dispatched to the main thread.

## Important limitations

- Camera capabilities depend on the Android vendor's Camera2 implementation. Third-party apps may not see every lens, full-resolution mode or vendor feature available to the stock camera.
- Physical camera outputs and RAW support vary by device. A failed RAW session falls back to JPEG.
- This phase does not implement multi-frame HDR, burst alignment, computational night mode, AI enhancement, AI upscaling, video, a full gallery or an editor.
- Zoom is constrained by the selected camera's reported capabilities. It is not optical zoom unless the hardware and Camera2 implementation provide it.
- The preview transform is designed for normal phone display orientations; verify front-camera mirroring and rotation on actual devices.

## Architecture

- `camera`: Camera2 controller, lens capabilities and MediaStore photo writer.
- `camera_controls`: Pro controls backed by CameraCharacteristics.
- `app`: Compose camera UI and preview.

## Next validation on OnePlus 13s

1. Check every exposed rear/front camera entry and whether each opens.
2. Verify preview orientation, aspect ratio and crop in portrait and landscape device orientations.
3. Test ISO and exposure changes while watching the actual preview and inspect EXIF values.
4. Test manual focus and AWB presets where advertised.
5. Test zoom at minimum, intermediate and maximum values.
6. Capture JPEG, then enable RAW and capture JPEG + DNG.
7. Check that repeated capture and lens switching do not freeze or crash the app.

Do not start Phase 2 until these checks pass. No AI model or computational photography stage is included yet.
