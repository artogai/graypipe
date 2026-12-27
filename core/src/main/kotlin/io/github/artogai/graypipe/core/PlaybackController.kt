package io.github.artogai.graypipe.core

import io.github.artogai.graypipe.core.Extraction.Failure
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update

/** The default network. Android watches the system, tests and the offline build substitute fakes. */
interface NetworkMonitor {
    fun online(): Boolean
    /** Identifies the current default network so a handover can discard idle sockets. */
    fun current(): Any?
    /** Wait for a usable default network for a bounded time. */
    suspend fun awaitConnection(): Boolean

    object AlwaysOnline : NetworkMonitor {
        override fun online() = true
        override fun current() = this
        override suspend fun awaitConnection() = true
    }
}

/** One media player instance for one source. Call from the controller's thread only. */
interface PlayerHandle {
    val positionMs: Long
    val playWhenReady: Boolean
    val muted: Boolean
    val live: Boolean
    val durationMs: Long
    /** Play intent without suppression while ready or buffering. */
    val expectsProgress: Boolean
    val buffering: Boolean
    val bufferedMs: Long
    fun constrain(height: Int?, autoHeight: Int)
    /** Replace the media on this player at its current position. */
    fun switchTo(source: Extraction.Source, audio: AudioTrack?)
    /** Jump to the start, or to the live edge of a broadcast. */
    fun restart()
    fun release()
}

data class PlayerStart(
    val positionMs: Long, val playWhenReady: Boolean, val speed: Float, val muted: Boolean,
    val height: Int?, val autoHeight: Int,
)

interface PlayerEvents {
    fun firstFrame()
    fun failed(problem: PlaybackProblem, detail: String, httpStatus: Int? = null, retryAfter: String? = null)
    /** Play intent, playback state or suppression changed. */
    fun stateChanged()
    /** The video played to its end. */
    fun ended() = Unit
}

fun interface PlayerHost {
    fun create(source: Extraction.Source, audio: AudioTrack?, start: PlayerStart, events: PlayerEvents): PlayerHandle
}

/** [detail] is for the log. [reason] is YouTube's explanation for the viewer. */
data class PlaybackFailure(val kind: Kind, val detail: String? = null, val reason: String? = null) {
    enum class Kind { NETWORK, RATE_LIMITED, ATTESTATION, RESTRICTED, DECODER, UNAVAILABLE, UPCOMING }
    val retryable get() = kind != Kind.RATE_LIMITED

    companion object {
        fun of(failure: Failure, reason: String? = null) = when (failure) {
            Failure.NETWORK -> PlaybackFailure(Kind.NETWORK)
            Failure.RATE_LIMITED -> PlaybackFailure(Kind.RATE_LIMITED)
            Failure.RESTRICTED -> PlaybackFailure(Kind.RESTRICTED, reason = reason)
            Failure.UPCOMING -> PlaybackFailure(Kind.UPCOMING)
            else -> PlaybackFailure(Kind.UNAVAILABLE, failure.name, reason)
        }
    }
}

enum class PlaybackNotice { AUDIO_FALLBACK, SWITCH_FAILED }

data class PlaybackSettings(val profiles: List<ProfileId>, val lastResort: ProfileId? = null) {
    init { require(profiles.isNotEmpty()) }
}

/**
 * Viewer choices, read when they are needed. The defaults are those of the settings screen.
 * [audioLanguage] asks for a dub in that language when the original is in another one.
 * [autoplay] starts the next video of a playlist when one ends.
 */
data class PlaybackPreferences(val autoHeight: Int = 1080, val audioLanguage: String? = null, val autoplay: Boolean = true) {
    init { require(autoHeight > 0) }
}

