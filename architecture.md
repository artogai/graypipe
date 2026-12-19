# GrayPipe architecture

Start here for the design and current milestone. See the [README](README.md) for build commands.

## Current state

The Android prototype accepts a pasted or shared YouTube link. [YouTubeLink](core/src/main/kotlin/io/github/artogai/graypipe/core/YouTubeLink.kt) extracts a video ID locally. Only the ID goes to the resolver. Shorts open in the same player. There is no search, account, queue or history.

Android and the opt-in Linux tests share [OrderedPlaybackResolver](core/src/main/kotlin/io/github/artogai/graypipe/core/PlaybackResolver.kt) and [YouTubeExtractor](youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/YouTubeExtractor.kt). The adapter uses InnerTubeX v0.14.0 with remote configuration disabled. It verifies the video and profile returned by the library. VisionOS Direct provides separate tracks. VisionOS HLS and iOS Producer HLS are backups.

[MainActivity](app/src/main/kotlin/io/github/artogai/graypipe/MainActivity.kt) binds to the in-process [PlaybackService](app/src/main/kotlin/io/github/artogai/graypipe/PlaybackService.kt). This MediaSessionService owns extraction, ExoPlayer, recovery and a MediaSession for system and headset controls. Android keeps the service in the foreground during playback. Locking the screen or leaving the activity keeps the same player running. Returning reconnects to the current position. Closing the video or removing the task releases playback and stops the service. The activity owns views and gestures. Saved playback state includes the video ID, position, play intent, speed, height preference, audio track ID and the current and refreshed profiles. [MediaPlayer](app/src/main/kotlin/io/github/artogai/graypipe/MediaPlayer.kt) passes headers to Media3, which merges progressive tracks or reads HLS and handles audio focus. [RangeDataSource](app/src/main/kotlin/io/github/artogai/graypipe/RangeDataSource.kt) reads direct files of known length in ranges of up to 1 MiB. Unknown lengths use the default HTTP reader. Compose hosts PlayerView. Auto prefers heights up to 1080p.

[PlayerControls](app/src/main/kotlin/io/github/artogai/graypipe/PlayerControls.kt) uses a custom Media3 controller layout. Native progress updates drive the time bar without periodic Compose recomposition. The header and footer switch to two rows below 520 dp. The overflow menu contains audio tracks and available chapters. Edge gradients disappear during scrubbing. The buffering indicator waits 400 ms to avoid flashing on quick seeks. Title and channel come from the extraction response. After the first frame, an optional YouTube next request loads chapter markers. Author chapters take precedence over automatic chapters.

After the first rendered frame the service prepares the audio and subtitle menus. [PlayerDetailsCache](youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/PlayerDetails.kt) shares one VisionOS player lookup between these menus and the preview, including concurrent requests. InnerTubeX returns selected streams at startup, so this lookup is separate from playback extraction. The adapter keeps one parsed video in memory for up to 30 minutes or until audio URLs expire, whichever comes first. A failed lookup is reusable for only five seconds to avoid a burst of retries. A failed caption download invalidates the entry. The existing API request budget and rate limit still apply.

[ScrubPreview](app/src/main/kotlin/io/github/artogai/graypipe/ScrubPreview.kt) displays the target time and chapter during a drag. After the first rendered frame it preloads and decodes just the small overview sheet when available. A drag can also start the lookup if the view attached late. The YouTube adapter parses thumbnail grids and keeps their signed URLs private. The core maps times to sheet and cell coordinates. Android draws from a small overview during fast movement and loads a higher resolution sheet after the target sheet stays stable for 85 ms. It caches up to 6 MiB of detail sheets per player. Missing images leave the text visible. Releasing the player cancels preview work.

[PlayerGestures](app/src/main/kotlin/io/github/artogai/graypipe/PlayerGestures.kt) handles taps and vertical swipes outside controls. Double taps seek by 10 seconds. Additional taps on the same side accumulate skips. Directional arrows show the total on that side. Volume and brightness gestures hide the controller and show a central level ring until release or cancellation. Holding temporarily sets 2× and releasing restores the previous speed. Mute changes only the player volume. The left side adjusts window brightness and restores it on player release. The right side changes system media volume. [PlayerMenu](app/src/main/kotlin/io/github/artogai/graypipe/PlayerMenu.kt) is a child of the player view. It anchors each list to the triggering button, keeps the header visible and hides the center and bottom controls. A request token prevents a late subtitle or audio response from reopening a dismissed menu. The menu handles Back before the activity and closes on resize.

Copy and Share use the public youtu.be link built from the video ID. The long-press menu captures the position when it opens and offers a timestamped copy in whole seconds. [SubtitleControls](app/src/main/kotlin/io/github/artogai/graypipe/SubtitleControls.kt) uses the prepared caption list when available and downloads JSON3 text only for the selected language. Caption state belongs to the current video. A separate Media3 SubtitleView follows the player position across seeks and speed changes. Its timer stops when the activity is hidden. Caption failures leave playback intact.

Direct quality changes resolve a replacement in the background while the current video keeps playing. Stop the previous decoder before swapping media sources on the same player to avoid stale frames after a resolution change. Retain the last frame, position, speed and play intent during buffering. HLS quality changes use Media3 track constraints. Opening the audio menu uses the prepared list or requests it if missing or expired. Keep the signed URLs only in memory. Selecting an alternate replaces the original audio, filtering out embedded HLS audio if necessary. A playback failure with alternate audio first retries the standard source, except on HTTP 429.

