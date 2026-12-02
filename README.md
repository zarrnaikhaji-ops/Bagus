# Linex Cam 1.0.5 · GitHub build package

This ZIP contains the Kotlin Android project in `LinexCam/` and the GitHub Actions workflow in `.github/workflows/build-apk.yml`.

## Build APK from GitHub

1. Create a GitHub repository and open it in Codespaces.
2. Upload this ZIP into the Codespaces workspace and extract it at the repository root:

   ```bash
   unzip -o LinexCam-Android-Project-v1.0.5.zip -d .
   git add -A
   git commit -m "Update Linex Cam to 1.0.5"
   git push origin main
   ```

3. Open the repository's **Actions** tab. The workflow **Build Linex Cam APK** runs on push to `main`.
4. When it succeeds, download the `LinexCam-debug-apk` artifact, extract it, and install `app-debug.apk`.

The workflow installs Java 17, Gradle 8.9 and Android SDK platform/build tools 35. It builds `LinexCam/` and uploads the debug APK.

## What changed in 1.0.5

- Video Steady ON/OFF control in the camera screen.
- CameraX native stabilization when supported, plus gyro-based post-recording correction for profiles where native EIS is not dependable.
- Video quality/FPS presets: Auto, 1080p30, 1080p60, 4K30 and 4K60, with capability checks and fallback.
- Separate Cinematic mode with GPU color grading and contrast during export.
- Live Photo saves a still JPG and companion motion MP4; flash/torch blink is attempted only when the camera hardware allows it.
- Version set to `versionCode 105` / `versionName 1.0.5`.

## Important limits

4K60, flash, EIS/OIS and their combinations are device-dependent. CameraX requests a supported quality/FPS profile, but the camera HAL may negotiate a lower frame rate or resolution. The software stabilizer is gyro-based rotational and small-pan correction, not optical-flow stabilization; it cannot guarantee perfectly steady footage on every phone. Cinematic grading is a lightweight RGB/contrast grade, not a full professional LUT or AI enhancement. Android Live Photo is saved as separate JPG and MP4 files, not Apple's paired format.

The source ZIP has been checked for archive integrity, manifest XML validity and Kotlin parser syntax. A full Android Gradle build has not been run in this environment; GitHub Actions must confirm the APK build before treating it as a tested release.
