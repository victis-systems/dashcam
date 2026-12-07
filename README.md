# Dash Cam Life

A phone dashcam with a rolling video buffer. It records the road in short files, keeps only the last few minutes, and deletes older video as it goes. Press **Save clip**, or let a hard bump do it, and it keeps the time before and after as one video that stays until you delete it.

- Phone only. The internet permission is optional and is only ever used to send a bug report you write. Nothing else in the app goes online, and your data stays on your phone. Report a bug sends your words, the app version and the Android version to the Victis bug intake (bugs.victis.systems), only when you tap Send. No account, no cloud backup or device-to-device copy, no Google, no trackers. Video leaves the phone only if you copy it to the gallery or share it yourself.
- No microphone: the video has no sound.
- Kotlin, Android framework only (no AndroidX, no libraries). Android 8 and newer.
- Licence: Apache 2.0.

## How it works

Camera2 sends frames to the phone's H.264 encoder, which runs without stopping. Every 30 seconds the app starts a new MP4 file at the next key frame, so no frame is lost between files and each file plays on its own. The buffer keeps the newest files (3 to 30 minutes) and deletes the oldest. A save takes the files that overlap its window (time before and after the press), moves them out of the buffer, and joins them into one `clip.mp4` without re-encoding.

Files live in the app's private storage:

| Path | What |
| --- | --- |
| `files/buffer/<start ms>.mp4` | the rolling buffer |
| `files/saved/<date_time>/clip.mp4` | a saved clip |
| `files/saved/<date_time>/info.txt` | why and when it was saved |

The app always leaves 400 MB free on the phone and stops recording cleanly if it can't.

## Permissions

| Permission | Why |
| --- | --- |
| `CAMERA` | the video |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CAMERA` | keep recording with the screen off, with a notification |
| `POST_NOTIFICATIONS` | that notification, with Save and Stop buttons |
| `WAKE_LOCK` | keep the processor awake while recording |
| `WRITE_EXTERNAL_STORAGE` (Android 8 and 9 only) | copy a clip to the gallery |
| `INTERNET` (optional) | only to send a bug report you write |
| `ACCESS_NETWORK_STATE` | lets a bug report written offline send once the phone is back online |

## Building and checking

```
./gradlew assembleDebug testDebugUnitTest
./scripts/emulator-test.sh app/build/outputs/apk/debug/app-debug.apk
```

The emulator check needs an emulator with a camera (`-camera-back emulated`). It runs silent, uses 3-second files so it finishes in minutes, and checks recording, rolling, saving, bump saving, screen-off and background recording, stopping, the clips screen, the gallery copy, delete and settings. `scripts/mp4check.py` checks that every file it pulls is a finished, playable MP4.

GitHub Actions runs the build and the emulator check on pull requests to `main` and by hand.

Note: possible F-Droid upload.
