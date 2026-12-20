# GrayPipe architecture

Start here for the design and current milestone. See the [README](README.md) for build commands.

## Current state

[MainActivity](app/src/main/kotlin/io/github/artogai/graypipe/MainActivity.kt) opens the local subscription feed. Its header opens a searchable list of subscriptions. [Browser](app/src/main/kotlin/io/github/artogai/graypipe/Browser.kt) keeps the current search and optional channel list in activity memory while the player is visible. Back returns to the previous list and its scroll position. Closing search drops the results. No search history is persisted.

[YouTubeLink](core/src/main/kotlin/io/github/artogai/graypipe/core/YouTubeLink.kt) parses pasted and shared links locally. A recognized video URL opens the player directly on submission. Shared text can surround the link. The first recognized link is used. Search results also pass only a video ID to playback. Shorts links use the regular player.

### Subscriptions and storage

[Home](app/src/main/kotlin/io/github/artogai/graypipe/Home.kt) observes the local database and keeps stable video keys during refresh. A button jumps to new uploads when the user has scrolled down. Channel pages support subscribe and confirmed unsubscribe. Swiping left in the channel list opens the same confirmation dialog. The pull indicator acknowledges each gesture briefly. The thin progress bar follows actual work. The Android document picker handles NewPipe JSON and Takeout CSV input and JSON export. Imports use validated channel IDs and merge without overwriting existing subscriptions.

[SubscriptionRefresh](core/src/main/kotlin/io/github/artogai/graypipe/core/Subscriptions.kt) owns scheduling behind SubscriptionStore and ChannelSource. One app-scoped coordinator runs on foreground entry without active playback and on direct return from the player to the feed. Automatic runs check at most 100 due channels. Swiping checks every eligible channel. Following and importing target only newly added channels, without the automatic cap. Gestures during a run are ignored. An existing pass may finish while a video plays.

| Automatic interval | Earliest manual check since last success |
|---|---|
| 15 minutes | 5 minutes |
| 30 minutes | 10 minutes |
| 1 hour | 15 minutes |
| 4 hours | 30 minutes |
| 12 or 24 hours | 1 hour |

New channels and checks overdue by at least a day go first. Shorter refresh intervals then take priority. Up to three workers check batches of 50 channels with a random 6–12 second pause between batches. A channel can require multiple HTTP requests. There is no additional per-request delay within a batch. Six consecutive failures stop scheduling and trigger a one-minute cooldown. Individual errors keep the cached feed visible without a toast and use per-channel backoff even for manual checks.

On HTTP 429, stop scheduling channels and follow-up requests. Let in-flight responses finish and persist successful results, including usable Atom data if browse is blocked. A rate limit does not increment individual channel failure counts. A valid Retry-After deadline is shared by the feed, search and playback API clients. Missing or malformed headers pause only the affected client, for 1, 5, 15 and then 60 minutes while limits repeat. An hour without limits after the last pause starts the sequence over. Successful responses do not reset it, because Atom feeds and visitor requests can succeed while browse or player stay limited. Timers are in memory and expiration does not schedule an automatic retry.

Each completed channel persists independently. The first available thumbnail URL stays stable across Atom and browse updates to prevent image reloads.

[FeedService](app/src/main/kotlin/io/github/artogai/graypipe/FeedService.kt) runs as a dataSync foreground service during active checks so a refresh can finish while the activity is minimized. It stops when the coordinator becomes idle. Task removal or a service timeout cancels the run. No periodic job is scheduled. After process death the next foreground start checks outstanding channels.

[YouTubeFeed](youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/YouTubeFeed.kt) checks Atom feeds first. Each request has an eight-second timeout. It consults the Videos tab on initial sync, changes, unavailable feeds and periodic reconciliation. A suitable open channel page can supply the initial metadata. Reconciliation repeats every six to eight days, spread by channel ID so an imported batch does not browse together each week. Videos tab calls are spaced 1.5 to 3 seconds apart across parallel checks. Atom feeds are static files and are not spaced. Atom supplies exact timestamps and explicit Shorts links are skipped. Atom also lists scheduled streams and premieres, with zero views. An unwatched entry is kept only when the Videos tab lists it as an upload. When the tab omits it, it is withdrawn and a copy saved earlier is removed. Without the tab a saved copy stays, because Atom views lag behind a real upload. Pruning also removes rows with no views, no duration and not live, which only earlier versions wrote. It asks for the Videos tab once, not on every pass while the stream waits. A stream appears after it airs and has views. Browse-only dates are estimated from English relative ages. The feed is a rolling window of discovered uploads. It does not backfill every page or reliably detect current broadcasts.

