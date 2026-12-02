# Changelog

## Linex Cam 1.0.5

- Added a dedicated CINEMATIC video mode.
- Added video quality/FPS selection for Auto, 1080p30, 1080p60, 4K30 and 4K60, with supported-profile detection and conservative fallback.
- Added an in-camera Steady ON/OFF control for video recording.
- Added gyro sample capture and Media3 GPU post-processing for software rotational/small-pan stabilization when native video EIS is not dependable for the selected profile.
- Added post-recording cinematic RGB channel grading and contrast.
- Changed normal video recording to a temporary source file so post-processing can be applied before publishing to Gallery.
- Added safe original-video fallback if the export effect fails.
- Kept Live Photo motion MP4 in the LinexCam/Live folder and restored the user's flash setting after the still capture.
- Updated Android app version to versionCode 105 / versionName 1.0.5.

## Previous source notes

The project remains a CameraX-based native Android camera app. Hardware-dependent capabilities such as 4K60, flash, and EIS/OIS vary by device. Live Photo is saved as a normal JPG plus a separate MP4 companion, not as Apple's proprietary paired format.
