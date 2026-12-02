# Linex Cam 1.0.5

Native Android camera project in Kotlin using CameraX. The repository includes a GitHub Actions workflow to build a debug APK from the `LinexCam/` Android project.

## 1.0.5 changes

- Immersive camera UI with the Android system bars hidden during camera use; a downward swipe from the top edge reveals them temporarily.
- Camera screen uses the `LINEX CAM` title and the minimal dark layout.
- Smooth zoom preset transitions (`0.5x`, `1x`, `1.5x`, `2x`, `5x`), pinch zoom and tap-to-focus, limited by the active camera's supported zoom range.
- PHOTO, LIVE, VIDEO and CINEMATIC modes.
- Live Photo saves a processed JPG and a companion motion MP4 in `Pictures/LinexCam/Live` and `Movies/LinexCam/Live`. A still-photo flash is requested when a flash unit exists, with a short torch blink included in the motion clip when the camera permits torch use.
- Linex Steady can be switched ON/OFF from the video controls. It requests CameraX native stabilization when supported. If native video stabilization is not dependable for the selected high-resolution/high-frame-rate profile, the app records gyroscope samples and applies a GPU-based rotational/small-pan correction after recording.
- Video quality presets: Auto, 1080p30, 1080p60, 4K30 and 4K60. The app queries the active camera's supported quality and frame-rate ranges and falls back to a supported profile if binding fails.
- Cinematic mode exports the video with a restrained channel-based color grade and contrast effect. Steady is applied in the same export when software correction is available and enabled.
- Photos are saved to `Pictures/LinexCam`; videos are saved to `Movies/LinexCam`.
- Video post-processing failure does not discard the recording: the original video is saved instead and the app reports that the effect could not be applied.

## Device-dependent behavior

4K, 60 FPS, flash, native EIS/OIS, and the combination of these features depend on the phone's camera sensor, camera HAL, codec, supported stream combinations, and thermal/performance limits. The quality and FPS selectors request a supported profile; Android may negotiate a lower profile. 4K60 cannot be guaranteed on every phone.

The software Steady path is gyro-based rotational and small-pan correction with a crop margin. It is not optical-flow stabilization and cannot remove all translation, rolling-shutter distortion, or motion blur. The preview may look shaky while the exported result is corrected. A phone without a gyroscope cannot use this software path. Native OIS is a lens/hardware feature and cannot be emulated by an app.

Cinematic color grading is a real post-recording GPU effect, but it is a lightweight RGB/contrast grade, not a full professional LUT, depth-aware portrait video, or AI image enhancement. No AI super-resolution or denoise model is bundled.

Android does not have one universal Apple Live Photo format. Linex Live stores a regular JPEG and a separate motion MP4, so gallery apps may show them as two items rather than one paired Live Photo.

## Build APK with GitHub Actions

1. Create a GitHub repository.
2. Extract the ZIP into the repository root. Keep the `.github/workflows/build-apk.yml` file at the repository root and keep the Android app folder named `LinexCam/`.
3. Commit and push to the `main` branch.
4. Open **Actions** and run **Build Linex Cam APK**, or let the push trigger it.
5. Download the `LinexCam-debug-apk` artifact after the workflow succeeds.
6. Extract the artifact ZIP and install `app-debug.apk` on Android.

The workflow installs Java 17, Gradle 8.9 and Android SDK platform/build tools 35, then runs `gradle -p LinexCam --no-daemon assembleDebug`.

## Local build

Requires JDK 17, Gradle 8.9 and Android SDK platform 35:

```bash
gradle -p LinexCam assembleDebug
```

APK output:

```text
LinexCam/app/build/outputs/apk/debug/app-debug.apk
```

This is a debug APK. A public production release still needs release signing, privacy disclosures, and testing on physical devices across camera manufacturers.