[RoomSubscriptions](storage/src/main/kotlin/io/github/artogai/graypipe/storage/Storage.kt) uses Room 3 and bundled SQLite. The schema tracks channels, subscription generations with refresh state and indexed videos. A transaction checks the generation before merging videos and advancing refresh state. Removing a channel cascades to its subscription and videos. A collaboration listed by several subscribed channels keeps a row per channel, so unsubscribing from one keeps it in the feed. The feed shows it once and prefers an exact Atom time. Retention is 180 days. Keep the versioned Room schema and provide migrations on changes.

In this version Android backup is disabled. Feed thumbnails use a 150 MiB Coil disk cache, separate from memory-only search requests. Avatars load on demand into private WebP files, refresh weekly and are removed on unsubscribe. Disk cache eviction is independent of the database. Exported files are controlled by the user.

### Search and channel uploads

- [SearchProvider](core/src/main/kotlin/io/github/artogai/graypipe/core/Search.kt) exposes suggestions and paged results. Each submitted query or channel gets its own cursor, duplicate suppression and scroll state. A failed page leaves earlier items and the cursor intact. Repeated cursors stop pagination.
- Suggestions start 120 ms after the last edit from the first nonblank character. Editing cancels pending work. Submitting or selecting a suggestion runs the search immediately. The suggestion service receives query text. Recognized URLs skip suggestions.
- [YouTubeSearch](youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/YouTubeSearch.kt) uses anonymous WEB search and browse requests via a separate InnerTubeX session with the device language and country. Suggestions use YouTube autocomplete. Search has independent timeouts and shares explicit Retry-After deadlines with playback. Requests that do not act as a specific YouTube client, such as Atom feeds, captions, storyboards and images, send the desktop browser User-Agent of the InnerTubeX WEB client, as NewPipe does. Without this, Ktor and OkHttp would announce themselves. Client requests keep the agent InnerTubeX chose. A result page request survives scrolling, tab changes and leaving composition, so an answer already on its way is never requested again. Feed rows are formatted on a background dispatcher, and screens stop collecting the feed while hidden. They do not consume the playback extraction budget.
- [SearchParser](youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/SearchParser.kt) preserves top-level order, accepts videos, broadcasts and channels, and skips shelves including dedicated Shorts sections. All uses the standard search parameter. Videos and Channels request explicit filters. Channel pages list Videos, Live and Shorts in that order when the first browse response offers them. The first request opens Videos, or the first available tab for stream-only channels. Other tabs load when settled in the pager, keep separate continuations and scroll positions, and hide scheduled broadcasts. Subscriptions are seeded only from the Videos grid. Coil loads visible thumbnails with disk caching disabled.
- Offline tests cover parsing, cancellation and continuation handling. The opt-in LiveSearchTest checks autocomplete, two pages each of search results and channel uploads, and that the channel Atom feed parses with exact times. Rankings vary across requests.

### Playback

Android and the opt-in Linux tests share [OrderedPlaybackResolver](core/src/main/kotlin/io/github/artogai/graypipe/core/PlaybackResolver.kt) and [YouTubeExtractor](youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/YouTubeExtractor.kt). The adapter uses InnerTubeX v0.14.0 with remote configuration disabled. It verifies the video and profile returned by the library. VisionOS Direct provides separate tracks. The resolver also supports HLS, Samsung TV Direct and a combined MP4.

