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
- **Channels** with Videos, Live, Shorts and Playlists tabs. An open playlist plays in order.
- **Comments** with replies, in a tab next to recommendations. Timestamps in comments and descriptions seek the video.
- **Links**: paste or share a YouTube video, Shorts, live, playlist or channel link to open it.
- **Player**: next and previous video, quality and speed menus, subtitles, alternate audio tracks, chapters, thumbnail preview while scrubbing, double-tap seek, hold for 2×, brightness and volume swipes in fullscreen.
- **Background audio** with the screen off, media notification and headset controls, including next and previous. While the app is hidden, regular videos download only audio.
- **Live broadcasts** with rewind and a jump back to live.
- **Recovery**: six YouTube client profiles in a fixed order (direct files, HLS, a combined MP4, experimental SABR). A failed stream is refreshed or replaced by the next profile, and a profile that keeps failing moves to the end for a while.
- **Downloads**: save a video in a chosen quality, or only its sound, to `Download/GrayPipe`. Needs Android 10 or later.
- **Settings**: Auto quality limit, original or device-language audio, autoplay in playlists, search language and country, upcoming streams and members-only videos.

## Planned

- Cast
- Nightly checks against YouTube in CI
- Automatic fix pull requests when a check or the phone reports a problem

See the [backlog](docs/backlog.md) for details.

## Not planned

- Signing in, YouTube accounts, likes or history sync
- An algorithmic home feed or a swipe-based Shorts feed
- Services other than YouTube

## Install

Download the APK from [Releases](https://github.com/artogai/graypipe/releases) and install it on Android 8 or later. It needs a 64-bit ARM processor, as almost every current phone has. A newer release installs over an older one and keeps your data. Export your subscriptions before uninstalling or clearing app data.

To build from source, use JDK 25 and the Android SDK. A local build is signed with the release key only if you have it; otherwise it uses the debug key and cannot update a release. See [development](docs/development.md) for building, tests and diagnostics.

## Documentation

- [Architecture](docs/architecture.md) — goals, modules, decisions and where everything lives
- [Playback](docs/playback.md) — how videos play and recover
- [Search, channels and subscriptions](docs/discovery.md)
- [Downloads](docs/downloads.md)
- [Development](docs/development.md) — building, testing, logs
- [Backlog](docs/backlog.md)

## License

GrayPipe is free software under the [GNU General Public License v3.0](LICENSE) or any later version. It builds on [InnerTubeX](https://github.com/MetrolistGroup/innertubex) and [QuackJS](https://github.com/MetrolistGroup/quackjs), which are GPL-3.0. The other libraries, among them AndroidX, Media3, Kotlin, Ktor, OkHttp and Coil, are under the Apache License 2.0.
