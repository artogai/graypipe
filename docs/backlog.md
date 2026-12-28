# Backlog

Planned work. **Features** are the larger steps, in priority order. **Small things** are improvements, investigations and unconfirmed ideas. Each card says why it matters and when it counts as done. Move a finished card into the relevant doc ([playback](playback.md), [discovery](discovery.md), [development](development.md)) and delete it here. Things that were decided against are listed in [architecture](architecture.md#settled-decisions), not here.

Status: **ready** — can start; **planned** — will be done, details open; **waiting** — needs data or a decision first; **idea** — not decided.

## Features

### Cast

**Status:** planned

**Why:** play a video on a TV.

**Scope:** Chromecast. Open: whether a cast receiver accepts the stream URLs GrayPipe gets, and how recovery works when the TV plays the stream.

---

### Nightly checks

**Status:** waiting (a place to run them)

**Why:** YouTube changes without notice. A breakage should be found before it shows up on the phone.

**Scope:**
- Live checks against YouTube every night on several videos: formats, media reads at startup and at later positions, search, channels, Atom. They keep the request budget and stop on HTTP 429.
- A signed release build from CI with one button, published where the phone can get it.
- Fixes are made by hand or with an assistant in a regular session. Automation is a later card, [automatic fixes](#automatic-fixes).

**Open:** where the checks run. YouTube refuses video to GitHub's machines (see [CI](development.md#ci)), and the user's computer is not always on. Checking only search there is not worth it. Also open: whether the signing key may live in CI.

**Done when:** a nightly failure is visible the next morning with enough detail to start a fix, and a release is one button away.

---

### Automatic fixes

**Status:** planned, after [nightly checks](#nightly-checks)

**Why:** fixing a YouTube breakage should take a click rather than an evening.

**Scope:**
- For a failed nightly check, or a problem reported from the phone with its diagnostics log, an agent starts automatically or on request (from CI or from an assistant).
- It reproduces the problem, adds a failing test with a sanitized fixture, fixes it, runs the checks and opens a PR with the results.
- Merging the PR builds a new release.
- Remote configuration only once recurring problems can be fixed by parameters alone.

**Open:** how a phone log reaches the agent.

**Done when:** a broken check at night leads to a reviewed PR and a release build without manual steps.

## Small things

### Direct HTTP 403

**Status:** waiting (logs)

**Why:** Direct got 403 on 15 of 75 videos in one day of phone logs. Recovery moves to HLS at once and demotes Direct for ten minutes, but the cause is unknown. Likely a missing proof-of-origin token: failures often start at the second megabyte of audio.

**Scope:** compare Direct failure rates with the demotion in place. If Direct keeps failing, consider HLS first, or a PO token when InnerTubeX supports one.

**Done when:** the cause is identified or Direct is dropped from first place with evidence.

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

### Shared core for a native iOS app

**Status:** idea, after Cast

**Why:** someone could build a native iOS app on the GrayPipe core: search, channels, comments, the feed, stream selection and recovery. The screens and the player would be their own. An iOS app from this project is not planned.

**Scope:** turn the modules into Kotlin Multiplatform ones with JVM and iOS targets. Android keeps using them as now.
1. `:core`: replace Java classes in 7 of its 22 files. Mostly `Diagnostics` (files, time, locks), streams, `Instant` and `Locale`. Writing log files can move out.
2. `:youtube`, the larger part (14 of 16 files): OkHttp, `java.time`, XML parsing. Then `:storage`, where Room already supports iOS. `:core` alone is of little use without `:youtube`.

InnerTubeX already supports iOS. Until then, avoid new Java classes in these modules where Kotlin has its own.

**Checks:** the JVM tests and one live run, because the code is shared, and one local compile for iOS. No iPhone is needed. Building the framework itself needs a Mac, which is up to whoever uses it.

**Done when:** the three modules compile for iOS, and Android works as before.

---

### Downloaded videos in the app

**Status:** idea

**Why:** find and play downloaded videos without leaving GrayPipe. [Downloads](downloads.md) leave this to other apps.

**Scope:** a screen that lists the files, plays them in our player and deletes them.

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

**Why:** playlists can only be opened from their channel or by a link. Searching for them is rarely needed, so this waits.

**Scope:** undecided between two forms, or neither:
- a Playlists filter in search next to All, Videos and Channels, with the ranking of All unchanged;
- a search field in the Playlists tab of a channel, for channels with many playlists.