[MainActivity](app/src/main/kotlin/io/github/artogai/graypipe/MainActivity.kt) binds to the in-process [PlaybackService](app/src/main/kotlin/io/github/artogai/graypipe/PlaybackService.kt). This MediaSessionService owns ExoPlayer and one MediaSession for system and headset controls. A replacement player is attached to the same session. The [PlaybackController](core/src/main/kotlin/io/github/artogai/graypipe/core/PlaybackController.kt) in core owns extraction, timeouts, recovery, the stall watchdog, quality and audio changes. It drives the player through the narrow PlayerHandle interface, so JVM tests cover these rules with a fake player. [AppGraph](app/src/main/kotlin/io/github/artogai/graypipe/GrayPipeApp.kt) creates the catalog, network monitor, profile history, avatars and database once per process. The build flavor selects the catalog and network monitor. Android keeps the service in the foreground during playback. While no activity is visible, the service disables the video track so only audio downloads and decodes, as NewPipe and Grayjay do. Media3 keeps the audio stream and resumes video from the current position. HLS and SABR keep video. HLS downloads video even while the track is disabled (ExoPlayer issue 9282, noted by NewPipe), and re-enabling it restarted the variant and briefly paused audio. SABR would start a new session. The player keeps 20 seconds behind the playhead, so short backward seeks stay local. Locking the screen or leaving the activity keeps the same player running. Returning reconnects to the current position. Closing the video or removing the task releases playback and stops the service. The activity owns views and gestures. Saved playback state includes the video ID, position, play intent, speed, height preference, audio track ID and the current and refreshed profiles. [MediaPlayer](app/src/main/kotlin/io/github/artogai/graypipe/MediaPlayer.kt) passes headers to Media3, which merges separate tracks, plays a combined file or reads HLS and handles audio focus. [RangeDataSource](app/src/main/kotlin/io/github/artogai/graypipe/RangeDataSource.kt) reads direct files of known length in ranges of up to 1 MiB. Unknown lengths use the default HTTP reader. Compose hosts PlayerView. Auto prefers heights up to 1080p.

[WatchScreen](app/src/main/kotlin/io/github/artogai/graypipe/WatchScreen.kt) keeps a single PlayerView mounted for each ExoPlayer across portrait, fullscreen and minimized layouts. The activity owns the minimized flag. [PlayerMotion](app/src/main/kotlin/io/github/artogai/graypipe/PlayerMotion.kt) measures portrait drags in the stationary parent. The whole page slides down as one sheet without scaling the video, until its top edge becomes the mini bar. The opaque bar covers the video instead of dimming it and shows the opened row's thumbnail when there is one. The finger's speed at release decides first (200 dp/s), then a distance of 72 dp, otherwise the page returns. A short flick is enough and a slow nudge springs back. A stiff critically damped spring finishes the transition in about 200 ms. Swiping down or selecting the channel reveals the browser above the mini-player. Expanding restores the watch page scroll position. Only selecting another video should start a new extraction during navigation. Back on the portrait page minimizes. Close is on the mini-player. In landscape, Back and the fullscreen button lock the opposite orientation. An OrientationEventListener releases the lock once the phone is held to match, as YouTube does. The last reading is checked when the lock changes, because a still phone reports nothing new. With auto-rotate off the lock stays until minimize or close. Large screens, multi-window and freeform windows can ignore the request. When an earlier portrait request left the window landscape, Back minimizes. The notification opens the activity with an expand action. While extraction runs, the page shows the row the video was opened from, with its thumbnail behind a spinner. Shared links and failures still use the fullscreen screen. The service keeps the session alive and publishes metadata for the current player. A standalone video never autoplays the next recommendation.

In portrait the video stays pinned above a scrolling title, channel, statistics and initial recommendations. The title expands to show the description. Subscription controls stay on the channel page. Vertical brightness and volume gestures are fullscreen-only. The mini-player exposes play/pause, close and a progress line.

[PlayerControls](app/src/main/kotlin/io/github/artogai/graypipe/PlayerControls.kt) uses a custom Media3 controller layout. Native progress updates drive the time bar without periodic Compose recomposition. The footer switches to two rows below 520 dp. The portrait header contains controls only. The overflow menu contains audio tracks and available chapters. Edge gradients disappear during scrubbing. The buffering indicator waits 400 ms to avoid flashing on quick seeks. Title and channel come from the extraction response. After the first frame, one optional YouTube next request supplies WatchInfo including chapter markers, channel identity, statistics, description and the first page of related videos. Browse only the secondary watch column for recommendations. Ignore ads, duplicate IDs and the current video. Author chapters take precedence over automatic chapters.

