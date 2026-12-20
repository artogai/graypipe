# GrayPipe

GrayPipe is a minimal YouTube client for Android that requires no sign-in.
Open **Search YouTube** to search for a video or channel. Tap a suggestion to search immediately or its arrow to edit the text. The filter offers **All**, **Videos** and **Channels**. Tap a video to play it or a channel name to browse its uploads. GrayPipe keeps your place while you watch. It stores no local search history. YouTube receives text as you type for suggestions.

You can also paste a YouTube video link in the search field and tap **Play video**, or share it from another app.

## Subscriptions

Open a channel and tap **Subscribe**. Tap **Subscribed** to remove it. On the home screen, tap **Subscriptions** to filter and open your channels. Swipe left on a channel to unsubscribe with confirmation. Automatic refresh checks up to 100 channels at a time. Pull down to check all eligible channels while keeping the current list available. Depending on channel activity, manual checks are available 5–60 minutes after the last successful check. Tap **New videos** to jump to recent uploads.

A channel page shows **Videos**, **Live** and **Shorts** when YouTube offers them. Tap a tab or swipe sideways. Each tab loads when you first open it and keeps its place while the channel is open. Live lists current broadcasts and replays. Scheduled streams stay hidden unless **Show upcoming streams** is on. Shorts play in the regular player.

Open **Settings** with the gear on the home screen. Each setting starts with the app's original behavior:

- **Auto quality limit** caps Auto at 720p, 1080p (default), 1440p or the best available.
- **Audio language** plays the original (default) or a dub in the device language when the video has one. Finding dubs takes one lookup before playback starts.
- **Language** and **Country** affect search, suggestions and channel pages. **Device** (default) follows the phone, including later changes.
- **Show upcoming streams** (off by default) lists scheduled streams and premieres in search, channels and recommendations, marked **Upcoming**. The subscriptions feed never shows them.

Settings also imports a NewPipe subscriptions JSON or a YouTube Takeout subscriptions CSV. Choose the extracted file. Imports add channels by YouTube channel ID and skip duplicates. Export writes a subscriptions JSON to a location you choose. Keep a copy before uninstalling or clearing app data. To clear cached thumbnails, use **Clear cache** in the Android app info.

The feed keeps up to 180 days of discovered videos. A first import fetches recent entries and can take several minutes with hundreds of channels. Older items may be missing. Open a channel to browse more uploads. An active refresh can finish while you use another app. Removing GrayPipe from Recents stops the refresh. Previously loaded thumbnails can be evicted from the device cache.

## Playback

In portrait, tap the title to see the description, full view count and date. Scroll through recommendations while the video stays pinned. Selecting a recommendation starts that video. Playback stops at the end unless you select another video.

Swipe down on the picture, tap its down arrow or press Back to minimize. A short flick is enough. Tap the channel below the picture to open its uploads and subscription controls with the mini-player visible. Tap the mini-player or swipe up to expand. Use the pause button to pause or resume and **×** to close.

Tap the video for playback controls.

Double-tap the left or right side to seek by 10 seconds. Keep tapping to add more steps. Hold for 2× playback and release to restore the previous speed. In fullscreen, swipe vertically on the left to adjust brightness for this player or on the right to change device media volume.

Tap the resolution or speed to open an in-player menu. Tap outside it or press Back to dismiss. Tap Copy to copy the video link without a timestamp. Hold Copy to copy a link at the displayed time or share the plain link through Android. Tap CC to select an available subtitle language or turn subtitles off. The speaker mutes just this video. Open **⋮** to choose an audio track or jump to a chapter. Tap a truncated title to expand it.

Drag the timeline to preview the time, chapter and a thumbnail when available. Short vertical marks separate chapters. In fullscreen, Back returns to portrait first. After the fullscreen button or Back changes the orientation, it stays locked until you turn the phone to match. Turning it again then enters or leaves fullscreen. With auto-rotate off, the lock stays until you minimize or close the video. Tapping the playback notification opens the full player. Playback requires internet access.

Audio continues when the screen is off or GrayPipe is in the background. Use headset buttons or Android media controls to pause and resume. Closing the video or swiping GrayPipe away from recent apps stops playback. While GrayPipe is hidden, only audio downloads and decodes. Video resumes from the current position when you return. HLS sources, including live broadcasts, and the experimental SABR source keep video, because HLS downloads it anyway and resuming it paused the audio.