data class PlaybackState(
    val video: VideoId? = null,
    val player: PlayerHandle? = null,
    /** The last source of the selected video, kept while a replacement resolves. */
    val page: Extraction.Source? = null,
    val failure: PlaybackFailure? = null,
    val waitingForNetwork: Boolean = false,
    val height: Int? = null,
    val chapters: List<Chapter> = emptyList(),
    val watchInfo: WatchInfo? = null,
    val infoLoaded: Boolean = false,
    /** What a list or the history already knew about the video. Shown until extraction finishes. */
    val row: SearchVideo? = null,
    /** The next one of the playlist, the video that previous left, or once they load the first recommendation not played yet. */
    val next: SearchVideo? = null,
    /** The one before it in the playlist, or the video played before this one. */
    val previous: SearchVideo? = null,
    /** Set while the video plays as a part of a playlist. */
    val place: QueuePlace? = null,
) {
    /** Next has something to play or, in a playlist, to load. */
    val hasNext get() = next != null || place?.more == true
}

/** A video on the way back, with the playlist it was played from. */
private class Watched(val video: SearchVideo, val queue: PlayQueue?)

/** Media3's default: later than this, previous starts the video over. */
private const val RESTART_AFTER_MS = 3_000

/** A video left this close to its end was watched and starts over. */
private const val FINISHED_MS = 10_000

/** How far to look for the video of a link in its playlist. A page has up to 100 videos. */
private const val LINK_PAGES = 5
/** Pages in a row without a video that can play. A playlist may hold hundreds of videos for members. */
private const val BARREN_PAGES = 5

/** Survives activity recreation. Holds no signed links. */
data class PlaybackSnapshot(
    val video: VideoId,
    val positionMs: Long,
    val play: Boolean,
    val height: Int?,
    val muted: Boolean,
    val speed: Float,
    val audioId: String?,
    val profiles: List<ProfileId>,
    val startAt: ProfileId?,
    val refreshed: ProfileId?,
)

/** Keep the selected text across player replacements for this video only. */
class CaptionState(val provider: CaptionProvider) {
    var tracks: List<CaptionTrack>? = null
    var selected: String? = null
    var cues = emptyList<Caption>()
}

val Extraction.Source.fixedHeight: Int?
    get() = when (this) {
        is Extraction.Direct -> height
        is Extraction.Segmented -> height
        else -> null
    }

/**
 * Owns extraction, recovery and metadata for the selected video. Android supplies players and
 * the network. Use from a single thread: the scope's dispatcher must not run work in parallel.
 */
