# GrayPipe

GrayPipe is a minimal YouTube client for Android that requires no sign-in.
Paste a YouTube video link and tap **Play video**, or share the link to GrayPipe from another app. Tap the video for playback controls.

Double-tap the left or right side to seek by 10 seconds. Keep tapping to add more steps. Hold for 2× playback and release to restore the previous speed. Swipe vertically on the left to adjust brightness for this player or on the right to change device media volume.

Tap the resolution or speed to open an in-player menu. Tap outside it or press Back to dismiss. Tap Copy to copy the video link without a timestamp. Hold Copy to copy a link at the displayed time or share the plain link through Android. Tap CC to select an available subtitle language or turn subtitles off. The speaker mutes just this video. Open **⋮** to choose an audio track or jump to a chapter. Tap a truncated title to expand it.

Drag the timeline to preview the time, chapter and a thumbnail when available. Short vertical marks separate chapters. Back exits fullscreen or returns to the link field. Playback requires internet access.

Audio continues when the screen is off or GrayPipe is in the background. Use headset buttons or Android media controls to pause and resume. Closing the video or swiping GrayPipe away from recent apps stops playback. Background playback can still use video data.

Public live broadcasts open in the same player. A red dot beside **LIVE** on the timeline marks the current broadcast. After rewinding, a gray dot and negative time show how far behind you are. Tap **LIVE** to catch up. If YouTube provides a rewind window you can seek within it. Live playback currently uses the default audio and omits captions, chapter markers and preview thumbnails. Holding Copy on a broadcast opens the share sheet.

This prototype plays public videos without sign-in. It ignores link timestamps and playlists. Auto prefers up to 1080p. The quality menu also offers individual resolutions when available. If all profiles fail, **Retry** starts a new attempt from the saved position.

See [Architecture](architecture.md) for the current milestone, playback flow and testing strategy.

## Modules

- `:core` defines the application's models and interfaces.
- `:youtube` houses the YouTube integration and depends on `:core`.
- `:app` contains the Android app built with Jetpack Compose.

## Run tests on Linux

With JDK 25 installed, run the JVM tests without the Android SDK or an emulator.
The first Gradle run requires internet access to download dependencies.

```sh
./gradlew -PjvmOnly test
```

The default tests run without contacting YouTube. To check a public video against YouTube explicitly, run the following task. It checks direct tracks, HLS playlists and segments after a simulated primary failure, chapter discovery, subtitle tracks and text, preview images and an alternate audio stream. The live tests use real YouTube traffic and do not decode the streams.

```sh
./gradlew -PjvmOnly :youtube:liveTest
```

The network checks include an active broadcast. If it goes offline, pass another public broadcast ID with `-PbroadcastId=VIDEO_ID`. To run only that check, use `./gradlew -PjvmOnly :youtube:liveTest --tests "*readsActiveBroadcastThroughResolver"`.

For Android playback diagnostics use `adb logcat -s GrayPipePlayback`. The app logs profile attempts, timing, playback errors and recovery choices without media URLs or headers.

## Build the Android app

Install Android SDK Platform 37.2 and Android SDK Build Tools 37.0.0.
Set `ANDROID_HOME` to the SDK directory, then run the debug build.

```sh
./gradlew :app:assembleDebug
```

Gradle writes the APK to `app/build/outputs/apk/debug/app-debug.apk`.