After the first rendered frame the service prepares the audio and subtitle menus. [PlayerDetailsCache](youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/PlayerDetails.kt) shares one VisionOS player lookup between these menus and the preview, including concurrent requests. InnerTubeX returns selected streams at startup, so this lookup is separate from playback extraction. The adapter keeps one parsed video in memory for up to 30 minutes or until audio URLs expire, whichever comes first. A failed lookup is reusable for only five seconds to avoid a burst of retries. A failed caption download invalidates the entry. The existing API request budget and rate limit still apply.

[ScrubPreview](app/src/main/kotlin/io/github/artogai/graypipe/ScrubPreview.kt) displays the target time and chapter during a drag. After the first rendered frame it preloads and decodes just the small overview sheet when available. A drag can also start the lookup if the view attached late. The YouTube adapter parses thumbnail grids and keeps their signed URLs private. The core maps times to sheet and cell coordinates. Android draws from a small overview during fast movement and loads a higher resolution sheet after the target sheet stays stable for 85 ms. It caches up to 6 MiB of detail sheets per player. Missing images leave the text visible. Releasing the player cancels preview work.

[PlayerGestures](app/src/main/kotlin/io/github/artogai/graypipe/PlayerGestures.kt) handles taps and vertical swipes outside controls. Double taps seek by 10 seconds. Additional taps on the same side accumulate skips. Directional arrows show the total on that side. Volume and brightness gestures hide the controller and show a central level ring until release or cancellation. Holding temporarily sets 2× and releasing restores the previous speed. Mute changes only the player volume. The left side adjusts window brightness and restores it on player release. The right side changes system media volume. [PlayerMenu](app/src/main/kotlin/io/github/artogai/graypipe/PlayerMenu.kt) is a child of the player view. It anchors each list to the triggering button, keeps the header visible and hides the center and bottom controls. A request token prevents a late subtitle or audio response from reopening a dismissed menu. The menu handles Back before the activity and closes on resize.

Copy and Share use the public youtu.be link built from the video ID. The long-press menu captures the position when it opens and offers a timestamped copy in whole seconds. [SubtitleControls](app/src/main/kotlin/io/github/artogai/graypipe/SubtitleControls.kt) uses the prepared caption list when available and downloads JSON3 text only for the selected language. Caption state belongs to the current video. A separate Media3 SubtitleView follows the player position across seeks and speed changes. It wakes at the next cue boundary and stops when the activity is hidden. Caption failures leave playback intact.

Direct quality changes resolve a replacement in the background while the current video keeps playing. Stop the previous decoder before swapping media sources on the same player to avoid stale frames after a resolution change. Retain the last frame, position, speed and play intent during buffering. HLS quality changes use Media3 track constraints. Opening the audio menu uses the prepared list or requests it if missing or expired. Keep the signed URLs only in memory. Selecting an alternate replaces the original audio, filtering out embedded HLS audio if necessary. A playback failure with alternate audio first retries the standard source, except on HTTP 429.

Every new video starts with **Prefer original**. Device language is never a selection criterion. Direct relies on InnerTubeX's original-content tag preference. For HLS, prefer an original label, then a non-dubbed main or default rendition, then stable manifest order. A stream with no distinguishing metadata cannot be verified as original. Manual audio selection belongs to the current video only and survives quality changes and activity recreation.

**Next step** — check real feed coverage, refresh duration and scroll behavior with a large subscription list on a phone.

The flows below include planned behavior.

## Scope

The first end-to-end prototype opens a YouTube link and plays the video without sign-in. Keep the interface lightweight. Show related videos below the player. Later, add audio/video downloads. Preserve YouTube's search order and respect the user's language and region. Shorts use the regular player. A separate Shorts feed and YouTube's home feed are out of scope. Cast is optional and comes last.

## Module boundaries

| Module | Depends on | Responsibility |
| --- | --- | --- |
| `:core` | No other project module | Kotlin models, contracts, source selection and recovery rules |
| `:youtube` | `:core` | InnerTubeX adapter, client profiles, HTTP policy and error translation |
| `:storage` | `:core` | Room schema, transactions, SQLite queries and observable feed |
| `:app` | `:core`, `:youtube`, `:storage` | Compose UI, Media3, Android lifecycle and dependency wiring |

Android and Linux diagnostics must use the same extraction implementation. Keep Android, Media3 and InnerTubeX types out of `:core`. Use constructor injection. JVM-only libraries are acceptable behind adapters. A future iOS client may reuse portable logic, but KMP is not a current build requirement.

