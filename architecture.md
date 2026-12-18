# GrayPipe architecture

Start here for the design and current milestone. See the [README](README.md) for build commands.

## Current state

The Android prototype accepts a pasted or shared YouTube link. [YouTubeLink](core/src/main/kotlin/io/github/artogai/graypipe/core/YouTubeLink.kt) extracts a video ID locally. Only the ID goes to the resolver. Shorts open in the same player. There is no search, account, queue or history.

Android and the opt-in Linux tests share [OrderedPlaybackResolver](core/src/main/kotlin/io/github/artogai/graypipe/core/PlaybackResolver.kt) and [YouTubeExtractor](youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/YouTubeExtractor.kt). The adapter uses InnerTubeX v0.14.0 with remote configuration disabled. It verifies the video and profile returned by the library. VisionOS Direct provides separate tracks. iOS Producer HLS is the backup.

[MainActivity](app/src/main/kotlin/io/github/artogai/graypipe/MainActivity.kt) shares a process-wide extractor, cancels work and releases playback on stop, and requests fresh tracks on return. Saved playback state includes the video ID, position, play intent and last failed profile. [MediaPlayer](app/src/main/kotlin/io/github/artogai/graypipe/MediaPlayer.kt) passes headers to Media3, which merges progressive tracks or reads HLS and handles audio focus. [RangeDataSource](app/src/main/kotlin/io/github/artogai/graypipe/RangeDataSource.kt) reads direct files of known length in ranges of up to 1 MiB. Unknown lengths use the default HTTP reader. Compose hosts PlayerView. The current height preference is 1080p.

**Proposed next milestone** — verify the playback experience on a physical device and add a repeatable Android recovery test before expanding the UI.

The flows below include planned behavior.

## Scope

The first end-to-end prototype opens a YouTube link and plays the video without sign-in. Keep the interface lightweight. Later, add search, a home screen of local subscriptions, related videos and audio/video downloads. Preserve YouTube's search order and respect the user's language and region. Shorts use the regular player. A separate Shorts feed and YouTube's home feed are out of scope. Cast is optional and comes last.

## Module boundaries

| Module | Depends on | Responsibility |
| --- | --- | --- |
| `:core` | No other project module | Kotlin models, contracts, source selection and recovery rules |
| `:youtube` | `:core` | InnerTubeX adapter, client profiles, HTTP policy and error translation |
| `:app` | `:core`, `:youtube` | Compose UI, Media3, Android lifecycle and dependency wiring |

Android and Linux diagnostics must use the same extraction implementation. Keep Android, Media3 and InnerTubeX types out of `:core`. Use constructor injection. JVM-only libraries are acceptable behind adapters. A future iOS client may reuse portable logic, but KMP is not a current build requirement.

## From link to playback

1. The app turns the link into a video ID and passes it with the preferred quality to the playback controller.
2. The caller supplies an ordered list of profiles when constructing the resolver. A profile describes a YouTube client and how it requests media. Core treats its ID as opaque. Only `:youtube` maps it to a concrete library profile.
3. The extractor tries one requested profile. It returns a selected source or a classified failure. The resolver owns cross-profile retries. Record the actual profile used so a library fallback cannot silently count as a successful test of the requested profile.
4. A source carries the video and profile IDs, selected quality, known quality options, expiry when available, and the information needed to read the media. Support separate audio and video, a combined file, and HLS. An HLS manifest may provide qualities even when the extractor reports none. Changing quality may require fresh extraction.
5. The Android player adapter turns the source into Media3 inputs. A small player interface exposes playback commands, state and errors to core. Compose owns the controls. Surfaces, decoders, buffering and media sessions stay in Android.

## Failure and recovery

**Before playback**, try each distinct profile once in order. Advance only for an unsupported profile, a profile mismatch or no usable stream. One client reporting an unavailable video maps to no stream. Stop on success, access restrictions, network errors, rate limits or unknown failures. Return the last failure on exhaustion. Cancellation discards late results and prevents further attempts.

**During playback**, preserve the current position, play/pause intent and quality preference. On HTTP 403, a playback error after expiry, or 15 seconds without position changes while playback is expected, resolve only profiles after the failed one. Pause, audio suppression and seeks reset the progress timer. The timeout is a prototype setting and slow networks may also trigger it. Media3 skips automatic retries for HTTP 403 and 429. Media HTTP 429 stops automatic recovery. When no profile remains, offer manual retry from the first profile. Resume at the saved playback position. If the user switches videos, cancel the old work and discard late results.

**Why this matters:** in a separate Linux experiment with [InnerTubeX 0.14.0](https://github.com/MetrolistGroup/innertubex/releases/tag/v0.14.0), a TV stream returned HTTP 403 after about a minute. Switching to VisionOS Direct restored both tracks near the saved position. This was a transport and decoding experiment outside the app. In an Android API 35 emulator test, injecting HTTP 403 on a Direct range request switched playback to real HLS at the saved position. A separate run encountered a real HTTP 403 during startup and played via HLS. These checks do not establish a long-term success rate.

## Source selection

Use VisionOS Direct first, then iOS Producer HLS. Samsung TV Direct remains experimental. Both passed two-minute decoding and seek checks on two public videos. Samsung took 7–17 seconds to resolve. A combined 360p MP4 also worked on one video. These observations are a baseline, not a reliability guarantee.

Defer SABR, YouTube's session-based streaming protocol. Some sessions returned valid initial segments and later required attestation. A list of formats or a successful first request is insufficient evidence of sustained playback.

## Network policy

Reuse one extractor instance. It serializes extractions and sets a 30-second timeout. InnerTubeX creates isolated Ktor clients that share the OkHttp engine, so the API interceptor runs there. Initial limits are 12 calls per extraction and 250 ms between starts, including library calls. HTTP 429 stops further calls for this extraction and pauses the instance until Retry-After (seconds or HTTP date, minimum one second, default one minute). GrayPipe adds no retries yet.

Future recovery rules

- Respect HTTP 429 and Retry-After. Pause affected requests instead of rotating profiles. Retry transient, safe requests with bounded backoff and jitter. Offline periods and cancellations should not count against profile health.
- Keep media buffering and range requests separate from API throttling. Never log signed URLs, cookies, tokens or raw request headers. Sanitize test fixtures and CI reports.

## Verification and CI

| Check | When | What it proves |
| --- | --- | --- |
| JVM unit tests | Every change | Model invariants, fallback, stop conditions and cancellation with fakes |
| Offline integration tests | Once fixtures exist, every change | Parsing and error mapping against sanitized responses |
| Live smoke test | Explicit request or scheduled CI | Selected formats and readable media from real YouTube |
| Live playback matrix | Scheduled or targeted investigation | Per-profile behavior over at least 120 seconds, forward and backward seeks, recovery |

Default `test` and `build` must never contact YouTube. The opt-in Linux tests check HTTP 206, range, MIME type and 16 KiB from each direct track. A simulated primary failure exercises the real HLS backup and reads 4 KiB per selected segment. Sustained playback and fixture tests are still pending. Test actual Android decoding, synchronization and lifecycle separately.

For a recurring live failure, first distinguish a service change from a runner network or IP restriction. The eventual CI agent should reproduce the failure, add a regression case, verify the fix and open a PR for review. Keep the extractor version pinned. Consider a fork or remote configuration only when a concrete failure warrants it.

## Maintaining this document

Update this file at the end of each major milestone or when a decision changes a module boundary or user-visible flow. Move completed work into the current state, record the next acceptance criterion and remove stale assumptions. Keep routine implementation details in code and tests.
