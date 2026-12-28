# Search, channels and subscriptions

How GrayPipe finds videos: search, links, channel pages and the local subscription feed. See [architecture](architecture.md) for the module map and the settled decisions.

## Behavior

- **Search YouTube** on the home screen searches videos and channels. Suggestions appear from the first nonblank character. Tapping one searches at once, its arrow puts it in the field for editing. Filters: **All**, **Videos**, **Channels**. YouTube receives the text as you type. No local search history is stored.
- A pasted YouTube video link offers **Play video**, a playlist link **Open playlist**, a channel link **Open channel**. Sharing a link to GrayPipe opens it. Text around the link is fine; the first recognized link wins. GrayPipe claims youtube.com `/watch`, `/playlist`, `/shorts/`, `/live/`, `/embed/`, `/@name`, `/channel/`, `/c/`, `/user/` and any youtu.be link.
- A channel link opens the channel page, whatever tab it names. `/channel/` holds the ID. For the other forms one small `resolve_url` request finds it, only when the link is opened. If that fails or there is no such channel, the link opens in the browser. The channel page then brings the name and avatar; **Subscribe** waits for them.
- A playlist link opens the list, a link to a video within a playlist starts the video, which then [follows the playlist](playback.md). Mixes (`RD…`), Watch later and liked videos cannot open without sign-in: their video plays alone, and a link without a video is refused with a message, in front of the player. Recents sends the link that started the app again; it is ignored.
- Back returns to the previous list and its scroll position while the player is minimized. Closing search drops the results.
- A channel page shows **Videos**, **Live**, **Shorts** and **Playlists** when YouTube offers them, in that order. Tap or swipe between tabs. Each tab loads when first opened and keeps its place while the channel is open. Shorts play in the regular player.
- **Playlists** lists the channel's playlists and courses with their number of videos. Tapping one opens its videos in playlist order. A video opens in the regular player, and Back returns to the playlist, at the current video, then to the channel. A channel opened from the playlist covers it, and Back returns to it. The player then [follows the playlist](playback.md).
- **Subscribe** on the channel page. **Subscribed** asks before removing. On the home screen, **Subscriptions** opens a filterable list of channels; swipe one left to unsubscribe with confirmation. The list opens at full height: a half-open sheet does not move up for the keyboard, which then covers the filter.
- The home feed lists uploads from subscribed channels, newest first. **New videos** jumps to recent uploads after scrolling down. Pull down to check all eligible channels while the list stays usable.
- Settings imports a NewPipe subscriptions JSON or a YouTube Takeout subscriptions CSV and exports a NewPipe-style JSON.

### Upcoming streams

Scheduled streams and premieres are hidden everywhere by default. With **Show upcoming streams** on, search, channel tabs and recommendations list them with an **Upcoming** label. The subscription feed never shows them.

### Videos for members

Videos that only paying members of a channel can play are hidden everywhere by default, as in Grayjay. With **Show members-only videos** on, search, channel tabs, playlists and recommendations list them with a **Members only** label. The subscription feed never shows them, and next skips them in either case. A playlist ends with the number of videos hidden this way, because the count from YouTube includes them. Early access for members has the same mark. When such a video opens to everyone, it arrives in the feed as a new one.

### Search region

**Language** and **Country** in Settings affect search, suggestions, channel pages and comments. The language also applies to the views, date and recommendations of the open video, and to the subscription feed when it is Russian. The title and description of the open video stay as the author wrote them. **Device** (default) reads the phone locale on every request, so a later change of the phone language applies without visiting Settings. The choices are the values the YouTube picker accepts (the same lists as NewPipeExtractor).

## Search and channel pages