class PlaybackController(
    private val catalog: VideoCatalog,
    private val players: PlayerHost,
    private val settings: PlaybackSettings,
    private val scope: CoroutineScope,
    private val network: NetworkMonitor = NetworkMonitor.AlwaysOnline,
    private val history: ProfileHistory = ProfileHistory(),
    private val elapsed: () -> Long,
    private val now: () -> Instant = { Clock.System.now() },
    private val notify: (PlaybackNotice) -> Unit = {},
    private val log: (LogLevel, String) -> Unit = { _, _ -> },
    private val preferences: () -> PlaybackPreferences = { PlaybackPreferences() },
) {
    private val published = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = published.asStateFlow()
    private val current get() = published.value

    /** The source the current player plays. */
    var source: Extraction.Source? = null
        private set
    var captions = CaptionState(catalog)
        private set
    var speed = 1f
    val audioId get() = selectedAudioId

    private var loading: Job? = null
    private var switching: Job? = null
    private var metadataJob: Job? = null
    private var rendered = false
    private var watchdog: Job? = null
    private var sessionNumber = 0
    private var attemptNumber = 0
    private var attemptStart = 0L
    private var muted = false
    private var selectedAudioId: String? = null
    // Set once the viewer or the language preference has chosen the audio for this video.
    private var audioDecided = false
    private var tracks = emptyList<AudioTrack>()
    private var position = 0L
    private var play = true
    // The video is known to be vertical, from its list, its link or its first stream.
    var upright = false
        private set
    private var startAt: ProfileId? = null
    private var refreshed: ProfileId? = null
    private var budget = RecoveryBudget()
    private var profiles = settings.profiles
    private var previousNetwork: Any? = null
    // Videos played before the current one, oldest first. Closing the player clears it.
    private var watched = emptyList<Watched>()
    // Videos that previous left, the nearest last. Choosing another video clears it, as in a browser.
    private var ahead = emptyList<SearchVideo>()
    /** Every video opened since the player opened, also those that failed. Next skips them. */
    private val opened = mutableSetOf<VideoId>()
    /** Where each of them was left. Next and previous return there. */
    private val places = mutableMapOf<VideoId, Long>()
    private var queueJob: Job? = null
    private var advance: Job? = null

    /** Joins the log lines of the current load. Screens that send requests for the video use it too. */
    val label get() = LogLabel("session=$sessionNumber attempt=$attemptNumber")
    private fun trace(event: String, level: LogLevel = LogLevel.INFO) = log(level, "${label.text} $event")

    private fun traceEnd(by: String) {
        if (current.video == null) return
        val player = current.player
        trace("end by=$by positionMs=${player?.positionMs ?: position} durationMs=${player?.durationMs ?: 0} " +
            "firstFrame=$rendered" + (current.failure?.let { " error=${it.kind}" } ?: ""))
    }

    private fun warn(notice: PlaybackNotice) {
        trace("shown=notice kind=$notice", LogLevel.WARN)
        notify(notice)
    }

    private fun publish(change: PlaybackState.() -> PlaybackState) = published.update(change)

    /**
     * Play [id], or close with null. [origin] says where from, or what closed the video, for the log.
     * Next and previous follow [queue] until something outside it is selected.
     */
    fun select(
        id: VideoId?, origin: String = "unknown", row: SearchVideo? = null, queue: PlayQueue? = null, short: Boolean = row?.short == true,
    ) {
        open(id, origin, row, if (id == null) emptyList() else watched + leaving(id), emptyList(), queue, short)
    }

    private fun rememberPlace() {
        val video = current.video ?: return
        val player = current.player
        val place = player?.positionMs ?: position
        val finished = player != null && player.durationMs > 0 && place >= player.durationMs - FINISHED_MS
        if (player?.live == true || finished) places -= video else places[video] = place
    }

    /** The current video for the way back or forward. Empty when it failed to open or [id] is the same video. */
    private fun leaving(id: VideoId): List<Watched> {
        val state = current
        val video = state.video?.takeIf { it != id } ?: return emptyList()
        val page = state.page
        if (page == null && state.failure != null) return emptyList()
        return listOfNotNull(state.row ?: page?.let {
            SearchVideo(video, it.title.orEmpty(), null, it.author, state.watchInfo?.channel, null, live = false, detail = null, short = upright)
        }).map { Watched(it, state.place?.queue) }
    }

    /** Move on in the playlist, return to the video that [previous] left, or play a recommendation. Does nothing until one is known. */
    fun next() = moveOn("next")

    private fun moveOn(origin: String) {
        val queue = current.place?.queue
        val next = current.next
        if (next == null) {
            if (queue == null || !current.hasNext || origin == "autoplay" && advance?.isActive == true) return
            // The next page of the playlist is on its way or failed before. Load it and go on.
            // A tap replaces a waiting autoplay, which gives up when the viewer watches the end again.
            advance?.cancel()
            advance = scope.launch {
                for (page in 1..BARREN_PAGES) {
                    val loaded = queue.pages.value
                    queue.request().join()
                    if (current.next != null || !current.hasNext || queue.pages.value === loaded) break
                }
                // The viewer may be watching the end again by now.
                val rewatched = origin == "autoplay" && current.player?.expectsProgress == true
                if (current.next != null && !rewatched) moveOn(origin)
            }
            return
        }
        if (queue != null) open(next.id, origin, next, watched, emptyList(), queue)
        else open(next.id, origin, next, watched + leaving(next.id), ahead.dropLast(1))
    }

    /** Start the video over, or within its first seconds open the one played before, as media players do. */
    fun previous() {
        val player = current.player
        val before = current.previous
        val early = if (player == null) current.failure != null || position <= RESTART_AFTER_MS
            else player.live || player.positionMs <= RESTART_AFTER_MS
        when {
            before != null && early -> {
                val queue = current.place?.queue
                if (queue != null) return open(before.id, "previous", before, watched, emptyList(), queue)
                val back = watched.last().queue
                open(before.id, "previous", before, watched.dropLast(1),
                    if (back == null) ahead + leaving(before.id).map { it.video } else emptyList(), back)
            }
            player != null -> player.restart()
            // Reconnecting. The next player starts here.
            else -> position = 0L
        }
    }

    private fun open(
        id: VideoId?, origin: String, row: SearchVideo?, before: List<Watched>, after: List<SearchVideo>, queue: PlayQueue? = null,
        short: Boolean = row?.short == true,
    ) {
        traceEnd(if (id == null || origin in listOf("next", "previous", "autoplay")) origin else "anotherVideo")
        rememberPlace()
        release()
        if (id != null) sessionNumber++
        attemptNumber = 0
        if (id != null) trace("open from=$origin")
        captions = CaptionState(catalog)
        watched = before
        ahead = after
        if (id != null) opened += id else {
            opened.clear()
            places.clear()
        }
        publish { PlaybackState(video = id, row = row, next = after.lastOrNull(), previous = before.lastOrNull()?.video) }
        queueJob?.cancel()
        advance?.cancel()
        if (queue != null) follow(queue)
        selectedAudioId = null
        audioDecided = false
        tracks = emptyList()
        // Nobody asked for sound or another speed when a playlist goes on by itself.
        if (origin != "autoplay") {
            speed = 1f
            muted = false
        }
        // An accidental tap on next must not lose the place. A video chosen in a list starts over.
        position = places[id].takeIf { origin == "next" || origin == "previous" } ?: 0L
        play = true
        upright = short
        startAt = null
        refreshed = null
        budget = RecoveryBudget()
        val last = settings.lastResort?.takeIf { it in settings.profiles }
        profiles = history.order(settings.profiles - listOfNotNull(last).toSet(), elapsed()) + listOfNotNull(last)
        if (id != null) load()
    }

    /**
     * Let next and previous follow [queue] from the current video, without restarting it. A link brings
     * a playlist that is not loaded yet. The video then plays alone until its place is found.
     */
    fun follow(queue: PlayQueue) {
        val id = current.video ?: return
        fun show(place: QueuePlace) = publish { copy(place = place, next = place.next, previous = place.previous) }
        queue.place(id)?.let(::show)
        queueJob?.cancel()
        queueJob = scope.launch {
            for (page in 1..LINK_PAGES) {
                val loaded = queue.pages.value
                if (queue.place(id) != null || loaded != null && loaded.next == null) break
                if (!network.online()) network.awaitConnection()
                queue.request().join()
                // The request failed, as for a private playlist.
                if (queue.pages.value === loaded) break
            }
            // A page without new videos changes nothing here, so it cannot start a chain of requests.
            var ahead = -1
            var barren = 0
            queue.pages.mapNotNull { queue.place(id) }.distinctUntilChanged().collect {
                show(it)
                barren = if (it.ahead > ahead) 0 else barren + 1
                ahead = it.ahead
                // Next goes on from here when the viewer asks for it.
                if (!it.short || barren >= BARREN_PAGES) return@collect
                // The page arrives from within its own request. Let that end, or it blocks the next one.
                yield()
                queue.request()
            }
        }
    }

    fun restore(snapshot: PlaybackSnapshot) {
        if (current.video != null) return
        sessionNumber++
        opened += snapshot.video
        publish { copy(video = snapshot.video, height = snapshot.height) }
        position = snapshot.positionMs
        muted = snapshot.muted
        speed = snapshot.speed
        selectedAudioId = snapshot.audioId
        audioDecided = true
        play = snapshot.play
        val saved = snapshot.profiles
        if (saved.size == profiles.size && saved.toSet() == profiles.toSet()) profiles = saved
        startAt = snapshot.startAt?.takeIf { it in profiles }
        refreshed = snapshot.refreshed
        trace("open from=restore positionMs=$position")
        load()
    }

    fun snapshot(): PlaybackSnapshot? {
        val video = current.video ?: return null
        val player = current.player
        return PlaybackSnapshot(
            video,
            positionMs = if (player?.live == true) 0L else player?.positionMs ?: position,
            play = player?.playWhenReady ?: play,
            height = current.height,
            muted = player?.muted ?: muted,
            speed = speed,
            audioId = selectedAudioId,
            profiles = profiles,
            startAt = startAt,
            refreshed = refreshed,
        )
    }

    fun retry() {
        trace("retry by=user")
        startAt = null
        refreshed = null
        budget = RecoveryBudget()
        profiles = settings.profiles
        load()
    }

    /** Stop playback and cancel pending work, as when the service goes away. */
    fun close() {
        traceEnd("service")
        release()
    }

    private suspend fun connectionReady(): Boolean {
        if (network.online()) {
            val active = network.current()
            if (previousNetwork != null && previousNetwork != active) catalog.discardIdleConnections()
            previousNetwork = active
            return true
        }
        trace("network action=wait")
        publish { copy(waitingForNetwork = true) }
        return try {
            val ready = network.awaitConnection()
            trace("network connected=$ready")
            catalog.discardIdleConnections()
            previousNetwork = network.current()
            ready
        } finally {
            publish { copy(waitingForNetwork = false) }
        }
    }

    private fun resolver() = OrderedPlaybackResolver(catalog, profiles, retryNetwork = {
        trace("resolve action=retryNetwork")
        delay(1000)
        catalog.discardIdleConnections()
        connectionReady()
    }) { profile, failure, elapsedMs ->
        trace("resolve profile=${profile.value} outcome=${failure?.name ?: "OK"} elapsedMs=$elapsedMs")
    }

    private fun load(delayMs: Long = 0, refreshLinks: Boolean = false, retryProfile: ProfileId? = null) {
        val id = current.video ?: return
        release()
        publish { copy(failure = null) }
        attemptNumber++
        attemptStart = elapsed()
        trace("load profile=${startAt?.value ?: profiles.first().value} refresh=$refreshLinks")
        loading = scope.launch(label) {
            if (delayMs > 0) delay(delayMs)
            if (!connectionReady()) {
                trace("stage=network outcome=offline", LogLevel.WARN)
                fail(PlaybackFailure(PlaybackFailure.Kind.NETWORK))
                return@launch
            }
            val began = elapsed()
            val limit = when {
                retryProfile != null -> 8_000L
                current.page != null -> 15_000L
                else -> 35_000L
            }
            var stage = "invalidate"
            var interruption = "timeout"
            val result = try {
                withTimeoutOrNull(limit) {
                    if (refreshLinks) {
                        tracks = emptyList()
                        captions.tracks = null
                        catalog.invalidateDetails(id)
                    }
                    stage = "resolve"
                    trace("stage=resolve")
                    val resolved = resolver().resolve(id, current.height ?: requestedAuto(), startAt)
                        .let {
                            // Leave time for the audio lookup, and keep the first stream when the better one is slow.
                            if (current.height == null) fitAuto(it, (limit - (elapsed() - began)) / 2) else it
                        }
                    if (resolved is Extraction.Source) {
                        val live = resolved is Extraction.Hls && resolved.live
                        if (live) selectedAudioId = null
                        val language = preferences().audioLanguage
                        if (language != null && !audioDecided && !live) {
                            // Dubs are known only from the details lookup. Menus reuse its result later.
                            // A slow or failed lookup starts the original instead of costing the resolved source;
                            // the next load asks again.
                            stage = "audio"
                            val found = withTimeoutOrNull(5_000) { catalog.audioTracks(id) }
                            if (found != null) {
                                audioDecided = true
                                tracks = found
                                selectedAudioId = localDub(tracks, language)?.id
                            } else trace("stage=audio outcome=unavailable", LogLevel.WARN)
                        }
                        if (selectedAudioId != null && selectedAudio() == null) {
                            stage = "audio"
                            tracks = catalog.audioTracks(id).orEmpty()
                            if (selectedAudio() == null) {
                                selectedAudioId = null
                                warn(PlaybackNotice.AUDIO_FALLBACK)
                            }
                        }
                    }
                    resolved
                }
            } catch (e: CancellationException) {
                ensureActive()
                interruption = "interrupted"
                null
            }
            ensureActive()
            when (result) {
                null -> {
                    trace("stage=$stage outcome=$interruption elapsedMs=${elapsed() - attemptStart}", LogLevel.WARN)
                    val fallback = retryProfile?.let { profiles.dropWhile { it != retryProfile }.getOrNull(1) }
                    if (fallback != null && network.online()) {
                        trace("recover action=fallback profile=${fallback.value}")
                        startAt = fallback
                        loading = null
                        load()
                    } else fail(PlaybackFailure(PlaybackFailure.Kind.NETWORK))
                }
                is Failure -> {
                    trace("stage=resolve outcome=${result.name} totalMs=${elapsed() - attemptStart}", LogLevel.WARN)
                    fail(PlaybackFailure.of(result, catalog.refusal(id)))
                }
                is Extraction.Source -> startPlayer(result)
            }
        }
    }

    /** The height to ask for in Auto. A video known to be vertical needs no second extraction. */
    private fun requestedAuto() = preferences().autoHeight.let { if (upright) longSide(it) else it }

    /** One more extraction, only when the first height does not suit the shape of the video. */
    private suspend fun fitAuto(first: Extraction, timeLeft: Long = 5_000): Extraction {
        if (first !is Extraction.Source) return first
        first.upright?.let { upright = it }
        val height = first.betterWithin(preferences().autoHeight) ?: return first
        val better = withTimeoutOrNull(minOf(timeLeft, 5_000)) { catalog.extract(first.videoId, first.profile, height) }
        trace("stage=shape outcome=${(better as? Failure)?.name ?: if (better == null) "timeout" else "OK"}")
        return better as? Extraction.Source ?: first
    }

    private fun fail(failure: PlaybackFailure) {
        trace("shown=error kind=${failure.kind}" + (failure.detail?.let { " detail=$it" } ?: ""), LogLevel.ERROR)
        publish { copy(failure = failure) }
    }

    private inner class Attempt(val initial: Extraction.Source) : PlayerEvents {
        lateinit var handle: PlayerHandle
        private val live = (initial as? Extraction.Hls)?.live == true
        private val active get() = ::handle.isInitialized && current.player === handle

        override fun firstFrame() {
            if (!active || rendered) return
            rendered = true
            trace("firstFrame profile=${initial.profile.value} live=${handle.live} elapsedMs=${elapsed() - attemptStart}")
            loadDetails()
        }

        private fun loadDetails() {
            if (metadataJob != null) return
            val player = handle
            metadataJob = scope.launch(label) {
                // Avoid competing with an immediate media failure for the extractor lock.
                delay(250)
                val id = initial.videoId
                if (!live && !player.live) {
                    tracks = catalog.audioTracks(id).orEmpty()
                    captions.tracks = catalog.captions(id)
                }
                if (current.watchInfo != null) return@launch
                val info = catalog.watchInfo(id)
                if (current.player !== player) return@launch
                val duration = player.durationMs
                publish {
                    copy(watchInfo = info, infoLoaded = true,
                        // A playlist ends with its last video instead of going on with recommendations.
                        next = if (place != null) next else next ?: info?.related.orEmpty().filter { !it.locked && it.id != id }
                            .let { all -> all.find { it.id !in opened } ?: all.firstOrNull() },
                        chapters = info?.chapters.orEmpty().filter { duration <= 0 || it.startMs < duration })
                }
            }
        }

        override fun failed(problem: PlaybackProblem, detail: String, httpStatus: Int?, retryAfter: String?) {
            if (!active) return
            if (httpStatus == 429) catalog.pauseForRateLimit(retryAfter)
            recover(problem, detail)
        }

        override fun stateChanged() {
            if (!active) return
            watch(handle)
            // Hidden playback decodes no video and never reports a first frame.
            if (handle.expectsProgress && !handle.buffering) loadDetails()
        }

        override fun ended() {
            if (!active) return
            trace("ended positionMs=${handle.positionMs}")
            // Dragging a paused video to its end is not watching it to the end.
            if (current.place != null && handle.playWhenReady && preferences().autoplay) moveOn("autoplay")
        }
    }

    private fun startPlayer(initial: Extraction.Source) {
        source = initial
        startAt = initial.profile
        val live = (initial as? Extraction.Hls)?.live == true
        trace("prepare profile=${initial.profile.value} positionMs=$position live=$live")
        val attempt = Attempt(initial)
        val start = PlayerStart(if (live) 0L else position, play, speed, muted, current.height, preferences().autoHeight)
        val handle = players.create(initial, selectedAudio(), start, attempt)
        attempt.handle = handle
        publish { copy(player = handle, page = initial) }
        watch(handle)
    }

    // Runs only while playback is expected to advance. Pausing ends the loop and resets the timer.
    private fun watch(handle: PlayerHandle) {
        if (watchdog?.isActive == true || current.player !== handle || !handle.expectsProgress) return
        watchdog = scope.launch {
            val progress = PlaybackProgress()
            var bufferingSeconds = 0
            while (current.player === handle) {
                val expected = handle.expectsProgress
                if (progress.stalled(elapsed(), handle.positionMs, expected)) {
                    watchdog = null
                    recover(PlaybackProblem.STALLED, "PLAYBACK_STALLED")
                    return@launch
                }
                if (!expected) break
                if (handle.buffering) {
                    if (++bufferingSeconds == 3) trace("buffering positionMs=${handle.positionMs} bufferedMs=${handle.bufferedMs}")
                } else bufferingSeconds = 0
                delay(1000)
            }
            watchdog = null
        }
    }

    private fun recover(cause: PlaybackProblem, message: String) {
        val failed = source ?: return
        val profile = failed.profile
        val problem = when {
            cause == PlaybackProblem.RATE_LIMIT || cause == PlaybackProblem.ATTESTATION -> cause
            !network.online() -> PlaybackProblem.OFFLINE
            else -> cause
        }
        trace("failure profile=${profile.value} cause=$message group=$problem positionMs=${current.player?.positionMs}",
            LogLevel.WARN)
        val invalidLink = problem == PlaybackProblem.ACCESS || problem == PlaybackProblem.MISSING
        val dropAudio = when (problem) {
            PlaybackProblem.ACCESS, PlaybackProblem.MISSING -> refreshed == profile
            PlaybackProblem.FORMAT, PlaybackProblem.DECODER, PlaybackProblem.OTHER -> true
            else -> false
        }
        if (selectedAudioId != null && dropAudio) {
            trace("recover action=originalAudio")
            selectedAudioId = null
            warn(PlaybackNotice.AUDIO_FALLBACK)
            replace(failed)
            return
        }
        val expired = failed.expiresAt?.let { it <= now() } == true
        val time = elapsed()
        val alternateAudio = selectedAudioId != null
        val action = budget.decide(problem, failed, profiles, refreshed, expired, time, alternateAudio)
        // Direct counts at once, as it is not refreshed; other profiles after their refresh failed too.
        if (problem == PlaybackProblem.ACCESS && !expired &&
            (refreshed == profile || (failed is Extraction.Direct && !alternateAudio))) {
            history.failed(profile, time)
        }
        when (action) {
            Recovery.Stop -> {
                trace("recover action=stop")
                release()
                fail(when (problem) {
                    PlaybackProblem.RATE_LIMIT -> PlaybackFailure(PlaybackFailure.Kind.RATE_LIMITED)
                    PlaybackProblem.ATTESTATION -> PlaybackFailure(PlaybackFailure.Kind.ATTESTATION)
                    PlaybackProblem.CONNECTION, PlaybackProblem.OFFLINE -> PlaybackFailure(PlaybackFailure.Kind.NETWORK)
                    PlaybackProblem.DECODER -> PlaybackFailure(PlaybackFailure.Kind.DECODER)
                    else -> PlaybackFailure(PlaybackFailure.Kind.UNAVAILABLE, message)
                })
            }
            Recovery.WaitForNetwork -> load(refreshLinks = true)
            is Recovery.Retry -> {
                trace("recover action=retry delayMs=${action.delayMs}")
                load(action.delayMs)
            }
            is Recovery.Resolve -> {
                val next = action.profile
                if (next == profile) refreshed = next
                trace("recover action=${if (next == profile) "refresh" else "fallback"} profile=${next.value}")
                startAt = next
                load(refreshLinks = invalidLink || expired, retryProfile = next.takeIf { it == profile && invalidLink })
            }
        }
    }

    private fun release() {
        if (loading?.isActive == true) trace("load action=cancel")
        loading?.cancel()
        loading = null
        switching?.cancel()
        switching = null
        metadataJob?.cancel()
        metadataJob = null
        rendered = false
        watchdog?.cancel()
        watchdog = null
        current.player?.let {
            muted = it.muted
            position = if (it.live) 0L else it.positionMs
            play = it.playWhenReady
            publish { copy(player = null) }
            it.release()
        }
    }

    fun quality(request: Int?) {
        val handle = current.player ?: return
        val original = source ?: return
        switching?.cancel()
        if (request == current.height) return
        val fixed = original.fixedHeight
        val suits = fixed == (request ?: requestedAuto()) &&
            (request != null || original.betterWithin(preferences().autoHeight) == null)
        if (fixed == null || suits) {
            publish { copy(height = request) }
            handle.constrain(request, preferences().autoHeight)
            return
        }
        switching = scope.launch(label) {
            val started = elapsed()
            val result = catalog.extract(original.videoId, original.profile, request ?: requestedAuto())
                .let { if (request == null) fitAuto(it) else it }
            val outcome = (result as? Failure)?.name ?: "OK"
            trace("quality profile=${original.profile.value} outcome=$outcome elapsedMs=${elapsed() - started}")
            // A recovery may have replaced the player or its source in the meantime.
            if (current.player !== handle || source !== original) return@launch
            val resolvedHeight = (result as? Extraction.Source)?.fixedHeight
            if (result !is Extraction.Source || resolvedHeight == null || (request != null && resolvedHeight != request)) {
                warn(PlaybackNotice.SWITCH_FAILED)
            } else {
                publish { copy(height = request) }
                source = result
                handle.constrain(request, preferences().autoHeight)
                handle.switchTo(result, selectedAudio())
            }
        }
    }

    private fun selectedAudio() = tracks.find { it.id == selectedAudioId && it.expiresAt > now() }

    /** The audio menu can open without a lookup. */
    val audioReady get() = tracks.isNotEmpty() && tracks.first().expiresAt > now()

    /** The prepared alternate audio list, loading it if missing or expired. Null when the lookup failed. */
    suspend fun audioTracks(): List<AudioTrack>? {
        val handle = current.player ?: return null
        val playing = source ?: return null
        if (!audioReady) {
            val loaded = withContext(label) { catalog.audioTracks(playing.videoId) } ?: return null
            if (current.player !== handle) return null
            tracks = loaded
        }
        return tracks
    }

    fun selectAudio(id: String?) {
        val playing = source ?: return
        if (current.player == null || selectedAudioId == id) return
        selectedAudioId = id
        audioDecided = true
        replace(playing)
    }

    private fun replace(result: Extraction.Source) {
        release()
        startPlayer(result)
    }
}
