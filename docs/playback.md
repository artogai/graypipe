# Playback

How a video goes from a link to the screen, how it recovers and how the player behaves. See [architecture](architecture.md) for the module map and the settled decisions.

## Behavior

### Watch page and mini-player

- In portrait the video stays pinned above a scrolling title, channel row, statistics and the first page of recommendations. Tapping the title shows the description, the full view count and the date. A video of several channels shows and opens the first one. Subscription controls live on the channel page, not here.
- Selecting a recommendation starts that video. A video stops at the end; the next recommendation does not start on its own. Only a playlist goes on by itself.
- Swipe down on the picture, tap its down arrow or press Back to minimize. A short flick is enough. Tapping the channel opens its page with the mini-player visible. Tap the mini-player or swipe up to expand. The mini-player has play/pause, next, **×** to close and a progress line.
- **Next** plays the first recommendation that was not tried since the player opened, whether it played or failed, or simply the first one when all were. It is a tap, not autoplay. Until recommendations load, and when there are none, it does nothing: the app dims it, the notification and the lock screen show it as usual. No button disappears while a video loads, so the others never shift. Scheduled streams are skipped. After **Previous** it returns to the video you left, until you choose another one, as in a browser. YouTube reorders recommendations on every load, so asking again would open something else.
- **Previous** starts the video over. Within the first 3 seconds, and always on a live broadcast, it opens the video played before. While the app reconnects, the same rule uses the place where playback stopped. Closing the player forgets that history. The full player, the notification, the lock screen and headsets follow the same rules. The mini-player has no previous button, to leave room for the title.
- **Next** and **Previous** return to the place where a video was left, so an accidental tap loses nothing. A video chosen in a list or by a link starts over. So does one left in its last 10 seconds, and autoplay. Live broadcasts open at the live edge. The places live in memory until the player closes.
- A video opened from a playlist follows it. **Next** and **Previous** go through the playlist in its order, not through recommendations or history. On the last video next is dimmed, on the first one previous starts it over. If the next page of the playlist failed to load, next loads it and goes on. A line under the channel shows the playlist and the place, such as `3 / 24`, or `3 / 100+` while more pages exist. After five pages in a row without a video that can play, such as a long run of videos for members, loading stops until the viewer taps next or **Load more**. Tapping it opens the playlist with the mini-player. Whenever the player gives way to the playlist, the current video is in view: the list stays where it was if at least half of the row is visible, otherwise the row moves to the top. When a video ends, the next one starts, also with the screen off; after the last one playback stops. A setting turns this off, and a paused video dragged to its end does not count. Speed and mute carry over, as nobody chose the next video. A video that fails to open stops the playlist with its error. Selecting anything outside the playlist leaves it, and **Previous** then returns to the video and its playlist. Minimizing and rotation keep it; when Android ends the app, only the video is restored.
- Below the channel row, the tabs **Recommended** and **Comments** switch the list underneath by tap or swipe. They share the width equally with centered labels, like channel tabs. There is no comment count: it arrives late and made the tabs look uneven. Scrolling moves the title away and leaves the tabs at the top. Each tab keeps its place, and an open reply thread waits on its tab. Both tabs appear at once, like the Recommended header always did; the first page arrives with the recommendations after the first frame, with a spinner until then. When comments are off, the tab shows YouTube's message. Live broadcasts have no Comments tab. The opened row tells until the extraction is there; a stream may have ended since.
- While extraction runs, the page shows the row the video was opened from, with its thumbnail behind a spinner. Shared links and failures use a fullscreen status screen with **Retry** and **Back**.
- A video that fails to open shows YouTube's own explanation, such as "available to this channel's members". It comes with the VisionOS player response, so it costs no request. Deleted videos and those blocked in a country both answer "This video is unavailable"; the screen then names the possible causes. **Open in YouTube** opens the YouTube app, or the browser without it. **Pitfall:** the browser gets the `m.youtube.com` address. YouTube redirects phones there from `youtu.be` and `www`, and at a redirect a browser may hand the link back to GrayPipe.