- [SearchProvider](../core/src/main/kotlin/io/github/artogai/graypipe/core/Search.kt) exposes suggestions and paged results. Each query or channel tab has its own cursor, duplicate suppression and scroll state. A failed page keeps earlier items and the cursor. A repeated cursor stops pagination.
- Suggestions start 120 ms after the last edit (NewPipe's delay). Editing cancels pending work and late answers are ignored. Recognized URLs skip suggestions.
- [YouTubeSearch](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/YouTubeSearch.kt) sends WEB search and browse requests without sign-in through its own InnerTubeX session. `hl` and `gl` come from [SearchRegion](../core/src/main/kotlin/io/github/artogai/graypipe/core/Search.kt); an unset field falls back to the device locale, then to `en`/`US`. Suggestions use YouTube autocomplete. Search has its own timeouts and shares Retry-After deadlines with playback, but not the extraction budget.
- A result page request survives scrolling, tab changes and leaving composition, so an answer already on its way is never requested twice.
- [SearchParser](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/SearchParser.kt) keeps YouTube's top-level order. It accepts videos, broadcasts and channels and skips shelves, including Shorts sections. **All** uses the standard search parameter, like unfiltered NewPipe and Grayjay. **Videos** and **Channels** send explicit filters.
- The parser marks scheduled broadcasts and premieres as `upcoming` (with no duration) instead of dropping them. Lists filter them by the setting. Related videos follow the same rule.
- Videos for members carry a badge with the style `BADGE_MEMBERS_ONLY` (`BADGE_STYLE_TYPE_MEMBERS_ONLY` in `videoRenderer`), in every language. The parser marks them as `members`, and lists filter them in the same way.
- **Pitfall:** the time badge on a thumbnail is not always a time. While a premiere airs, YouTube writes "PREMIERE" there. Only text that looks like a time becomes the duration; otherwise the badge stays empty, as in NewPipe. A feed row keeps its stored duration until the Videos tab supplies a real one.
- Channel tabs: the first browse response tells which tabs exist. The first request opens Videos, or the first available tab for stream-only channels. Other tabs load when settled in the pager and keep separate continuations. Subscriptions are seeded only from the Videos grid.
- **Pitfall:** the tabs of a slow channel can arrive during a swipe. The pager then scrolls before the page recomposes, so page content must read the current tab list, as the page count does. A captured list crashed with an index out of range.
- Playlists: the Playlists tab holds `lockupViewModel` cards in one grid, or in shelves when the channel groups them. A playlist opens with a browse request for `VL` plus its ID. YouTube returns up to 100 videos at a time, about 1.3 MB before compression, so further pages load only on scrolling. The rows are the same lockups as elsewhere; a playlist of Shorts uses the Shorts cards. A playlist opened by a link takes its title from the first page.
- The open playlist page is also the player's [PlayQueue](../core/src/main/kotlin/io/github/artogai/graypipe/core/PlayQueue.kt), so both share the loaded videos and never request a page twice. Opening the playlist that plays shows the same list again. **Pitfall:** the queue lives in the service, so it must not hold a scroll state, which would keep the closed activity in memory. The controller asks for the next page when fewer than three videos are left.
- **Pitfall:** YouTube answers a request for a missing tab with Home, which can also show playlists. Read the rows only from the tab that was asked for.
- **Pitfall:** a short playlist carries a continuation beside its list. It leads to an empty response. Only the one inside the list means more videos.
- Search thumbnails load through Coil with disk caching off.

**Pitfall:** relevance depends on the locale. The Grayjay plugin fixes English and US, which explains some ranking differences. Keep the device locale by default and YouTube's order.

## Subscription refresh

[SubscriptionRefresh](../core/src/main/kotlin/io/github/artogai/graypipe/core/Subscriptions.kt) owns scheduling behind SubscriptionStore and ChannelSource. One app-scoped coordinator runs when the app comes to the foreground without active playback, and on direct return from the player to the feed.

- Automatic runs check at most 100 due channels. A pull checks every eligible channel. Following or importing checks only the new channels, without the cap. Gestures during a run are ignored; an existing pass may finish while a video plays.
- Order: new channels and checks overdue by a day first, then shorter intervals.
- Up to three workers check the channels. One channel can take several requests. Only tab calls are held back, see [below](#atom-feeds-and-channel-tabs).
- Six consecutive failures stop scheduling for a minute. Single errors keep the cached feed without a toast and back off per channel, even for manual checks.
- On HTTP 429: stop scheduling, let in-flight responses finish and save them, including confirmed Atom data when browse is blocked. Rate limits do not count as channel failures.

| Automatic interval | Earliest manual check after last success |
|---|---|
| 15 minutes | 5 minutes |
| 30 minutes | 10 minutes |
| 1 hour | 15 minutes |
| 4 hours | 30 minutes |
| 12 or 24 hours | 1 hour |

[FeedJob](../app/src/main/kotlin/io/github/artogai/graypipe/FeedJob.kt) is an Android job that runs during active checks, so a refresh can finish while the app is minimized. It ends when the coordinator is idle and shows no notification. Android limits its time. If it stops the job of a hidden app, the run is cancelled and saved channels stay. If it stops the job of a visible app, the run goes on and gets a new job when the app is hidden. The job never starts a refresh: there is no periodic work, and the next foreground start checks what is outstanding.

## Atom feeds and channel tabs

[YouTubeFeed](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/YouTubeFeed.kt) reads each channel's Atom feed first (eight-second timeout). Atom is a small static file with exact timestamps. It only signals a change; the channel tabs decide what enters the feed.

1. Every Atom entry is already confirmed: nothing else is requested. A saved video counts as confirmed once it has a duration, because only a tab gives one.
2. An entry is new: load the Videos tab. If the tab omits it, load the Live tab.
3. An entry found on a tab and not marked as upcoming enters the feed. From the Live tab the feed takes the title, the duration and the live state. Time and views stay from Atom, because the tab has a rounded age and a "Streamed" prefix. Later Atom reads update views but never the title. Atom has exact views and the tabs rounded ones, so the feed shows all of them rounded down, as YouTube does ([shortViews](../core/src/main/kotlin/io/github/artogai/graypipe/core/Subscriptions.kt)).
4. An entry that is upcoming, for members or on neither tab stays out, and an unconfirmed copy saved earlier is removed. Version 0.1.0 saved videos for members as confirmed. They stay until the Videos tab of the channel is loaded again.
5. Atom omits videos for members (11 of 11 recent ones on eight channels, December 2026). One that opens to everyone should therefore come as a new entry; this was not observed yet. Otherwise the reconciliation finds it.

- The Videos tab is also loaded on the initial sync, when Atom fails, and for reconciliation every six to eight days, spread by channel ID so an import does not browse all at once. Tab calls start 0.5–1 second apart across workers, with a pause of 6–12 seconds after every 50 of them. Atom is not held back: it is a small static file. A suitable open channel page can replace the initial Videos tab request.
- While an announcement waits, each check of its channel loads both tabs. There is no cache for this: the check interval already limits it. The `liveTab=` count in the [pass log](development.md#logs) shows the cost.
- When a tab fails, confirmed videos are saved, unconfirmed entries wait and the channel is retried with the failure backoff.
- Atom lists explicit Shorts links, which are skipped. Entries past the feed retention are ignored.
- **Pitfall:** Atom lists scheduled streams, premieres and finished streams like any upload, with the same fields. Views do not identify an announcement: visitors of its waiting page count, so it can have one or two. The Videos tab omits streams, including finished ones.
- **Pitfall:** on many days Atom answers 503 for most channels from about 03:00 to 08:00 UTC (seen December 2026). It is not a rate limit: some channels always work, others fail even on a single request, and no 429 came with it. Every such channel then loads its Videos tab, so a pass takes much longer.
- **Pitfall:** Atom feed headers now omit the `UC` prefix of the channel ID. Matching must tolerate it, or every feed is rejected and all channels fall back to the Videos tab with estimated dates.
- Browse-only dates are estimated from relative ages in English or Russian ([datedUploads](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/YouTubeFeed.kt)). Tabs are requested in Russian when the chosen or device language is Russian, otherwise in English. The feed writes view counts and ages in the same language, with [AgeText](../app/src/main/kotlin/io/github/artogai/graypipe/Home.kt) in place of DateUtils, which knows only the language of the phone. After a language change, saved titles follow when the tab of their channel is loaded next.
- The feed is a rolling window of discovered uploads. It does not backfill old pages or reliably detect current broadcasts.

## Storage

[RoomSubscriptions](../storage/src/main/kotlin/io/github/artogai/graypipe/storage/Storage.kt) uses Room 3 with bundled SQLite (`databases/subscriptions.db`).

- Tables: channels, subscription generations with refresh state, and indexed videos. A transaction checks the generation before merging videos and advancing refresh state, so a result from before an unsubscribe cannot land.
- Removing a channel cascades to its subscription and videos. A collaboration listed by several subscribed channels keeps a row per channel; the feed shows it once and prefers an exact Atom time.
- Retention is 180 days. The first available thumbnail URL stays stable across Atom and browse updates to avoid image reloads.
- Keep the versioned Room schema and write migrations for changes. Version 1 was rewritten once while only one phone had data; do not do that again once others use the app.
- [Home](../app/src/main/kotlin/io/github/artogai/graypipe/Home.kt) observes the database, keeps stable keys during refresh, formats rows on a background dispatcher and stops collecting while hidden. Views and age wrap to a second line where a language needs it; the title gives up a line, so rows keep their height.
- Feed thumbnails use a 150 MiB Coil disk cache, separate from memory-only search images. Android's **Clear cache** empties it. Avatars are private WebP files, refreshed weekly and removed on unsubscribe. An avatar URL refused with an HTTP error is not retried for a day.
- Settings are SharedPreferences (`shared_prefs/settings.xml`). Unknown stored values are ignored on read and fall back to defaults. An unset search language or country means Device.
- Android backup is disabled. Exported files are the user's backup.

## Import and export

[SubscriptionFiles](../youtube/src/main/kotlin/io/github/artogai/graypipe/youtube/SubscriptionFiles.kt) parses NewPipe JSON and Takeout CSV and writes JSON. The Android document picker chooses the files. Imports use validated channel IDs, skip duplicates and never overwrite existing subscriptions. A first import of a few hundred channels takes minutes and may miss older items.
