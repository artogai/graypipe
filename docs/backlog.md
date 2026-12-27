# Backlog

Planned work. **Features** are the larger steps, in priority order. **Small things** are improvements, investigations and unconfirmed ideas. Each card says why it matters and when it counts as done. Move a finished card into the relevant doc ([playback](playback.md), [discovery](discovery.md), [development](development.md)) and delete it here. Things that were decided against are listed in [architecture](architecture.md#settled-decisions), not here.

Status: **ready** — can start; **planned** — will be done, details open; **waiting** — needs data or a decision first; **idea** — not decided.

## Features

### CI and nightly checks

**Status:** planned

**Why:** YouTube changes without notice. A breakage should be found before it shows up on the phone.

**Scope:**
- JVM tests on every push.
- Live checks against YouTube every night on several videos: formats, media reads at startup and at later positions, search, channels, Atom. They keep the request budget and stop on HTTP 429.
- A failure report tells a runner network or IP restriction apart from a real extractor regression.
- A signed release build from CI with one button, published where the phone can get it.
- Fixes are made by hand or with an assistant in a regular session. Automation is a later card, [automatic fixes](#automatic-fixes).

**Open:** where the runner lives and how YouTube treats its IP; where releases are published and how the phone gets them.

**Done when:** a nightly failure is visible the next morning with enough detail to start a fix, and a release is one button away.

---

### Downloads

**Status:** planned

**Why:** watching or listening without a connection.

**Scope:** video or audio-only downloads of a single video. Storage location, format and resume are open.

---

### Playlists

**Status:** in progress. Channels have a Playlists tab, a playlist opens as a list, and next and previous follow it.

**Why:** public playlists are the main way to watch a series in order, and their links currently go to the browser.

**Scope:**
- Playlist links: claim `/playlist` and `list=` links.
- Autoplay to the next item only within an explicit playlist queue, as a setting; stop at the end of the queue.

**Done when:** a playlist opens from each entry point, plays items in order and survives minimize and rotation; offline catalog and UI tests cover it.

---

### Cast

**Status:** planned

**Why:** play a video on a TV.

**Scope:** Chromecast. Open: whether a cast receiver accepts the stream URLs GrayPipe gets, and how recovery works when the TV plays the stream.

---

### Automatic fixes

**Status:** planned, after [CI and nightly checks](#ci-and-nightly-checks)

**Why:** fixing a YouTube breakage should take a click rather than an evening.

**Scope:**
- For a failed nightly check, or a problem reported from the phone with its diagnostics log, an agent starts automatically or on request (from CI or from an assistant).
- It reproduces the problem, adds a failing test with a sanitized fixture, fixes it, runs the checks and opens a PR with the results.
- Merging the PR builds a new release.
- Remote configuration only once recurring problems can be fixed by parameters alone.

**Open:** how a phone log reaches the agent.

**Done when:** a broken check at night leads to a reviewed PR and a release build without manual steps.

## Small things

### Feed in the viewer's language, Russian first

**Status:** planned

**Why:** the feed always asks for channel tabs in English, while a channel page opens in the language from Settings or the phone. YouTube translates titles into the request language, so with a Russian phone the feed can show an English title where the channel page shows a Russian one.

**Scope:**
- The feed requests channel tabs in the same language as the channel page, so both show the same title.
- Read ages ("3 days ago") in Russian. The feed dates videos missing from Atom by this text, and today only English is understood.
- Show Russian view counts too. The feed now keeps only text with the word "views" and shortens Atom counts in English.
- Languages we cannot read stay on English requests, as now.

**Done when:** with Russian selected, a video has one title in the feed and on its channel page, and videos missing from Atom still get a date, with offline fixtures for both languages.

---

### Auto quality for vertical videos

**Status:** waiting (InnerTubeX)

**Why:** vertical videos and Shorts play at about 480p in Auto, because the limit applies to frame height.

**Scope:** cap the short side instead of the height. Needs a short-side cap in InnerTubeX or an extra extraction. Label the quality menu by the short side as well.

**Done when:** a 1080×1920 video plays at 1080p in Auto with the default limit.

---

### Direct HTTP 403

**Status:** waiting (logs)

**Why:** Direct got 403 on 15 of 75 videos in one day of phone logs. Recovery moves to HLS at once and demotes Direct for ten minutes, but the cause is unknown. Likely a missing proof-of-origin token: failures often start at the second megabyte of audio.

**Scope:** compare Direct failure rates with the demotion in place. If Direct keeps failing, consider HLS first, or a PO token when InnerTubeX supports one.

**Done when:** the cause is identified or Direct is dropped from first place with evidence.

---

### Faster first screen

**Status:** waiting (measurement)

**Why:** cold start and the first scroll could feel quicker.

**Scope:** measure cold start and first feed frame on the phone first. Candidates: a baseline profile, less work before the first frame.

**Done when:** a measured improvement on the phone, with the numbers recorded here or in the commit.

---

### Traffic-aware feed refresh

**Status:** waiting (battery and traffic data)

**Why:** automatic refreshes ignore the network type. The Videos tab browse response is much larger than the Atom feed.

**Scope:**
- On a metered network or with Data Saver, automatic runs read Atom only. Videos tab reconciliation waits for an unmetered network or a manual pull, except for the initial sync of a new channel.
- The refresh notification shows checked/total and a Stop action backed by the existing cancellation.

**Done when:** a refresh on mobile data makes no browse requests except for new channels; tests cover the decision.

---

### Feed refresh while the app is closed

**Status:** idea

**Why:** the feed only updates when the app is opened.

**Scope:** a periodic job, weighed against battery and data use. Depends on traffic-aware refresh.

---

### Live broadcast extras

**Status:** idea

**Why:** live playback uses the default audio and has no captions, chapters or preview thumbnails.

**Scope:** decide which of these YouTube provides for live HLS and whether they are worth it.

---

### SABR as more than a last resort

**Status:** waiting (device data)

**Why:** SABR may survive when other profiles fail, but YouTube can require session verification after a good start.

**Scope:** check sustained playback and seeks on physical devices across several videos before moving it earlier in the order.

---

### Media requests over OkHttp

**Status:** idea

**Why:** sharing the OkHttp pool could reuse connections. No failure points to the current Media3 HTTP stack yet.

**Scope:** revisit only with evidence from phone logs.

---

### Kotlin-only core, for multiplatform later

**Status:** idea

**Why:** `:core` has no Android code, but it still uses a few Java classes. Without them it could become a Kotlin Multiplatform module, and the same rules could serve another platform.

**Scope:**
- Replace Java classes in `:core` with Kotlin ones. They are in three of its 20 files: `Diagnostics` (files, time, locks), `SegmentInput` and `SegmentTrack` (streams, I/O exceptions). The rest, including the playback rules, is free of them.
- Writing log files can move out of `:core` instead of being replaced.
- `:youtube` is a separate, larger step: OkHttp, `java.time`, and InnerTubeX itself.

**Open:** which platform it is for, and whether InnerTubeX runs there.

**Done when:** `:core` builds without `java.*` and its tests pass.

---

### Links in the video description

**Status:** ready

**Why:** the description is plain text. Links, channels and timestamps in it are not highlighted and cannot be tapped.

**Scope:**
- Highlight and open them as in comments: a timestamp seeks, a video plays, a channel opens its page, any other link opens the browser.
- YouTube marks these places in the description it already returns, probably in the same form as in comments. Confirm this on a real response first. No extra request.
- Keep the text selectable.

**Done when:** each kind of link works in an expanded description; offline tests cover the parsing.

---

### Autoplay of recommendations

**Status:** idea

Not decided. Today a video stops at the end.

---

### Airing premieres marked as upcoming

**Status:** to verify

**Why:** a guess from a review that offline fixtures cannot settle.
- A premiere that is airing may carry a `DEFAULT` badge style with a word such as "PREMIERE". The lockup parser would then mark it upcoming and hide it by default in search and recommendations, and keep it out of the feed until it ends.

**Scope:** capture a lockup of a scheduled and an airing premiere with `:youtube:diagnose`, then add fixtures.

**Done when:** the case has a fixture and a test, fixed or ruled out.

---

### Finding playlists

**Status:** idea

**Why:** playlists can only be found through their channel. Searching for them is rarely needed, so this waits.

**Scope:** undecided between two forms, or neither:
- a Playlists filter in search next to All, Videos and Channels, with the ranking of All unchanged;
- a search field in the Playlists tab of a channel, for channels with many playlists.
