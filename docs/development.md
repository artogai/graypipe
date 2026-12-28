# Development

Building, installing, testing and diagnosing GrayPipe.

## Requirements

- JDK 25 for everything.
- For the app: Android SDK Platform 37.2 and Build Tools 37.0.0, with `ANDROID_HOME` set.
- Use the Gradle wrapper. The first run downloads dependencies.

The app supports Android 8 (API 26) and later.

### New machine

On x86-64 Linux a script installs the JDK and accepts the Android SDK license. Gradle then downloads the SDK parts itself:

```sh
scripts/setup.sh                                  # or scripts/setup.sh <folder>
source ~/.local/share/graypipe-build/env.sh       # or <folder>/env.sh
./gradlew test :app:assembleDebug
```

The first build takes about five minutes, mostly downloads. Behind a proxy, set `HTTPS_PROXY` for the script and pass the proxy to Gradle through `GRADLE_OPTS` (`-Dhttps.proxyHost`, `-Dhttps.proxyPort`). UI tests also need an emulator, and a release needs the signing key.

## Build and install

```sh
./gradlew :app:assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease    # app/build/outputs/apk/release/app-release.apk
adb install -r app/build/outputs/apk/release/app-release.apk
```

- **Release** is the one for daily use. R8 removes unused code but keeps names (`-dontobfuscate`), so stack traces stay readable. It holds native code for `arm64-v8a` only, so it does not install on an x86 emulator or a 32-bit phone. Debug and UI test builds keep every processor type.
- Release builds are signed with the release key, kept outside the repository. Gradle reads a properties file named by `GRAYPIPE_SIGNING`, by default `~/.config/graypipe/release.properties`, with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Without it, a local release falls back to the debug key; such a build cannot update an installed release.
- Keep a backup of the key and its password outside the machine. Updates need the same key, and Android refuses an update signed by another one: switching keys means uninstalling, which drops subscriptions unless they were exported.
- Debug builds install as a separate app, `io.github.artogai.graypipe.debug` named "GrayPipe debug", with their own data. Use them for checks on a phone that runs the release.
- `install -r` keeps data.

### Releases

Run `/release [version]` in Claude Code. Versions are `MAJOR.MINOR.PATCH`: minor for new features, patch for fixes only. The [release skill](../.claude/skills/release/SKILL.md) checks the tree, proposes the version from the changes, bumps `versionCode` and `versionName`, runs the tests, builds the release, checks the signing certificate and writes short notes from the commits since the last tag. It then shows the version, notes and checks together for one review, and after a yes tags `v<version>`, pushes and creates the GitHub release with `graypipe-<version>.apk`. It needs `gh`, logged in, in the dev container.

Build types: debug and release use `app/src/online` (YouTube and ranged HTTP). The `ui` build type uses `app/src/ui` with the offline catalog, a separate application ID (`.uitest`) and no internet permission.

### Dependency verification

Gradle checks every dependency against `gradle/verification-metadata.xml`. JitPack builds InnerTubeX and QuackJS from tags on demand, so a moved tag would otherwise change code silently. After changing versions, regenerate with an empty Gradle home and review the diff:

```sh
GRADLE_USER_HOME="$(mktemp -d "$HOME/.cache/graypipe-gradle.XXXX")" \
  ./gradlew --no-daemon --no-configuration-cache --write-verification-metadata sha256 test :app:assembleDebug :app:assembleRelease :app:assembleUi :app:assembleUiAndroidTest
```

**Pitfall:** with a used cache Gradle leaves out some parent and BOM files. The build then works here and fails on a new machine. The empty home takes about 1.5 GB and five minutes. Delete it afterwards.

## Tests

| Check | Command | When | What it proves |
| --- | --- | --- | --- |
| JVM tests | `./gradlew -PjvmOnly test` | Every change | Playback rules with a fake player, fallback, cancellation, parsing, error mapping, refresh scheduling, storage |
| Android UI tests | `./gradlew uiTest` | UI and player changes | Offline search, channels, subscriptions, playback, rotation, gestures, settings, screenshots, recovery |
| Live checks | `./gradlew -PjvmOnly :youtube:liveTest` | Explicit request | Real YouTube formats, media reads, search, Atom |
| Video diagnostic | `./gradlew -PjvmOnly :youtube:diagnose -Pvideo=...` | Investigating one video | Per-profile playback and seeks on Linux |

Default `test` and `build` never contact YouTube. Keep fallback decisions, URL handling, autocomplete encoding and parser edge cases offline with sanitized fixtures. Prefer a failing test first, then the fix. Avoid tests that restate the implementation.

### Offline data

