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

### Check a specific video

The optional Linux decoder uses Python 3 and PyAV. It receives temporary media URLs or SABR fragments through a pipe. Activate the environment in the same shell as Gradle.

```sh
python3 -m venv /tmp/graypipe-av
source /tmp/graypipe-av/bin/activate
python3 -m pip install av==19.1.0
./gradlew -PjvmOnly :youtube:diagnose '-Pvideo=https://youtu.be/16MMUCSy2s0'
```

Pass a URL or video ID with `-Pvideo`. The default check plays up to 120 seconds in real time and samples three seek positions on recorded videos. HLS checks decode selected segments and follow playlist updates on active broadcasts. Shorten the run with `-Pseconds=15` or set a duration from 1 to 600 seconds. Each profile can consume substantial bandwidth.

By default the check stops at the first playable source. Use `-Pprofile=visionos-direct`, `visionos-hls`, `ios-producer-hls`, `samsung-direct`, `ios-combined` or `visionos-sabr` to isolate a source. The stricter `-Pprofile=all` checks each profile in turn and requires every one to pass. Some videos only work on a subset. Restrictions and rate limits can end a run early. Android playback and network handover still need device checks.

VisionOS SABR is an experimental last resort for recorded videos. YouTube can request session verification after playback begins. GrayPipe stops automatic retries in that case. To check sustained playback and seeking on Linux, run `./gradlew -PjvmOnly :youtube:diagnose -Pvideo=arj7oStGLkU -Pprofile=visionos-sabr -Pseconds=120` with PyAV available.

## Build the Android app

Install Android SDK Platform 37.2 and Android SDK Build Tools 37.0.0.
Set `ANDROID_HOME` to the SDK directory, then run the debug build.

```sh
./gradlew :app:assembleDebug
```

Gradle writes the APK to `app/build/outputs/apk/debug/app-debug.apk`.