## From link to playback

1. The app turns the link into a video ID and passes it with the preferred quality to the playback controller.
2. The caller supplies an ordered list of profiles when constructing the resolver. A profile describes a YouTube client and how it requests media. Core treats its ID as opaque. Only `:youtube` maps it to a concrete library profile.
3. The extractor tries one requested profile. It returns a selected source or a classified failure. The resolver owns cross-profile retries. Record the actual profile used so a library fallback cannot silently count as a successful test of the requested profile.
4. A source carries the video and profile IDs, selected quality, known quality options, expiry when available, and the information needed to read the media. Support separate audio and video, a combined file, and HLS. An HLS manifest may provide qualities even when the extractor reports none. Changing quality may require fresh extraction.
5. The Android player adapter turns the source into Media3 inputs. The core controller sees the player only through PlayerHandle: position, play intent, buffering, quality constraints, media replacement and release. Errors return as typed playback problems. Surfaces, decoders, buffering and media sessions stay in Android.

## Failure and recovery

**Before playback**, [OrderedPlaybackResolver](core/src/main/kotlin/io/github/artogai/graypipe/core/PlaybackResolver.kt) tries distinct profiles in order. Unsupported profiles, mismatches and missing streams advance to the next candidate. InnerTubeX also reports client-specific blocks such as "not available on this app" as unavailable, so an unavailable answer advances too, down to SABR. Restrictions, unknown failures and rate limits stop resolution. A network failure is retried once per resolution on the same profile after one second. If the device is still online, a repeated failure is treated as specific to that profile and resolution moves to the next one. Losing the connection stops resolution and leaves the wait to the controller. Cancellation discards late results.

**During playback**, [PlaybackNetwork](app/src/main/kotlin/io/github/artogai/graypipe/PlaybackNetwork.kt) maps Media3 errors into [core recovery decisions](core/src/main/kotlin/io/github/artogai/graypipe/core/Recovery.kt). The controller owns one retry budget per video across player replacements. It saves the playback position, play intent, speed, mute, quality preference and manual audio selection. New videos and manual retries reset the budget.

| Signal | Action |
| --- | --- |
| Offline | Wait up to 60 seconds for a default internet network. Allow 1.2 seconds for a handover and discard stale idle API sockets. Closing the video cancels the wait. |
| Connection error or HTTP 5xx | Retry after one and two seconds with up to 250 ms jitter. Reset after two minutes without a retry. Exhaustion stops on connection errors and advances on server errors. |
| HTTP 403, 404, 410, expired link or stuck HLS playlist | Refresh once per profile, then move forward. Refresh signed alternate audio links on access failures. A repeated failure with alternate audio tries original audio first. |
| Decoder or format error | Drop alternate audio if active, then try another source. |
| No progress for 15 seconds while playback is expected | Refresh HLS or SABR once or move to the next profile. Pause and audio suppression reset the timer. |
| SABR session verification required | Stop automatic recovery and explain the verification request. |
| HTTP 429 | Stop automatic recovery and pause API requests using Retry-After. |
| Other errors | Stop and offer manual retry unless an alternate audio track or expired source can be replaced. |

A repeated access failure after refreshing the same profile on two distinct videos within ten minutes moves it to the end for ten minutes. The order stays fixed during a video. History is in memory only. A single missing video, network outage or decoder error cannot demote a profile.

The watch page retains the last source for the selected video while the player is being replaced. Only the video area shows recovery progress. The service detaches the view before releasing Media3. Metadata waits 250 ms after the first frame to avoid starting additional lookups during immediate access failures.

After connectivity is available, resolving an initial source has a 35-second overall budget. Refreshing the same profile after an access or missing-media error has an eight-second budget, including metadata invalidation. If it times out while online, try the next configured profile. Other recovery lookups have a 15-second budget. These limits are separate from Media3 buffering and the offline wait.

Android emits local session and attempt counters, profile names, extraction and first-frame timings, prolonged buffering, error codes, positions and recovery decisions under the GrayPipePlayback log tag, together with the chosen video and audio decoders, input formats and dropped frames. Exclude video IDs, titles, links and headers. The JVM resolver exposes the same attempt outcomes through a callback. On the emulator, an injected HTTP 403 at 207132 ms recovered through a Direct refresh. Two consecutive injected failures on the same video led to VisionOS HLS at that position. The fault injection was temporary.