The [offline catalog](../core/src/testFixtures/kotlin/io/github/artogai/graypipe/core/OfflineCatalog.kt) shares videos, channels, tabs and continuations between JVM and Android tests through `VideoCatalog`. Extend it with new screens. Keep focused fakes for resolver and rate-limit rules. The `ui` build plays a synthetic 20-second MP4 with silent audio from assets. A one-shot HTTP 403 at the media boundary pauses the following metadata refresh so a test can inspect the watch page before recovery resumes.

### Android UI tests

Start an unlocked phone emulator, set `ANDROID_HOME`, and set `ANDROID_SERIAL` if several devices are connected. `uiTest` builds and installs the `.uitest` app, clears only its data and turns off window and activity transitions on the emulator. The app's own animations stay on, as tests cover them. The whole set takes about a minute.

```sh
./gradlew uiTest
GRAYPIPE_UI_TEST=rotationKeepsSeekBarVisibleAndTouchable ./gradlew uiTest   # one method
```

Results and captures go to `app/build/reports/uiTest/`. [PlayerUiTest](../app/src/androidTest/kotlin/io/github/artogai/graypipe/PlayerUiTest.kt) drives MainActivity, Room, PlaybackService and Media3 through Compose and Espresso. Screenshots of the paused player at five seconds are compared with reviewed images in `app/src/androidTest/assets/`. The reference device is an English API 35 emulator, 540 × 1140 px, 220 dpi, default font scale, no cutout. The player may sit one pixel higher or lower. Other devices still run the interaction, geometry and color checks. Review intended visual changes before replacing the reference images.

A headless emulator that works with KVM:

```sh
emulator -avd GrayPipe_API_35 -no-window -no-snapshot -no-audio -no-boot-anim -gpu host -feature -Vulkan -no-metrics
```

`-gpu host` draws on the graphics card and makes the tests much faster. Without one use `-gpu software`. Swiftshader with Vulkan crashed during boot. Wait for connectivity before launching the app.

A snapshot starts in about 4 seconds instead of 17. Save it once from a clean emulator, and again after changing the flags or the image:

```sh
adb -s emulator-5554 emu avd snapshot save clean
emulator -avd GrayPipe_API_35 -snapshot clean -no-snapshot-save -no-window -no-audio -no-boot-anim -gpu host -feature -Vulkan -no-metrics
```

Keep new tests fast:

- Start with `openVideo()`, `openChannel()` or `open()`. Type a search only when the test is about search.
- While the activity is hidden, use `runOnUiThread`, not `runOnIdle`. The latter waits two seconds for a visible page on every call.
- **Pitfall:** the emulator may show black, even while playing, when a decoder starts before its surface exists. A bare Media3 player does the same. A test that looks at the picture has to restart the player once the surface is there.

### Live checks

```sh
./gradlew -PjvmOnly :youtube:liveTest
./gradlew -PjvmOnly -PextendedLive :youtube:liveTest --tests "*readsIosProducerHls"
```

- Four checks: direct audio and video (HTTP 206, range, MIME type, 16 KiB per track), an active HLS broadcast (4 KiB per segment), search with channel pagination and the Atom feed, and metadata (chapters, subtitle text and a preview sheet from one player lookup).
- `-PextendedLive` adds iOS Producer HLS, VisionOS HLS on a reported video and alternate audio. `-PbroadcastId=VIDEO_ID` replaces an offline broadcast fixture.
- One run shares a 40-request budget, spaces request starts by at least a second and stops after HTTP 429. Separate runs reset the budget, so avoid concurrent runs and respect Retry-After. `--test-dry-run` shows the selection without requests.
- Keep live runs rare: they spend real requests from one IP.

### Check a specific video

The optional decoder uses Python 3 and PyAV and receives temporary media URLs or SABR fragments through a pipe.

```sh
python3 -m venv /tmp/graypipe-av
source /tmp/graypipe-av/bin/activate
python3 -m pip install av==19.1.0
./gradlew -PjvmOnly :youtube:diagnose '-Pvideo=https://youtu.be/16MMUCSy2s0'
```

- `-Pvideo` takes a URL or an ID. The check plays up to 120 seconds in real time and samples three seek positions on recorded videos. HLS checks decode selected segments and follow live playlist updates. `-Pseconds=15` shortens it (1–600).
- It stops at the first playable source. `-Pprofile=visionos-direct`, `visionos-hls`, `ios-producer-hls`, `samsung-direct`, `ios-combined` or `visionos-sabr` isolates one. `-Pprofile=all` requires every profile to pass; some videos work only on a subset.
- It tests sources one by one and does not simulate Media3 recovery. Android decoding, sync and lifecycle need device checks. Each profile can use a lot of bandwidth.

## CI

[ci.yml](../.github/workflows/ci.yml) runs on GitHub Actions, which is free for a public repository.

