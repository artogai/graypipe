package io.github.artogai.graypipe

import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Binder
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import io.github.artogai.graypipe.core.*
import io.github.artogai.graypipe.youtube.YouTubeExtractor
import kotlinx.coroutines.*
import kotlin.time.Clock

private const val TAG = "GrayPipePlayback"
private const val MAX_HEIGHT = 1080
private val profileHistory = ProfileHistory()

@UnstableApi
class PlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    inner class LocalBinder : Binder() {
        val playback get() = this@PlaybackService
    }

    override fun onBind(intent: Intent) =
        if (intent.action == LOCAL) LocalBinder() else super.onBind(intent)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        select(null)
    }

    override fun onDestroy() {
        release()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val LOCAL = "io.github.artogai.graypipe.LOCAL_PLAYBACK"
    }

    internal var video by mutableStateOf<VideoId?>(null)
    internal var player by mutableStateOf<ExoPlayer?>(null)
    internal var failure by mutableStateOf<String?>(null)
    private var loading: Job? = null
    internal lateinit var source: Extraction.Source
    internal var pageSource by mutableStateOf<Extraction.Source?>(null)
        private set
    internal var detachView: (() -> Unit)? = null
    private var sessionNumber = 0
    private var attemptNumber = 0
    private var attemptStart = 0L
    private fun trace(event: String) {
        Log.i(TAG, "session=$sessionNumber attempt=$attemptNumber $event")
    }
    internal var height by mutableStateOf<Int?>(null)
    private var session: MediaSession? = null
    private var muted = false
    internal var speed = 1f
    private var audioId: String? = null
    private var tracks = emptyList<AudioTrack>()
    internal var subtitles = SubtitleState(youtube)
    internal var chapters by mutableStateOf<List<Chapter>>(emptyList())
    internal var watchInfo by mutableStateOf<WatchInfo?>(null)
    internal var infoLoaded by mutableStateOf(false)
    private var metadataJob: Job? = null
    private var switching: Job? = null
    @Volatile private var segmentPosition = 0L
    private var position = 0L
    private var play = true
    private var startAt: ProfileId? = null
    private var refreshed: ProfileId? = null
    private var budget = RecoveryBudget()
    private var profiles = YouTubeExtractor.playbackProfiles
    private val network by lazy { checkNotNull(getSystemService(ConnectivityManager::class.java)) }
    internal var waitingForNetwork by mutableStateOf(false)
        private set

    private var previousNetwork: android.net.Network? = null

    private suspend fun connectionReady(): Boolean {
        if (!requiresNetwork) return true
        if (network.online()) {
            val active = network.activeNetwork
            if (previousNetwork != null && previousNetwork != active) youtube.discardIdleConnections()
            previousNetwork = active
            return true
        }
        trace("network action=wait")
        waitingForNetwork = true
        return try {
            val ready = network.awaitConnection()
            trace("network connected=$ready")
            youtube.discardIdleConnections()
            previousNetwork = network.activeNetwork
            ready
        } finally {
            waitingForNetwork = false
        }
    }

    private fun resolver() = OrderedPlaybackResolver(youtube, profiles, retryNetwork = {
        trace("resolve action=retryNetwork")
        delay(1000)
        youtube.discardIdleConnections()
        connectionReady()
    }) { profile, failure, elapsed ->
        trace("resolve profile=${profile.value} outcome=${failure?.name ?: "OK"} elapsedMs=$elapsed")
    }

    fun restore(savedInstanceState: Bundle) {
        if (video != null) return
        video = savedInstanceState.getString("video")?.let(::VideoId)
        if (video != null) sessionNumber++
        position = savedInstanceState.getLong("position")
        height = savedInstanceState.getInt("height").takeIf { it > 0 }
        muted = savedInstanceState.getBoolean("muted")
        speed = savedInstanceState.getFloat("speed", 1f)
        audioId = savedInstanceState.getString("audioId")
        play = savedInstanceState.getBoolean("play")
        savedInstanceState.getStringArrayList("profiles")?.map(::ProfileId)?.let { saved ->
            if (saved.size == profiles.size && saved.toSet() == profiles.toSet()) profiles = saved
        }
        startAt = savedInstanceState.getString("startAt")?.let(::ProfileId)?.takeIf { it in profiles }
        refreshed = savedInstanceState.getString("refreshed")?.let(::ProfileId)
        if (video != null) load()
    }

    fun retry() {
        startAt = null
        refreshed = null
        budget = RecoveryBudget()
        profiles = YouTubeExtractor.playbackProfiles
        load()
    }

    internal fun select(id: VideoId?) {
        release()
        if (id != null) sessionNumber++
        attemptNumber = 0
        pageSource = null
        subtitles = SubtitleState(youtube)
        chapters = emptyList()
        watchInfo = null
        infoLoaded = false
        height = null
        audioId = null
        tracks = emptyList()
        speed = 1f
        muted = false
        video = id
        position = 0L
        play = true
        startAt = null
        refreshed = null
        budget = RecoveryBudget()
        val regular = YouTubeExtractor.playbackProfiles - YouTubeExtractor.visionSabr
        profiles = profileHistory.order(regular, SystemClock.elapsedRealtime()) + YouTubeExtractor.visionSabr
        failure = null
        if (id != null) load() else stopSelf()
    }

    private fun load(delayMs: Long = 0, refreshLinks: Boolean = false, retryProfile: ProfileId? = null) {
        val id = video ?: return
        release()
        failure = null
        attemptNumber++
        attemptStart = SystemClock.elapsedRealtime()
        trace("load profile=${startAt?.value ?: profiles.first().value} refresh=$refreshLinks")
        loading = scope.launch {
            if (delayMs > 0) delay(delayMs)
            if (!connectionReady()) {
                trace("stage=network outcome=offline")
                failure = "NETWORK"
                return@launch
            }
            val limit = when {
                retryProfile != null -> 8_000L
                pageSource != null -> 15_000L
                else -> 35_000L
            }
            var stage = "invalidate"
            var interruption = "timeout"
            val result = try {
                withTimeoutOrNull(limit) {
                    if (refreshLinks) {
                        tracks = emptyList()
                        subtitles.tracks = null
                        youtube.invalidateDetails(id)
                    }
                    stage = "resolve"
                    trace("stage=resolve")
                    val resolved = resolver().resolve(id, height ?: MAX_HEIGHT, startAt)
                    if (resolved is Extraction.Source) {
                        if (resolved is Extraction.Hls && resolved.live) audioId = null
                        if (audioId != null && selectedAudio() == null) {
                            stage = "audio"
                            tracks = youtube.audioTracks(id)
                            if (selectedAudio() == null) {
                                audioId = null
                                notifyUser(R.string.audio_fallback)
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
                    trace("stage=$stage outcome=$interruption elapsedMs=${SystemClock.elapsedRealtime() - attemptStart}")
                    val fallback = retryProfile?.let { profiles.dropWhile { it != retryProfile }.getOrNull(1) }
                    if (fallback != null && (!requiresNetwork || network.online())) {
                        trace("recover action=fallback profile=${fallback.value}")
                        startAt = fallback
                        loading = null
                        load()
                    } else failure = "NETWORK"
                }
                is Extraction.Failure -> {
                    trace("stage=resolve outcome=${result.name} totalMs=${SystemClock.elapsedRealtime() - attemptStart}")
                    failure = result.name
                }
                is Extraction.Source -> startPlayer(result)
            }
        }
    }

    private fun startPlayer(initial: Extraction.Source) {
        source = initial
        pageSource = initial
        startAt = initial.profile
        val live = (initial as? Extraction.Hls)?.live == true
        trace("prepare profile=${initial.profile.value} positionMs=$position live=$live")
        segmentPosition = position
        val current = createPlayer(this, source, selectedAudio()) { segmentPosition }
        configure(current)
        current.setPlaybackSpeed(speed)
        current.volume = if (muted) 0f else 1f
        val openPlayer = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        session = MediaSession.Builder(this, current)
            .setSessionActivity(openPlayer)
            .build().also { addSession(it) }
        player = current
        current.addListener(object : Player.Listener {
            private var rejoinedLive = false

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (player === current) segmentPosition = newPosition.positionMs
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                if (player === current && source is Extraction.Hls && audioId == null) {
                    current.preferOriginalAudio(tracks)
                }
            }

            override fun onRenderedFirstFrame() {
                if (player !== current || metadataJob != null) return
                trace("firstFrame profile=${source.profile.value} live=${current.isCurrentMediaItemLive} elapsedMs=${SystemClock.elapsedRealtime() - attemptStart}")
                metadataJob = scope.launch {
                    // Avoid competing with an immediate media failure for the extractor lock.
                    delay(250)
                    val id = initial.videoId
                    if (!live && !current.isCurrentMediaItemLive) {
                        tracks = youtube.audioTracks(id)
                        subtitles.tracks = youtube.captions(id)
                    }
                    if (watchInfo != null) return@launch
                    val info = youtube.watchInfo(id)
                    if (player !== current) return@launch
                    watchInfo = info
                    infoLoaded = true
                    chapters = info?.chapters.orEmpty().filter { current.duration <= 0 || it.startMs < current.duration }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // Let Media3 finish dispatching the error before releasing it.
                scope.launch {
                    yield()
                    if (player !== current) return@launch
                    if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && !rejoinedLive) {
                        rejoinedLive = true
                        trace("behindLiveWindow action=rejoin")
                        current.seekToDefaultPosition()
                        current.prepare()
                        return@launch
                    }
                    val status = error.httpStatus()
                    if (status == 429) youtube.pauseForRateLimit(error.retryAfter())
                    recover(error.problem(), status?.let { "HTTP $it" } ?: error.errorCodeName)
                }
            }
        })
        if (!live && position > 0) current.seekTo(position)
        current.playWhenReady = play
        current.prepare()
        val progress = PlaybackProgress()
        scope.launch {
            var bufferingSeconds = 0
            while (player === current) {
                delay(1000)
                if (player !== current) break
                segmentPosition = current.currentPosition
                val expected = current.playWhenReady &&
                    current.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
                    (current.playbackState == Player.STATE_READY || current.playbackState == Player.STATE_BUFFERING)
                if (expected && current.playbackState == Player.STATE_BUFFERING) {
                    if (++bufferingSeconds == 3) trace("buffering positionMs=$segmentPosition bufferedMs=${current.totalBufferedDuration}")
                } else bufferingSeconds = 0
                if (progress.stalled(SystemClock.elapsedRealtime(), current.currentPosition, expected)) {
                    recover(PlaybackProblem.STALLED, "PLAYBACK_STALLED")
                    break
                }
            }
        }
    }

    private fun recover(cause: PlaybackProblem, message: String) {
        val profile = source.profile
        val problem = when {
            cause == PlaybackProblem.RATE_LIMIT || cause == PlaybackProblem.ATTESTATION -> cause
            requiresNetwork && !network.online() -> PlaybackProblem.OFFLINE
            else -> cause
        }
        Log.w(TAG, "session=$sessionNumber attempt=$attemptNumber failure profile=${profile.value} cause=$message group=$problem positionMs=${player?.currentPosition}")
        val invalidLink = problem == PlaybackProblem.ACCESS || problem == PlaybackProblem.MISSING
        val dropAudio = when (problem) {
            PlaybackProblem.ACCESS, PlaybackProblem.MISSING -> refreshed == profile
            PlaybackProblem.FORMAT, PlaybackProblem.DECODER, PlaybackProblem.OTHER -> true
            else -> false
        }
        if (audioId != null && dropAudio) {
            trace("recover action=originalAudio")
            audioId = null
            notifyUser(R.string.audio_fallback)
            replace(source)
            return
        }
        val expired = source.expiresAt?.let { it <= Clock.System.now() } == true
        val now = SystemClock.elapsedRealtime()
        val action = budget.decide(problem, source, profiles, refreshed, expired, now)
        if (problem == PlaybackProblem.ACCESS && refreshed == profile && !expired) {
            profileHistory.failed(profile, source.videoId, now)
        }
        when (action) {
            Recovery.Stop -> {
                trace("recover action=stop")
                release()
                failure = when (problem) {
                    PlaybackProblem.RATE_LIMIT -> "RATE_LIMITED"
                    PlaybackProblem.ATTESTATION -> "ATTESTATION"
                    PlaybackProblem.CONNECTION -> "NETWORK"
                    PlaybackProblem.DECODER -> "DECODER"
                    else -> message
                }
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

    fun save(outState: Bundle) {
        outState.putInt("height", height ?: 0)
        outState.putFloat("speed", speed)
        outState.putBoolean("muted", player?.volume == 0f || (player == null && muted))
        outState.putString("audioId", audioId)
        outState.putString("video", video?.value)
        outState.putStringArrayList("profiles", ArrayList(profiles.map { it.value }))
        outState.putString("startAt", startAt?.value)
        outState.putString("refreshed", refreshed?.value)
        outState.putLong("position", if (player?.isCurrentMediaItemLive == true) 0L else player?.currentPosition ?: position)
        outState.putBoolean("play", player?.playWhenReady ?: play)
    }

    private fun release() {
        if (loading?.isActive == true) trace("load action=cancel")
        loading?.cancel()
        loading = null
        switching?.cancel()
        metadataJob?.cancel()
        metadataJob = null
        player?.let {
            detachView?.invoke()
            detachView = null
            session?.let { active ->
                removeSession(active)
                active.release()
            }
            session = null
            muted = it.volume == 0f
            position = if (it.isCurrentMediaItemLive) 0L else it.currentPosition
            play = it.playWhenReady
            player = null
            it.release()
        }
    }

    private fun configure(current: ExoPlayer) {
        current.trackSelectionParameters = current.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
            .setPreferredAudioLanguages()
            .setMinVideoSize(0, height ?: 0)
            .setMaxVideoSize(Int.MAX_VALUE, height ?: MAX_HEIGHT)
            .build()
    }

    internal fun quality(request: Int?) {
        val current = player ?: return
        switching?.cancel()
        if (request == height) return
        val original = source
        val fixed = when (original) {
            is Extraction.Direct -> original.height
            is Extraction.Segmented -> original.height
            else -> null
        }
        if (fixed == null || fixed == (request ?: MAX_HEIGHT)) {
            height = request
            configure(current)
            return
        }
        switching = scope.launch {
            val started = SystemClock.elapsedRealtime()
            val result = youtube.extract(original.videoId, original.profile, request ?: MAX_HEIGHT)
            val outcome = (result as? Extraction.Failure)?.name ?: "OK"
            trace("quality profile=${original.profile.value} outcome=$outcome elapsedMs=${SystemClock.elapsedRealtime() - started}")
            val resolvedHeight = when (result) {
                is Extraction.Direct -> result.height
                is Extraction.Segmented -> result.height
                else -> null
            }
            if (result !is Extraction.Source || resolvedHeight == null || (request != null && resolvedHeight != request)) {
                notifyUser(R.string.switch_failed)
            } else {
                height = request
                source = result
                configure(current)
                current.stop() // Release the previous decoder before changing frame dimensions.
                current.setMediaSource(playbackMedia(this@PlaybackService, result, selectedAudio()) { segmentPosition }, current.currentPosition)
                current.prepare()
            }
        }
    }

    private fun selectedAudio() = tracks.find { it.id == audioId && it.expiresAt > Clock.System.now() }

    internal fun audio(menu: PlayerMenu) {
        val current = player ?: return
        if (switching?.isActive == true) return
        switching = scope.launch {
            if (tracks.isEmpty() || tracks.first().expiresAt <= Clock.System.now()) {
                val stillOpen = menu.loading(R.string.audio_tracks)
                tracks = youtube.audioTracks(source.videoId)
                if (!stillOpen()) return@launch
            }
            if (player !== current) return@launch
            if (tracks.size < 2 && audioId == null) {
                menu.dismiss()
                notifyUser(R.string.no_audio_options)
                return@launch
            }
            val options = listOf(getString(R.string.audio_default)) + tracks.map { it.name }
            menu.show(R.string.audio_tracks, options, tracks.indexOfFirst { it.id == audioId } + 1) { i ->
                if (player !== current) return@show
                val selected = tracks.getOrNull(i - 1)?.id
                if (audioId != selected) {
                    audioId = selected
                    replace(source)
                }
            }
        }
    }

    private fun replace(result: Extraction.Source) {
        switching = null
        release()
        startPlayer(result)
    }

    private fun notifyUser(text: Int) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

}