In a separate Linux experiment with [InnerTubeX 0.14.0](https://github.com/MetrolistGroup/innertubex/releases/tag/v0.14.0), a TV stream returned HTTP 403 after about a minute. Switching to VisionOS Direct restored both tracks near the saved position. This was a transport and decoding experiment outside the app. In an Android API 35 emulator test, injecting HTTP 403 on a Direct range request switched playback to real HLS at the saved position. A separate run encountered a real HTTP 403 during startup and played via HLS. These checks do not establish a long-term success rate.

## Source selection

The default order is VisionOS Direct, VisionOS HLS, iOS Producer HLS, Samsung TV Direct, iOS combined MP4 and finally VisionOS SABR. [VisionManifest](youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/VisionManifest.kt) reads the VisionOS player response because the library can select segmented live formats as files. Validate playability, video identity and the HTTPS manifest host. Request the manifest afresh during recovery so cached metadata cannot return a stale link.

For active broadcasts, reject direct file URLs marked with `live=1` or `source=yt_live_broadcast`. The HLS player starts at its default live position. The timeline replaces elapsed time and duration with a LIVE action that returns there after a pause or seek. The footer and scrub bubble show delay relative to the target live offset, falling back to the default window position. A five-second tolerance absorbs normal variation. The footer timer runs only while visible. A behind-window error gets one automatic rejoin per player. Media3 controls the moving seek window. Skip VOD metadata and preview requests. Archived broadcasts can play as ordinary videos.

Samsung TV Direct takes longer to resolve. The iOS combined fallback accepts only an HTTPS Googlevideo MP4 with itag 18. It carries both tracks, typically at 360p. An alternate audio selection replaces the embedded audio. A single-file fallback cannot provide other resolutions.

VisionOS SABR is experimental and stays last even when profile history changes the order. [Sabr](youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/Sabr.kt) validates the video and both track bootstraps. InnerTubeX manages separate audio and video sessions using the same playback clock. Its media client shares the API rate limit. A player reload request follows the access failure budget. A session can require verification after a successful start.

[SegmentInput](core/src/main/kotlin/io/github/artogai/graypipe/core/SegmentInput.kt) passes each fragment to the blocking reader through a rendezvous channel. Closing the reader cancels its producer. [SegmentMedia](app/src/main/kotlin/io/github/artogai/graypipe/SegmentMedia.kt) feeds Media3 Matroska or fragmented MP4. Private seek positions represent milliseconds. Seeking outside the buffer starts a session at the target time and reuses the parsed header for nonzero seeks. The service owns retries because byte offsets cannot resume these sessions. Linux diagnostics send initialization and media fragments to PyAV for each seek.

## Diagnostics

[Diagnostics](core/src/main/kotlin/io/github/artogai/graypipe/core/Diagnostics.kt) is a process-wide sink. Android mirrors each line to logcat as GrayPipe plus the area name and to two rotating private files of 512 KiB each, written on a background thread. Logcat on a busy phone keeps only minutes, so the file is the record for problems noticed later. The overflow menu exports it. Debug builds can also read it with `run-as`. Every line passes through a filter that removes URL queries and fragments.

- A refresh pass logs one line: channels, successes, failures by kind, Atom used, rejected or missing, Videos tab loads, stop reason and duration. An unreadable Atom feed counts as rejected, not as a network failure.
- Parser failures in search, feed and metadata, unknown extraction errors and storage failures log a warning. The first occurrence of each kind includes a stack trace.
- An uncaught exception is written synchronously before the default handler ends the process. On Android 11 and later, the next start records why earlier processes ended, such as a crash, ANR, low memory or a user stop.

## Network policy

Reuse one extractor instance. It serializes extractions and sets a 30-second timeout. InnerTubeX creates isolated Ktor clients that share the OkHttp engine, so the API interceptor runs there. Initial limits are 12 calls per extraction and 250 ms between starts, including library calls. HTTP 429 stops further calls for this extraction and pauses the instance until Retry-After (seconds or HTTP date, minimum one second). Without a header the pause escalates as described for subscriptions. Player lookups reuse the session visitor identity and request a fresh one only for a bot check ("Sign in to confirm you're not a bot"). Age gates also report LOGIN_REQUIRED, but a new visitor cannot lift them. VisionOS HLS fills the details cache from its own player response, so menus and preview need no second lookup. The resolver refreshes failed media sources separately from API throttling.

Keep media buffering and range requests separate from API throttling. Preview sheets use their own image client outside the extraction lock and API budget, with a 3.5-second timeout and a 1 MB limit per sheet. The storyboard lookup itself still counts against the API budget. Never log signed URLs, cookies, tokens or raw request headers. Sanitize test fixtures and CI reports.

## Verification and CI

| Check | When | What it proves |
| --- | --- | --- |
| JVM unit tests | Every change | Model invariants, fallback, stop conditions and cancellation with fakes |
| Offline integration tests | Every change | Parsing, error mapping and navigation across catalog pages |
| Android `uiTest` | Android UI and player changes | Offline search, channel subscriptions, playback, rotation, gestures, screenshots and recovery |
| Live smoke test | Explicit request or scheduled CI | Selected formats and readable media from real YouTube |
| Live playback matrix | Scheduled or targeted investigation | Per-profile behavior over at least 120 seconds, forward and backward seeks, recovery |

Gradle verifies dependency checksums from `gradle/verification-metadata.xml`. JitPack builds InnerTubeX and QuackJS from tags on demand, so a moved tag would otherwise change code silently.

Default `test` and `build` must never contact YouTube. Keep fallback decisions, URL handling, UTF-8 autocomplete parameters and parser edge cases offline. The four explicit smoke checks sample direct tracks (HTTP 206, range, MIME type and 16 KiB per track), an active HLS broadcast (4 KiB per selected segment), search, channel pagination and the channel Atom feed, and metadata. Chapters, subtitle text and a preview sheet share one player lookup. The extended suite adds two VOD HLS profiles and an alternate audio track.

The [offline catalog](core/src/testFixtures/kotlin/io/github/artogai/graypipe/core/OfflineCatalog.kt) shares data and continuations between JVM and Android tests through `VideoCatalog`. Keep focused fakes for resolver and rate-limit rules. Debug and release use `app/src/online` for YouTube and ranged HTTP. Only the `ui` build uses the local catalog, a synthetic 20-second MP4 with silent audio and an asset data source. Its manifest removes internet permission and external launch filters. A one-shot HTTP 403 at the media boundary suspends the subsequent metadata refresh so the test can inspect the watch page before resuming recovery.

[Android tests](app/src/androidTest/kotlin/io/github/artogai/graypipe/PlayerUiTest.kt) drive MainActivity, Room, PlaybackService and Media3 through Compose and Espresso. Recomposing the whole activity on each playback state change can leave a paused surface black after rotation, so the activity observes only the current video. Compare the paused player at five seconds against reviewed images on the [reference emulator](README.md#run-offline-android-tests). During rotation, derive fullscreen layout from current window constraints. Orientation configuration can arrive a frame late and leave a paused surface cropped until playback resumes.

[LiveChecks](youtube/src/test/kotlin/io/github/artogai/graypipe/youtube/LiveChecks.kt) shares one network interceptor across API, discovery and media clients in a single sequential Gradle worker. It limits a run to 40 HTTP exchanges, including redirects, with at least one second between starts. A 429 or an attempt beyond the budget fails the current check and skips the rest. This budget is local to the test worker. Independent runs and the separate diagnostic have no shared budget.

The optional [Linux diagnostic](README.md#check-a-specific-video) uses the same extractor with PyAV for paced decoding and seek checks. It tests sources individually without simulating Media3 recovery. Offline fixtures exercise metadata parsing and failure handling. Test actual Android decoding, synchronization and lifecycle separately.

For a recurring live failure, first distinguish a service change from a runner network or IP restriction. The eventual CI agent should reproduce the failure, add a regression case, verify the fix and open a PR for review. Keep the extractor version pinned. Consider a fork or remote configuration only when a concrete failure warrants it.

## Maintaining this document

Update this file at the end of each major milestone or when a decision changes a module boundary or user-visible flow. Move completed work into the current state, record the next acceptance criterion and remove stale assumptions. Keep routine implementation details in code and tests.