GrayPipe opens youtube.com links to /watch, /shorts/, /live/ and /embed/, and any youtu.be link. Channel and playlist links stay with the browser or YouTube app. Public live broadcasts open in the same player. A red dot beside **LIVE** on the timeline marks the current broadcast. After rewinding, a gray dot and negative time show how far behind you are. Tap **LIVE** to catch up. If YouTube provides a rewind window you can seek within it. Live playback currently uses the default audio and omits captions, chapter markers and preview thumbnails. Holding Copy on a broadcast opens the share sheet.

This prototype plays public videos without sign-in. It ignores link timestamps and playlists. Auto prefers up to 1080p unless Settings changes the limit. The quality menu also offers individual resolutions when available. If all profiles fail, **Retry** starts a new attempt from the saved position.

See [Architecture](architecture.md) for the current milestone, playback flow and testing strategy.

## Modules

- `:core` defines the application's models and interfaces.
- `:storage` persists subscriptions and the feed in Room.
- `:youtube` houses the YouTube integration and depends on `:core`.
- `:app` contains the Android app built with Jetpack Compose.

## Run tests on Linux

With JDK 25 installed, run the JVM tests without the Android SDK or an emulator.
The first Gradle run requires internet access to download dependencies.

```sh
./gradlew -PjvmOnly test
```

Default tests do not contact YouTube. Run the following task explicitly for four live checks covering direct audio and video, an active HLS broadcast, player metadata and search with channel uploads. They sample media without decoding it.

```sh
./gradlew -PjvmOnly :youtube:liveTest
```

Add `-PextendedLive` for three additional checks covering iOS Producer HLS, VisionOS HLS on a reported video and alternate audio. Prefer a method filter when investigating a single feature, for example `./gradlew -PjvmOnly -PextendedLive :youtube:liveTest --tests "*readsIosProducerHls"`. To replace an offline broadcast fixture pass `-PbroadcastId=VIDEO_ID`.

Each live run shares a 40-request limit, spaces request starts by at least one second and stops sending requests after HTTP 429. Separate invocations reset this limit. Avoid concurrent runs and respect Retry-After before rerunning. Gradle's `--offline` controls dependency resolution only. Use `:youtube:liveTest --test-dry-run` to inspect selection without executing the checks.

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

## Run offline Android tests

Start an unlocked phone emulator, set `ANDROID_HOME` and run the following command from Bash. Set `ANDROID_SERIAL` to an emulator serial if more than one is running.

```sh
./gradlew uiTest
```

This task builds and installs a separate app without internet permission. Each run clears only `io.github.artogai.graypipe.uitest` on the emulator. The first build downloads test dependencies. After that, `./gradlew --offline uiTest` also works. The normal JVM suite and live checks remain independent.

For a single method, use `GRAYPIPE_UI_TEST=rotationKeepsSeekBarVisibleAndTouchable ./gradlew uiTest`. Find results and player captures under `app/build/reports/uiTest/`. The reference phone is an English API 35 emulator, 540 × 1140 pixels, 220 dpi, default font scale and no cutout. Other phone configurations still run the interaction, geometry and color checks. Review any intended visual changes before copying new reference images into `app/src/androidTest/assets/`.

## Build the Android app

Install Android SDK Platform 37.2 and Android SDK Build Tools 37.0.0.
Set `ANDROID_HOME` to the SDK directory, then run the debug build.

```sh
./gradlew :app:assembleDebug
```

Gradle writes the APK to `app/build/outputs/apk/debug/app-debug.apk`.

For daily use, build the smaller optimized release. R8 removes unused code but keeps names, so stack traces stay readable. The release is signed with the local debug key, so it installs over a debug build and keeps its data.

```sh
./gradlew :app:assembleRelease
```

The release APK is written to `app/build/outputs/apk/release/app-release.apk`. Create a separate signing key before sharing builds with other people. Store it outside the repository and keep a backup, since updates need the same key.

Gradle checks every dependency against `gradle/verification-metadata.xml`. After changing dependency versions, update the checksums and review the diff:

```sh
./gradlew --no-configuration-cache --write-verification-metadata sha256 test :app:assembleDebug :app:assembleRelease :app:assembleUi :app:assembleUiAndroidTest
```