### Comments

- Top comments in YouTube's order. No sort choice and no writing, since there is no sign-in.
- Each comment shows the avatar, the name (highlighted for the creator), the time, up to four lines of text (tap to expand), likes, a gray heart from the creator, "Pinned" and a gray replies button.
- "N replies" opens the thread in the Comments tab: the full parent comment on top, then flat replies. YouTube has only one reply level. The back arrow or Back returns to the comments at the same scroll position.
- Links in the text, here and in the description: a timestamp seeks the current video, a link to another video plays it, a playlist opens as [from outside](discovery.md#behavior), a link that puts the current video into a playlist joins it without restarting, a channel mention, avatar or link opens the channel, and web links open in the browser. YouTube's redirect is removed, so the browser goes straight to the destination.
- Pages load while scrolling. A failed page shows the reason and Retry.

### Controls and gestures

- Tap the video for controls. Resolution and speed open an in-player menu anchored to the button. Back or a tap outside closes it.
- Copy puts the plain youtu.be link on the clipboard. Holding it offers a link at the displayed time in whole seconds, or Android share. On a broadcast, holding opens share.
- CC selects a subtitle language or turns subtitles off. The speaker mutes this player only. **⋮** holds audio tracks, chapters and **Download**. A truncated title expands on tap.
- Double-tap a side to seek 10 seconds. More taps add steps and the arrows show the total. Holding plays at 2× until release.
- Fullscreen only: a vertical swipe on the left changes window brightness for this player, on the right the device media volume. A level ring replaces the controls during the swipe.
- Dragging the timeline previews the time, the chapter and a thumbnail when available. Short vertical marks separate chapters.

### Orientation

In fullscreen, Back returns to portrait first. Back and the fullscreen button lock the opposite orientation until the phone is turned to match, then rotation works again, as in YouTube. With auto-rotate off, the lock stays until minimize or close. Large screens and freeform windows may ignore the request. System bars stay hidden in fullscreen, because the controls have their own back arrow.

A vertical video fills the upright screen instead, because a turned screen makes it a narrow strip. Turning the phone and back returns to where it was before, the page or this fullscreen. Back and the button lead to the page. A playlist keeps this fullscreen for its next vertical video and returns to the page for a horizontal one.

### Background

Audio continues with the screen off or the app hidden. Headset buttons and the media notification work. Tapping the notification opens the full player. Closing the video or swiping GrayPipe from Recents stops playback.

### Live broadcasts

Public broadcasts play in the same player. The timeline shows **LIVE** with a red dot at the live edge. After rewinding, a gray dot and a negative time show the delay. Tapping **LIVE** catches up. The rewind window is whatever YouTube offers. Live playback uses the default audio and has no captions, chapters or preview thumbnails.

Scheduled streams and premieres cannot play. Opening one shows "This stream hasn't started yet or is offline".

### Settings that affect playback

- **Auto quality limit** — 720p, 1080p (default), 1440p or best. Read when each video starts.
- **Autoplay in playlists** — on by default. Read when a video ends.
- **Audio language** — Original (default) or a dub in the device language. See [audio](#audio-tracks).

## Components

- [PlaybackService](../app/src/main/kotlin/io/github/artogai/graypipe/PlaybackService.kt) is an in-process MediaSessionService. It owns ExoPlayer and one MediaSession. A replacement player attaches to the same session. It stays in the foreground during playback. Each video has its own ExoPlayer without a playlist, so the session wraps it in `SessionPlayer`, which sends next and previous to the controller.
- [PlaybackController](../core/src/main/kotlin/io/github/artogai/graypipe/core/PlaybackController.kt) in `:core` owns extraction, timeouts, recovery, the stall watchdog, quality and audio changes. It drives the player through the narrow PlayerHandle interface, so JVM tests cover the rules with a fake player. Keep new playback rules here, not in the service.
- [OrderedPlaybackResolver](../core/src/main/kotlin/io/github/artogai/graypipe/core/PlaybackResolver.kt) tries profiles in order. [YouTubeExtractor](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/YouTubeExtractor.kt) adapts InnerTubeX for one profile at a time. Android and the Linux diagnostic share both.
- [MediaPlayer](../app/src/main/kotlin/io/github/artogai/graypipe/MediaPlayer.kt) turns a source into Media3 inputs: merged separate tracks, a combined file or HLS. [RangeDataSource](../app/src/main/kotlin/io/github/artogai/graypipe/RangeDataSource.kt) reads files of known length in ranges of up to 1 MiB. Unknown lengths use the default HTTP reader.
- [MainActivity](../app/src/main/kotlin/io/github/artogai/graypipe/MainActivity.kt) binds to the service and owns views and gestures. [WatchScreen](../app/src/main/kotlin/io/github/artogai/graypipe/WatchScreen.kt) hosts the PlayerView.

## From link to playback

1. [YouTubeLink](../core/src/main/kotlin/io/github/artogai/graypipe/core/YouTubeLink.kt) turns a link into a video ID, a playlist ID or both. The app passes the video with the quality preference to the controller, and the playlist as its queue. The video starts at once. Its place is looked up in up to five pages of the playlist, 100 videos each. If it is not there or the playlist is private, the video plays alone.
2. The resolver is built with an ordered list of profiles. A profile describes a YouTube client and how it asks for media. Core treats its ID as opaque. Only `:youtube` maps it to an InnerTubeX profile.
3. The first extraction of a launch also loads a watch page and the player code. `prewarm` does this ahead, in the background, when the app opens without a video. It takes the extraction lock, so a video opened meanwhile waits for it instead of loading the same twice. InnerTubeX keeps the result for three hours. A failure is ignored: the video then loads everything itself.
4. The extractor tries one profile and returns a source or a classified failure. The resolver owns retries across profiles. The adapter checks the video and profile the library actually used, so a silent library fallback cannot count as success for the requested profile.
5. A source carries the video and profile IDs, the selected quality, known quality options, expiry and what is needed to read the media. An HLS manifest may provide qualities the extractor did not report. Changing quality on Direct needs a fresh extraction.
6. The controller sees the player only through PlayerHandle: position, play intent, buffering, quality constraints, media replacement and release. Surfaces, decoders, buffering and the media session stay in Android.

## Source selection

Default order: VisionOS Direct, VisionOS HLS, iOS Producer HLS, Samsung TV Direct, iOS combined MP4, VisionOS SABR.

- **VisionOS Direct** gives separate audio and video tracks. Auto takes the best quality up to the limit.
- **VisionOS HLS** — [VisionManifest](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/VisionManifest.kt) reads the VisionOS player response directly, because the library can select segmented live formats as plain files. It validates playability, the video ID and the HTTPS manifest host, and requests the manifest afresh during recovery so cached metadata cannot return a stale link.
- **Samsung TV Direct** is slow to resolve, so it stays late.
- **iOS combined MP4** accepts only an HTTPS Googlevideo MP4 with itag 18: both tracks, typically 360p, no other resolutions.
- **VisionOS SABR** is experimental and always last, even when history reorders the rest. [Sabr](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/Sabr.kt) validates the video and both track bootstraps. InnerTubeX runs separate audio and video sessions on one clock. YouTube can demand session verification after a good start. Then automatic recovery stops and the screen explains why. [SegmentInput](../core/src/main/kotlin/io/github/artogai/graypipe/core/SegmentInput.kt) passes fragments through a rendezvous channel. [SegmentMedia](../app/src/main/kotlin/io/github/artogai/graypipe/SegmentMedia.kt) feeds Media3 Matroska or fragmented MP4. Seeking outside the buffer starts a new session at the target time, because byte offsets cannot resume one.

For active broadcasts, reject direct URLs marked `live=1` or `source=yt_live_broadcast`. HLS starts at its default live position. The LIVE label compares the delay to the target live offset, with five seconds of tolerance. A behind-window error gets one automatic rejoin per player. Archived broadcasts play as ordinary videos. Skip VOD metadata and preview requests for live.

## Failure and recovery

### Before playback

The resolver tries distinct profiles in order.

- Advance to the next profile on: unsupported profile, profile mismatch, no stream, and "unavailable". InnerTubeX reports client-specific blocks such as "not available on this app" as unavailable too, so stopping there would lose the fallback down to SABR. Stopping early on unavailable was tried and reverted.
- Stop on: restrictions, rate limits, unknown failures and **UPCOMING**. YouTube reports a scheduled or ended stream as `LIVE_STREAM_OFFLINE` on every client, so trying the rest only wastes requests. The adapter maps it from InnerTubeX diagnostics (`playability:LIVE_STREAM_OFFLINE`) and from the VisionOS response.
- A network failure is retried once after one second on the same profile. If the device is still online, a second failure counts as profile-specific and resolution moves on. Losing the connection stops resolution and leaves the wait to the controller.
- Cancellation discards late results.

Budgets: the first resolve has 35 seconds once connectivity is available. Refreshing the same profile after an access or missing-media error has eight seconds, including metadata invalidation; on timeout while online, try the next profile. Other recovery lookups have 15 seconds. These are separate from Media3 buffering and the offline wait.

### During playback

[PlaybackNetwork](../app/src/main/kotlin/io/github/artogai/graypipe/PlaybackNetwork.kt) maps Media3 errors to [recovery decisions](../core/src/main/kotlin/io/github/artogai/graypipe/core/Recovery.kt). The controller keeps one retry budget per video across player replacements. It saves the position, play intent, speed, mute, quality preference and manual audio choice. A new video or **Retry** resets the budget.

| Signal | Action |
| --- | --- |
| Offline | Wait up to 60 seconds for a default internet network. Allow 1.2 seconds for a handover and drop stale idle API sockets. Closing the video cancels the wait. |
| Connection error or HTTP 5xx | Retry after one and two seconds with up to 250 ms jitter. Reset after two minutes without a retry. Exhaustion stops on connection errors and advances on server errors. |
| HTTP 403 or 410 on Direct | Move to the next profile at once, at the same position. Refresh first only when the link expired, a dub plays, or Direct is the last profile. |
| HTTP 404, 403 or 410 on other profiles, expired link or stuck HLS playlist | Refresh once per profile, then move on. Refresh signed alternate audio links on access failures. A repeated failure with alternate audio tries the original audio first. |
| Decoder or format error | Drop alternate audio if active, then try another source. |
| No progress for 15 seconds while playback is expected | Refresh HLS or SABR once or move to the next profile. Pause and audio suppression reset the timer. |
| SABR session verification | Stop and explain. |
| HTTP 429 | Stop and pause API requests until Retry-After. |
| Other errors | Stop and offer Retry, unless alternate audio or an expired source can be replaced. |

One access failure moves that profile to the end for ten minutes: at once for Direct, after its refresh for other profiles. The order is fixed during one video. History lives in memory. One missing video, outage or decoder error cannot demote a profile.

The watch page keeps the last source while the player is replaced. Only the video area shows recovery. The service detaches the view before releasing Media3. Metadata waits 250 ms after the first frame, or after audio starts when the app is hidden, so an immediate access failure does not start extra lookups.

Evidence: in a day of phone logs (December 2026), 15 of 75 videos got Direct 403, mostly on the audio stream at the start or at the second megabyte, some later in long videos. A refreshed Direct link failed again in 14 of 16 cases, and VisionOS HLS played every one. So Direct no longer refreshes on 403, and one failure demotes it. HLS starts about 2 s slower, which costs less than two restarts per video.

## Background playback

While no activity is visible, the service disables the video track, so only audio downloads and decodes, as NewPipe and Grayjay do. Media3 keeps the audio stream and resumes video from the current position on return.

**Pitfall:** a video opened while the app is hidden never renders a first frame. Do not wait for one to load what the lock screen needs, such as the next video.

**Pitfall:** a player keeps the phone awake only while it plays. Between two videos the service holds a wake lock itself, for at most a minute, until the next player exists or loading failed. A wait for a further page of the playlist, after its earlier request failed, is not covered. Media3 keeps the service in the foreground for ten minutes after a video ends.

**Pitfall:** HLS and SABR keep video. HLS downloads video even with the track disabled (ExoPlayer issue 9282, noted by NewPipe), and re-enabling it restarted the variant and briefly paused audio. SABR would start a new session.

The player keeps 20 seconds behind the playhead, so short backward seeks stay local. Locking the screen or leaving the activity keeps the same player. Closing the video or removing the task releases playback and stops the service.

Saved state for activity recreation: video ID, position, play intent, speed, height preference, audio track ID, and the current and refreshed profiles.

## Quality

Auto prefers qualities up to the setting (1080p by default). The menu also lists individual ones when known.

[Names](../core/src/main/kotlin/io/github/artogai/graypipe/core/Quality.kt) follow YouTube: 1920×1078, 1920×804 and 1080×1920 are all 1080p. Requests and the saved choice keep the exact height.

- Direct quality changes resolve a replacement in the background while the current video plays. Keep the last frame, position, speed and play intent during buffering.
- **Pitfall:** stop the previous decoder before swapping media sources on the same player, or stale frames show after a resolution change.
- HLS quality changes use Media3 track constraints, without a new extraction.
- **Pitfall:** Media3 leaves out HLS renditions larger than the screen, and this limit outranks the quality asked for. The menu marked 1440p while a Short went on in 1080p. [withQuality](../app/src/main/kotlin/io/github/artogai/graypipe/MediaPlayer.kt) lifts the limit, so HLS follows the menu and the Auto setting like Direct.
- **Pitfall:** InnerTubeX limits the frame height, not the named quality. Its first answer to Auto is about 480p for a vertical video, and 2560×1072, named 1440p, for a widescreen one under a limit of 1080p. When another height suits the limit better, the controller extracts once more. If that fails, or takes over five seconds or half of the time left for the load, the first stream plays.
- Shorts from the Shorts tab, playlists and `/shorts/` links are known to be vertical, so the first request already asks for the long side, 1920 for 1080p. Reloads of any vertical video do the same. If a video of such a link turns out to be horizontal or square and exceeds the limit, the second extraction brings it back.
- On HLS the player limits both sides of the frame, or only the width once the tracks show a vertical video.

## Audio tracks

- By default every new video starts with the original audio. Direct relies on InnerTubeX's preference for the original-content tag. For HLS, prefer an original label, then a non-dubbed main or default rendition, then manifest order ([AudioPreference](../core/src/main/kotlin/io/github/artogai/graypipe/core/AudioPreference.kt)). A stream with no distinguishing metadata cannot be verified as original.
- With **Audio language** set to the device language, the controller runs the details lookup before playback and picks a dub in that language, unless the original already is in it ([localDub](../core/src/main/kotlin/io/github/artogai/graypipe/core/AudioTracks.kt)). The original is the track InnerTubeX would choose. This costs about 0.3–0.5 s at start, with no extra request: the menus reuse the lookup. Live broadcasts skip it. The lookup waits at most 5 s; when it is slow or fails, the original plays and the next load asks again. Android reports Hebrew, Indonesian and Yiddish as `iw`, `in` and `ji`; they are matched to the `he`, `id` and `yi` tracks.
- A manual choice belongs to the current video, wins over the setting and survives quality changes, recovery and activity recreation.
- Selecting an alternate replaces the original audio and filters out embedded HLS audio if needed. A failure with alternate audio first retries the standard source, except on HTTP 429. Signed URLs stay in memory only.

## Details after the first frame

Startup makes no extra requests, except for a playlist: the next page when fewer than three loaded videos are left, or the pages that contain the video of a link. After the first rendered frame, or once audio plays while the app is hidden:

- One YouTube `next` request supplies [WatchInfo](../core/src/main/kotlin/io/github/artogai/graypipe/core/Chapter.kt): chapters, channel, statistics, description and the first page of related videos. The description comes from the player response instead, see below. Read only the secondary watch column. Ignore ads, duplicates and the current video. Author chapters win over automatic ones.
- [PlayerDetailsCache](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/PlayerDetails.kt) shares one VisionOS player lookup between the audio menu, the subtitle menu and the preview, including concurrent callers. InnerTubeX returns only selected streams at startup, so this lookup is separate. An entry lives up to 30 minutes or until audio URLs expire. A failure is reused for five seconds only. A failed caption download invalidates the entry. VisionOS HLS fills the cache from its own player response.
- [Description](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/Description.kt) shows the text as the author wrote it. The watch page comes in the chosen or device language and brings a machine translation. In English it even turned the time 04:00 into "4:00 AM" without its link. The last player response has the original, so this costs no request; without one the text of the page stays. The original has no markup, so times within the video, `http(s)` addresses and mentions are found in the text. A mention becomes a link only if the page marked it, because other names often belong to other sites. Addresses without `https://` stay plain text, and so do addresses with a user name: `https://bank.example`, blank characters and `@other.example` would look like the first site and open the second. The last few responses are kept, because a refused video or a broadcast leaves the cached details of the video before it, which then gets no new response.
- [ScrubPreview](../app/src/main/kotlin/io/github/artogai/graypipe/ScrubPreview.kt) preloads only the small overview sheet. During a drag it draws the overview and loads a detailed sheet once the target is stable for 85 ms, caching up to 6 MiB per player. Sheets download through their own image client outside the API lock, with a 3.5-second timeout and a 1 MB limit. The storyboard lookup itself counts against the API budget.
- [SubtitleControls](../app/src/main/kotlin/io/github/artogai/graypipe/SubtitleControls.kt) downloads JSON3 text only for the selected language. A separate SubtitleView follows the position across seeks and speed changes and wakes at the next cue boundary. Caption failures leave playback intact.

## Comments internals

- [parseWatchInfo](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/SearchParser.kt) reads the [CommentsEntry](../core/src/main/kotlin/io/github/artogai/graypipe/core/Comments.kt) from the `next` response the watch page already loads: the first cursor from the watch column item with `targetId` `comments-section` and the `messageRenderer` text when comments are off. Opening the tab therefore costs one request per page, not two.
- The watch page is one scrolling list whose last item, the tabs with a pager, is as tall as the page. A nested scroll connection ([WatchScroll](../app/src/main/kotlin/io/github/artogai/graypipe/WatchScreen.kt)) moves the title away before the list in the pager scrolls. Only the tab the pager settled on loads more comments.
- **Pitfall:** after fullscreen the system bars slide in, so the page is taller for a moment. A list at its end fills that space and then ends below the edge. `KeepEnd` keeps it at its end. Insets that ignore bar visibility did not help: the first frames still use those of the landscape screen.
- **Pitfall:** a lazy list keeps its place by the key of its first visible row. A loading row that shares its key with the row at the end of the loaded list opens the list at its end.
- Pages are `next` continuations sent through the search session ([YouTubeSearch](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/YouTubeSearch.kt)): own timeouts, the region's language for times, shared Retry-After, no use of the extraction budget.
- [parseComments](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/SearchParser.kt) reads `commentThreadRenderer` and bare `commentViewModel` items. **Pitfall:** the view model holds only keys; text, author, time and counts live in `frameworkUpdates.entityBatchUpdate.mutations` (`commentEntityPayload`, and `engagementToolbarStateEntityPayload` for the heart). A comment whose entity is missing fails the page as a format change. The old `commentRenderer` format is not read.
- The next page cursor is in the last `continuationItemRenderer`: under `continuationEndpoint`, or under `button` for "Show more replies". Reply cursors come from `commentRepliesRenderer`, with its "N replies" label.
- Link ranges come from `commandRuns` (`startIndex`, `length`) as UTF-16 offsets, like Kotlin strings. The avatar URL asks for 8 px; the parser requests 88 px.
- [CommentThread](../core/src/main/kotlin/io/github/artogai/graypipe/core/Comments.kt) accumulates pages and stops on a repeated cursor. A page that adds no new comment (only repeats, or empty) is followed at once, up to four pages per request: the screen asks again only when the list changes. [Comments](../app/src/main/kotlin/io/github/artogai/graypipe/Comments.kt) keeps the comments of the current video in memory and has its own list in the pager of the watch page. A page request outlives scrolling, like search pages.

## Player UI internals

- [WatchScreen](../app/src/main/kotlin/io/github/artogai/graypipe/WatchScreen.kt) keeps one PlayerView mounted per ExoPlayer across portrait, fullscreen and minimized layouts. Only selecting another video should start a new extraction during navigation. Expanding restores the watch page scroll.
- [PlayerMotion](../app/src/main/kotlin/io/github/artogai/graypipe/PlayerMotion.kt) measures portrait drags in the stationary parent. A finger that landed on the seek bar stays with it, even when it drifts down. The whole page slides down as one sheet without scaling the video, until its top edge becomes an opaque mini bar with the row thumbnail. No dimmed video in the bar, by choice. Release speed decides first (200 dp/s), then distance (72 dp, or a quarter of the travel if smaller); otherwise the page springs back. Velocity uses every batched touch sample (`addPointerInputChange`), otherwise quick flicks read as slow. A drag goes to the video only when it is clearly horizontal, more than twice as wide as tall; a stricter check lost swipes that started slightly sideways. A stiff critically damped spring finishes in about 200 ms.
- The fullscreen button shows the state of the layout, not of its last tap. **Pitfall:** `setFullscreenButtonState` calls the click listener again, so [PlayerControls](../app/src/main/kotlin/io/github/artogai/graypipe/PlayerControls.kt) ignores a call that asks for the current state.
- Orientation: an OrientationEventListener releases the lock once the phone is held to match. The last reading is checked when the lock changes, because a still phone reports nothing new. When an earlier portrait request left the window landscape, Back minimizes.
- [PlayerControls](../app/src/main/kotlin/io/github/artogai/graypipe/PlayerControls.kt) uses a custom Media3 controller layout. Native progress updates drive the time bar without periodic recomposition. The footer uses two rows below 520 dp. The buffering indicator waits 400 ms.
- [PlayerGestures](../app/src/main/kotlin/io/github/artogai/graypipe/PlayerGestures.kt) handles taps and vertical swipes outside the controls. Brightness is restored when the player is released.
- [PlayerMenu](../app/src/main/kotlin/io/github/artogai/graypipe/PlayerMenu.kt) is a child of the player view. A request token stops a late subtitle or audio answer from reopening a dismissed menu. The menu handles Back before the activity and closes on resize.
- **Pitfall:** recomposing the whole activity on every playback state change can leave a paused surface black after rotation, so the activity observes only the current video. During rotation derive the fullscreen layout from current window constraints, because the orientation configuration can arrive a frame late.

## Logging

Playback lines go to the `GrayPipePlayback` tag and the diagnostics file: session and attempt counters, profile names, extraction and first-frame timings, prolonged buffering, error codes, positions, recovery decisions, decoders, input formats and dropped frames. Never log video IDs, titles, links or headers. See [development](development.md#logs).
