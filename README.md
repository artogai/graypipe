# GrayPipe

A small YouTube client for Android without sign-in.

GrayPipe is a personal project. It is built for one person's daily use, so the feature set stays small on purpose.

## Focus

- **Subscriptions.** The home screen lists recent videos from subscribed channels. Subscriptions are stored locally. There is no recommendation feed or Shorts feed.
- **Reliable playback.** Streams are requested through several YouTube client profiles. If one fails, playback continues on the next one from the same position. Planned: nightly checks against YouTube that catch breakages early and prepare fixes as pull requests.
- **Simple interface.** Few screens and few settings.

## Features

- **Subscriptions**: a feed of new uploads, newest first, refreshed when you open the app. Import from NewPipe or YouTube Takeout, export to JSON.
- **Search** videos and channels, with suggestions and All / Videos / Channels filters. No search history is kept.
- **Channels** with Videos, Live and Shorts tabs.
- **Comments** with replies, in a tab next to recommendations. Timestamps in comments seek the video.
- **Links**: paste or share a YouTube video, Shorts or live link to play it.
- **Player**: quality and speed menus, subtitles, alternate audio tracks, chapters, thumbnail preview while scrubbing, double-tap seek, hold for 2×, brightness and volume swipes in fullscreen.
- **Background audio** with the screen off, media notification and headset controls. While the app is hidden, regular videos download only audio.
- **Live broadcasts** with rewind and a jump back to live.
- **Recovery**: six YouTube client profiles in a fixed order (direct files, HLS, a combined MP4, experimental SABR). A failed stream is refreshed or replaced by the next profile, and a profile that keeps failing moves to the end for a while.
- **Settings**: Auto quality limit, original or device-language audio, search language and country, upcoming streams.

## Planned

- Nightly checks against YouTube in CI
- Downloads
- Playlists
- Cast
- Automatic fix pull requests when a check or the phone reports a problem

See the [backlog](docs/backlog.md) for details.

## Not planned

- Signing in, YouTube accounts, likes or history sync
- An algorithmic home feed or a swipe-based Shorts feed
- Services other than YouTube

## Install

There are no published builds yet. Build from source with JDK 25 and the Android SDK, then install with adb:

```sh
./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Android 8 or later. `install -r` keeps your data. Export your subscriptions before uninstalling or clearing app data. See [development](docs/development.md) for tests and diagnostics.

## Documentation

- [Architecture](docs/architecture.md) — goals, modules, decisions and where everything lives
- [Playback](docs/playback.md) — how videos play and recover
- [Search, channels and subscriptions](docs/discovery.md)
- [Development](docs/development.md) — building, testing, logs
- [Backlog](docs/backlog.md)

## License

GrayPipe is free software under the [GNU General Public License v3.0](LICENSE) or any later version. It builds on InnerTubeX and QuackJS, which are GPL-3.0.