Every new video starts with **Prefer original**. Device language is never a selection criterion. Direct relies on InnerTubeX's original-content tag preference. For HLS, prefer an original label, then a non-dubbed main or default rendition, then stable manifest order. A stream with no distinguishing metadata cannot be verified as original. Manual audio selection belongs to the current video only and survives quality changes and activity recreation.

**Next step** — get feedback on controls and startup responsiveness on a physical phone before refining gestures or layout.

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
5. The Android player adapter turns the source into Media3 inputs. A future player interface can expose playback commands, state and errors to core. The current controller uses Media3 directly. Surfaces, decoders, buffering and media sessions stay in Android.

## Failure and recovery

**Before playback**, try each distinct profile once in order. Advance only for an unsupported profile, a profile mismatch or no usable stream. One client reporting an unavailable video maps to no stream. Stop on success, access restrictions, network errors, rate limits or unknown failures. Return the last failure on exhaustion. Cancellation discards late results and prevents further attempts.

**During playback**, preserve the current position, play/pause intent and quality preference. On HTTP 403 or a playback error after source expiry, request fresh links once per profile before advancing. A second failure on that profile advances to the next candidate. Resolution never goes backwards during automatic recovery. Manual retry and a new video reset the refresh budget. After 15 seconds without position changes while playback is expected, advance to the next candidate. Pause, audio suppression and seeks reset the progress timer. The timeout is a prototype setting and slow networks may also trigger it. Media3 skips automatic retries for HTTP 403 and 429. Media HTTP 429 stops automatic recovery. When no profile remains, offer manual retry from the first profile. Resume at the saved playback position. If the user switches videos, cancel the old work and discard late results.

Android emits profile names, elapsed extraction times, first-frame events, error codes, positions and recovery decisions under the GrayPipePlayback log tag. The JVM resolver exposes the same attempt outcomes through a callback. On the emulator, an injected HTTP 403 at 207132 ms recovered through a Direct refresh. Two consecutive injected failures on the same video led to VisionOS HLS at that position. The fault injection was temporary.

**Earlier evidence.** in a separate Linux experiment with [InnerTubeX 0.14.0](https://github.com/MetrolistGroup/innertubex/releases/tag/v0.14.0), a TV stream returned HTTP 403 after about a minute. Switching to VisionOS Direct restored both tracks near the saved position. This was a transport and decoding experiment outside the app. In an Android API 35 emulator test, injecting HTTP 403 on a Direct range request switched playback to real HLS at the saved position. A separate run encountered a real HTTP 403 during startup and played via HLS. These checks do not establish a long-term success rate.

## Source selection

Use VisionOS Direct first, then VisionOS HLS, then iOS Producer HLS. [VisionManifest](youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/VisionManifest.kt) reads the VisionOS player response because the library can select segmented live formats as files. Validate playability, video identity and the HTTPS manifest host. Request the manifest afresh during recovery so cached metadata cannot return a stale link.

For active broadcasts, reject direct file URLs marked with `live=1` or `source=yt_live_broadcast`. The HLS player starts at its default live position. The timeline replaces elapsed time and duration with a LIVE action that returns there after a pause or seek. The footer and scrub bubble show delay relative to the target live offset, falling back to the default window position. A five-second tolerance absorbs normal variation. The footer timer runs only while visible. A behind-window error gets one automatic rejoin per player. Media3 controls the moving seek window. Skip VOD metadata and preview requests. Archived broadcasts can play as ordinary videos.

Samsung TV Direct remains experimental. Earlier experiments covered two-minute decoding and seeks on two public videos. Samsung took 7–17 seconds to resolve. A combined 360p MP4 also worked on one video. These observations are a baseline, not a reliability guarantee.

Defer SABR, YouTube's session-based streaming protocol. Some sessions returned valid initial segments and later required attestation. A list of formats or a successful first request is insufficient evidence of sustained playback.

## Network policy

Reuse one extractor instance. It serializes extractions and sets a 30-second timeout. InnerTubeX creates isolated Ktor clients that share the OkHttp engine, so the API interceptor runs there. Initial limits are 12 calls per extraction and 250 ms between starts, including library calls. HTTP 429 stops further calls for this extraction and pauses the instance until Retry-After (seconds or HTTP date, minimum one second, default one minute). The resolver refreshes failed media sources separately from API throttling.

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

Default `test` and `build` must never contact YouTube. The opt-in Linux tests check HTTP 206, range, MIME type and 16 KiB from each direct track. Simulated profile failures exercise iOS Producer HLS. Separate cases verify VisionOS HLS for a reported video and an active broadcast. Each case reads 4 KiB per selected segment. Sustained playback and fixture tests are still pending. Test actual Android decoding, synchronization and lifecycle separately.

For a recurring live failure, first distinguish a service change from a runner network or IP restriction. The eventual CI agent should reproduce the failure, add a regression case, verify the fix and open a PR for review. Keep the extractor version pinned. Consider a fork or remote configuration only when a concrete failure warrants it.

## Maintaining this document

Update this file at the end of each major milestone or when a decision changes a module boundary or user-visible flow. Move completed work into the current state, record the next acceptance criterion and remove stale assumptions. Keep routine implementation details in code and tests.