| Job | When | What it does |
| --- | --- | --- |
| `build` | Push to `main` with more than Markdown changes, every night, by hand | JVM tests and a debug APK on a new machine |
| `youtube` | Every night, by hand | [Live checks](#live-checks) against YouTube |

- GitHub sends an email when a run fails. Start one by hand with the **Run workflow** button or `gh workflow run ci.yml`.
- `build` uses no cache on purpose. It finds missing checksums and libraries that disappeared from their repository.
- The logs are public. The `youtube` job removes links from its output, because network errors may quote signed URLs. Keep that filter.
- UI tests and release builds stay local: the runner has no graphics card, and the signing key does not leave the developer's machine.
- GitHub turns off the nightly run after 60 days without activity in the repository.

## Logs

[Diagnostics](../core/src/main/kotlin/io/github/artogai/graypipe/core/Diagnostics.kt) is a process-wide sink, kept in release builds too. Android mirrors each line to logcat with the tag `GrayPipe` plus the area (`GrayPipePlayback`, `GrayPipeFeed`, …) and to private daily files, written on a background thread. Files are kept for 30 days and 20 MB together; the oldest go first. Logcat on a busy phone keeps only minutes, so the files are the record for problems noticed later.

**Settings → Export logs** saves everything into one text file at a place the viewer picks. It works in release builds, where `run-as` does not. With adb:

```sh
adb logcat -s GrayPipePlayback
adb shell run-as io.github.artogai.graypipe.debug sh -c '"cat no_backup/logs/*.log"'   # debug builds
```

Each line has a level after the time, the same in logcat and the files. Search ` [WE] ` to see only problems. Lines from the first builds have none.

| Level | Meaning |
|---|---|
| `I` | The normal course |
| `W` | A problem the app handled itself: a failed request, a fallback to another profile, a channel to retry |
| `E` | What the viewer saw: a crash, an error on screen, a failed import or export |

There is no verbose or debug level. Logs are always on, so such lines would only fill the files. Do not log a cancelled request or a missing optional stream as a problem.

One label joins the lines of one job, so `grep job=f3k9x2` shows all of it. The label travels in the coroutine context ([LogLabel](../core/src/main/kotlin/io/github/artogai/graypipe/core/Diagnostics.kt)). Each level writes only what it alone knows.

```
I feed job=f3k9x2 start manual=true channels=179
I http job=f3k9x2 ch=37 browse tab=videos status=200 ms=412 kb=310 items=30
I http job=f3k9x2 ch=37 browse tab=live status=200 ms=380 kb=295 items=30 upcoming=2
I feed job=f3k9x2 ch=37 new=2 added=1 upcoming=1
W feed job=f3k9x2 done ok=178 partial=1 failed=0 … videosTab=9 liveTab=3 ms=41200
```

| Label | Job |
|---|---|
| `job=f…` | One subscription refresh. `ch` numbers a channel within this pass; it is not an ID |
| `job=p…` | One opened search, channel, playlist or comments |
| `session` `attempt` | One opened video and its load attempts. Sessions start over with each process, which begins with `app start` |

- `http` has one line per API request: the request, status, failure, time, size and parsed items. `status=200 items=0` for a channel that has videos means the format changed. Atom (`rss`) and suggestions log only failures. Media and images are not logged here; the player reports its own failures.
- **Pitfall:** the label does not reach requests that InnerTubeX makes itself, even through an HTTP client plugin. Wrap our own calls in `logged` ([ApiLog](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/ApiLog.kt)). Extraction inside the library shows only as the profile's outcome and the refusal reason.
- `http prewarm` is the preparation for the first video, with its total time. InnerTubeX hides its failures, so the line does not prove that it worked; a first video that resolves in a few hundred milliseconds does.
- A channel gets a `feed` line only when it has new entries, a problem or no Atom feed. `waiting` entries could not be checked because a tab failed; `unlisted` ones are on no tab.
- A video logs where it was opened from, the first frame, recovery steps, every error and notice shown, and how it ended (`user`, `next`, `previous`, `anotherVideo`, `taskRemoved` or `service`).
- Parser failures and unknown extraction errors log a warning, with a stack trace on the first occurrence of each kind. Storage failures log an error, because the viewer sees a message.
- An uncaught exception is written synchronously before the process ends. On Android 11+ the next start records why earlier processes ended (crash, ANR, low memory, user stop).
- Every line passes a filter that leaves only scheme and host of links. HLS links hold signatures in the path too. Never log signed URLs, cookies, tokens, request headers, video or channel IDs, titles or search text. Sanitize fixtures and reports.

## Investigating a live failure

First tell a YouTube change from a network or IP restriction on the machine running the check. Then reproduce, add a regression case with a sanitized fixture, fix and verify. Keep InnerTubeX pinned. For urgent library fixes try local Gradle substitution or a fork; some fixes may involve QuackJS. Consider remote configuration only when a recurring failure can be fixed by parameters alone.
