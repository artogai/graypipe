# GrayPipe architecture

Start here. This document and the ones it links describe how GrayPipe works and why, so a change can be planned without reading all of the code. Code and tests remain the source of truth for details.

| Document | Covers |
| --- | --- |
| [architecture.md](architecture.md) | Goals, modules, runtime map, YouTube requests, settled decisions |
| [playback.md](playback.md) | Player behavior, source selection, recovery, background, quality, audio, details, player UI |
| [discovery.md](discovery.md) | Search, links, channel pages, subscription refresh, Atom feeds, storage, import and export |
| [downloads.md](downloads.md) | What can be downloaded, formats, recovery, where files go |
| [development.md](development.md) | Build, install, tests, live checks, the video diagnostic, logs |
| [backlog.md](backlog.md) | Planned work as cards |

## Goals

GrayPipe is a personal YouTube client for Android. It exists because NewPipe sometimes stops playing and Grayjay feels cluttered.

- Keep the feature set small and the interface light.
- Make playback failures recover on their own and easy to diagnose.
- YouTube only, without sign-in. Local subscriptions are the only home feed.
- Respect the viewer's language and region and keep YouTube's search order.
- Extraction and media checks must run on Linux with a JDK alone, without the Android SDK or an emulator.
- Breakages caused by YouTube changes should be caught by nightly checks and fixed through automatically prepared pull requests (see [CI and nightly checks](backlog.md#ci-and-nightly-checks) and [automatic fixes](backlog.md#automatic-fixes) in the backlog). This is why extraction is testable on Linux and every live failure needs an offline regression test.

## Modules

| Module | Depends on | Responsibility |
| --- | --- | --- |
| `:core` | nothing | Kotlin models, contracts, source selection, recovery and refresh rules, test fixtures |
| `:youtube` | `:core` | InnerTubeX adapter, client profiles, parsing, HTTP policy, error translation, Linux diagnostic |
| `:storage` | `:core` | Room schema, transactions, queries, observable feed |
| `:app` | all | Compose UI, Media3, Android lifecycle, settings and wiring |

- Keep Android, Media3 and InnerTubeX types out of `:core`, so its rules run in plain JVM tests.
- Android and the Linux diagnostic use the same extraction code.
- Use constructor injection and service interfaces. Avoid speculative abstractions for data types.
- JVM-only libraries are fine behind adapters. KMP is not a requirement; revisit only if an iOS client becomes real.

## Runtime map

One process. [AppGraph](../app/src/main/kotlin/io/github/artogai/graypipe/GrayPipeApp.kt) creates the long-lived objects once: the catalog (YouTube or offline, chosen by build type), settings, network monitor, profile history, avatars and the database.

- [MainActivity](../app/src/main/kotlin/io/github/artogai/graypipe/MainActivity.kt) shows the feed, binds to the playback service and provides settings to the UI through `LocalSettings`.
- [Browser](../app/src/main/kotlin/io/github/artogai/graypipe/Browser.kt) keeps search, channel pages and settings in activity memory and handles Back. [Home](../app/src/main/kotlin/io/github/artogai/graypipe/Home.kt) is the feed. [Results](../app/src/main/kotlin/io/github/artogai/graypipe/Results.kt) and [ChannelPages](../app/src/main/kotlin/io/github/artogai/graypipe/ChannelPages.kt) are the lists.
- [PlaybackService](../app/src/main/kotlin/io/github/artogai/graypipe/PlaybackService.kt) owns ExoPlayer and the MediaSession; [PlaybackController](../core/src/main/kotlin/io/github/artogai/graypipe/core/PlaybackController.kt) owns the rules. See [playback](playback.md).
- [FeedJob](../app/src/main/kotlin/io/github/artogai/graypipe/FeedJob.kt) keeps a subscription refresh alive while minimized. See [discovery](discovery.md).
- [Downloads](../app/src/main/kotlin/io/github/artogai/graypipe/Downloads.kt) saves videos for other apps, with its own foreground service. See [downloads](downloads.md).
- [Settings](../app/src/main/kotlin/io/github/artogai/graypipe/Settings.kt) stores viewer choices in SharedPreferences and exposes them as a StateFlow. Playback reads them when each video starts, search on every request. A new setting keeps the behavior from before it existed, except autoplay in playlists, which is on because a playlist is opened to be played in order, and members-only videos, which are hidden because they cannot play.

| Setting | Default | Read by |
| --- | --- | --- |
| Auto quality limit | 1080p | PlaybackController, per video; the choice made in advance for a download |
| Audio language | Original | PlaybackController, per video |
| Autoplay in playlists | On | PlaybackController, when a video ends |
| Search language, country | Device | YouTubeSearch, per request; language also in the watch page and, for Russian, YouTubeFeed |
| Show upcoming streams | Off | Lists in the UI |
| Show members-only videos | Off | Lists in the UI |

## YouTube requests

All YouTube traffic goes through the `:youtube` adapter ([ApiPolicy](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/ApiPolicy.kt)).

- Reuse one extractor instance. It serializes extractions with a 30-second timeout. InnerTubeX creates isolated Ktor clients on a shared OkHttp engine, so the API interceptor sees library calls too.
- Budget per extraction: 12 calls, at least 250 ms between starts.
- HTTP 429 stops the current work and pauses the client until Retry-After (seconds or HTTP date, at least one second). A valid deadline is shared by feed, search and playback. Without a header only the affected client pauses, for 1, 5, 15 and then 60 minutes while limits repeat; an hour without limits starts over. Successful responses do not reset the sequence, because Atom and visitor requests can succeed while browse or player stay limited. Timers live in memory and do not schedule retries.
- Visitor data is reused within a launch and refreshed only on a bot check ("Sign in to confirm you're not a bot"). Age gates also report LOGIN_REQUIRED, but a new visitor cannot lift them.
- Requests that do not act as a specific YouTube client (Atom, captions, storyboards, images) send the desktop browser User-Agent of the InnerTubeX WEB client, as NewPipe does. Otherwise Ktor and OkHttp announce themselves.
- InnerTubeX is pinned at v0.14.0 with remote configuration off.
- Comment pages go through the search session, like search and channel pages, not through the extraction lock.
- Media buffering and range reads are separate from API throttling.
- Never log or store signed URLs, cookies, tokens or raw headers.

## Settled decisions

Decided already, with the reason. Change one only with new evidence, and update this list.

**Product**
- No sign-in, no YouTube home feed, no swipe-based Shorts feed. Shorts open in the regular player.
- No local search history. YouTube still receives typed text for suggestions.
- Original audio by default, independent of the phone language: automatic dubbing in other clients was unwanted. The device-language dub is an opt-in setting.
- Scheduled streams and premieres are hidden by default and never appear in the subscription feed.
- Videos for members are hidden by default and never appear in the subscription feed, because GrayPipe has no sign-in and cannot play them. The feed drops them instead of saving a mark, which would grow stale when a video opens.
- A video that its author makes private or deletes later stays in the subscription feed until it expires, and opening it shows the error screen. Lists carry no mark for this; the video would only be missing from them. Absence from Atom proves nothing: 3 of 88 ordinary videos on eight channels were not in it (December 2026). A questionable idea, not built: drop a video that Atom listed before and omits now while it still lists older ones. It needs no extra requests, but an incomplete Atom response would silently hide good videos, and it is unverified that Atom drops a private one at all.
- Atom only signals a change; a new video enters the feed once the Videos or Live tab lists it. Guessing from Atom views let announcements through, and Atom has no field that marks them.
- Channel pages show the titles YouTube returns, so some are translated into the request language. The WEB API has no switch for originals. Asking again in a rarely translated language returns them, but doubles the requests and is a workaround. The feed keeps the title from the tab, although Atom has the original, so a video has one name in both lists. For the same reason the feed asks for tabs in the language of the channel page, but only in Russian: other languages get the feed in English, because it must read the ages. A renamed video changes in the feed when a tab is loaded next.
- Descriptions show the original text, as in Grayjay, also in a language the viewer does not read. The translation from YouTube breaks times, and the chapters beside it are not translated.
- Tapping a playlist opens its list, as in NewPipe. The YouTube site starts the first video at once, which takes away the choice of where to begin.
- No baseline profile of our own. On a Galaxy S23 (2026-12-27, ten cold starts each) the first frame came after about 160 ms right after an install and about 125 ms once Android had compiled what is used often. The stored feed shows before the opening animation ends. A profile could win about 35 ms for the first days after an update.
- The app loads the YouTube player code when it opens on the feed, not with the first video. InnerTubeX needs it once per launch: about a second on the phone before the first video, and about 1 MB. The price is that traffic in a launch without a video.
- No caches for stream links, media or search results. Links expire, media would take hundreds of megabytes, and lists would be stale, while a lookup takes about 0.2 s and a list 0.3 to 0.6 s.
- No in-app cache clearing: Android's **Clear cache** already empties the thumbnail cache.
- Settings stay few and simple. Rejected for now: mobile-data quality, default speed, seek step, caption defaults, a background-playback switch.

**Playback**
- GrayPipe is GPL-3.0-or-later. InnerTubeX and QuackJS are GPL-3.0 and ship inside the APK, so a permissive or closed license is not possible without replacing them.
- GrayPipe chooses the profile order itself and tests each profile alone. Automatic library selection with SABR off failed where an explicit VisionOS Direct succeeded.
- An HTTP 403 on Direct goes straight to the next profile and demotes Direct for ten minutes. Phone logs showed a refreshed Direct link failing again in 14 of 16 cases, while HLS played (see [playback](playback.md#failure-and-recovery)).
- "Unavailable" falls through to the next profile. Stopping early was tried and reverted: InnerTubeX reports client-specific blocks the same way.
- `LIVE_STREAM_OFFLINE` stops at once: every client says the same.
- SABR stays last. YouTube can demand verification after playback starts.
- Media3 with custom Compose controls. Both reference clients use the ExoPlayer family; mpv or VLC would add native integration without a clear gain.
- Video is disabled while hidden only for progressive sources; HLS and SABR keep it (see [playback](playback.md#background-playback)).
- Downloads use Android's `MediaMuxer` instead of the Media3 muxer or FFmpeg. It joins every format YouTube offers and is already in the system. Only the reader comes from Media3, a module of 40 KB, because it is three times as fast.
- Downloads prefer H.264 up to 1080p, although AV1 is about half the size at high frame rates. The files are for other apps and devices, and not all of them play AV1.
- Visitor data is not persisted. It would save one request per cold start but tie all viewing to one long-lived visitor identity.

**Interface**
- The minimize gesture slides the whole page into an opaque bar. No dimmed video in the bar.
- No predictive back: the main phone uses three-button navigation, where Android shows no preview.
- Next skips videos already played since the player opened, as NewPipe does. Recommendations often point back at each other, and next would bounce between two videos. After previous, next returns to the video that was left.
- In a playlist, next and previous follow its order only. It ends with its last video: going on with recommendations would leave the playlist unnoticed.
- Only next and previous return to the place in a video. This undoes an accidental tap, as in NewPipe, without a watch history or anything on disk.
- A playlist opens at the current video without marking its row. The row comes first on the screen and the mini-player shows its title, so a highlight would add little.
- The place in a playlist counts the loaded videos. It includes hidden ones, such as videos for members, so the number can skip. YouTube's own count is a translated text.
- Previous restarts the video or opens the one played before, by Media3's 3-second default. System controls behave this way in other media apps.
- System bars stay hidden in fullscreen, because the controls have a back arrow.

**Engineering**
- The release holds native code for `arm64-v8a` only and library texts in English only. Bundled SQLite takes over 1 MB per processor type, so this cut the APK from 8.8 to 4.7 MB (December 2026). Older 32-bit phones cannot install it. SQLite stays bundled: the version in Android differs between phones.
- A feed refresh uses a job, a download a foreground service. Nobody waits for the feed, so a notification would only distract, and an interrupted refresh continues at the next start. A download was asked for, takes long and needs progress and Cancel.
- Diagnostics stay in release builds, logcat included.
- Logs leave the phone only through **Export logs** in Settings, to a place the viewer picks. No silent copy in a shared folder. They hold no video or channel IDs, so a log cannot name the video that failed.
- Job labels use the coroutine context instead of a logging library. SLF4J would need its own setup for the same few lines, and OpenTelemetry is built to send data to a server.
- Default tests never contact YouTube. Live checks are opt-in, budgeted and rare.
- Kotlin/JVM rather than KMP or Rust. Cross-language debugging would cost more than it gives now.

## Known pitfalls

Each is explained where it lives.

- A browser may hand a YouTube link back to GrayPipe at a redirect ([playback](playback.md#behavior)).
- Atom feeds list scheduled streams like uploads, and their headers omit the `UC` prefix ([discovery](discovery.md#atom-feeds-and-channel-tabs)).
- The sound of a downloaded track can start before zero ([downloads](downloads.md#how-it-works)).
- HLS downloads video even with the track disabled ([playback](playback.md#background-playback)).
- A video opened while the app is hidden never renders a first frame ([playback](playback.md#background-playback)).
- Nothing keeps the phone awake between two videos except the service ([playback](playback.md#background-playback)).
- Media3 ignores HLS qualities above the screen size ([playback](playback.md#quality)).
- Swapping media sources without stopping the decoder shows stale frames ([playback](playback.md#quality)).
- Whole-activity recomposition can leave a paused surface black after rotation ([playback](playback.md#player-ui-internals)).
- Velocity without batched touch samples reads quick flicks as slow ([playback](playback.md#player-ui-internals)).
- The library may select segmented live formats as files; VisionOS HLS reads the player response itself ([playback](playback.md#source-selection)).
- The thumbnail time badge can hold words such as "PREMIERE" ([discovery](discovery.md#search-and-channel-pages)).
- A missing channel tab returns Home, and a short playlist has a continuation that leads nowhere ([discovery](discovery.md#search-and-channel-pages)).
- What the playback service keeps must not hold UI state, such as the scroll of a playlist page ([discovery](discovery.md#search-and-channel-pages)).
- Pager content must not use a tab list captured by an earlier composition ([discovery](discovery.md#search-and-channel-pages)).
- A fixed `en`/`US` locale changes search relevance ([discovery](discovery.md#search-and-channel-pages)).

## Maintaining the docs

- Update the matching document in the same change as the code when behavior, a module boundary or a decision changes. Describe the current state, not the history.
- Record a new pitfall where it lives and add a line to [Known pitfalls](#known-pitfalls). Record a decision with its reason in [Settled decisions](#settled-decisions).
- New work goes to [backlog.md](backlog.md) as a card. When it is done, move what matters into the relevant document and delete the card.
- Keep routine implementation details in code and tests. Link files instead of copying code.
- Write in English, in short plain sentences.
