package io.github.artogai.graypipe

import android.app.PendingIntent
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.artogai.graypipe.core.*
import io.github.artogai.graypipe.youtube.YouTubeExtractor
import kotlinx.coroutines.*


/**
 * Android adapter for [PlaybackController]: creates ExoPlayer instances, owns the MediaSession and
 * shows notices. One session lives from the first player until the video closes, so system controls
 * and the foreground state survive player replacements during recovery.
 */
@UnstableApi
class PlaybackService : MediaSessionService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    inner class LocalBinder : Binder() {
        val playback get() = this@PlaybackService
    }

    companion object {
        const val LOCAL = "io.github.artogai.graypipe.LOCAL_PLAYBACK"
        const val EXPAND = "io.github.artogai.graypipe.EXPAND_PLAYER"

        /** The notification's tap target. */
        fun openPlayer(context: android.content.Context): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).setAction(EXPAND).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
    }

    internal lateinit var playback: PlaybackController
        private set
    internal var detachView: (() -> Unit)? = null
    private var session: MediaSession? = null
    // The stopped previous player stays in the session until a replacement is ready.
    private var retired: ExoPlayer? = null
    // A player keeps the phone awake only while it plays. Between two videos nothing else does, and with
    // the screen off the next one would not load.
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GrayPipe:loading")
            .apply { setReferenceCounted(false) }
    }

    /**
     * Whether an activity shows the player. Hidden playback disables the video track, as NewPipe
     * and Grayjay do, so only audio downloads and decodes. Media3 keeps the audio stream running
     * and resumes video from the current position.
     */
    var visible = true
        set(value) {
            if (field == value) return
            field = value
            playback.state.value.player.exo?.let(::applyVisibility)
        }

    private fun applyVisibility(exo: ExoPlayer) {
        val handle = playback.state.value.player as? ExoHandle
        // Only progressive files resume video seamlessly. HLS keeps downloading video while the track
        // is disabled (ExoPlayer issue 9282, noted by NewPipe), and re-enabling it restarted the variant
        // and paused audio for a moment on return. A SABR session restarts to resume video.
        val keep = handle != null && !handle.audioOnlyCapable
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !visible && !keep)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        val graph = graph
        playback = PlaybackController(
            graph.catalog,
            ::createHandle,
            PlaybackSettings(YouTubeExtractor.playbackProfiles, YouTubeExtractor.visionSabr),
            scope,
            graph.network,
            graph.profileHistory,
            elapsed = SystemClock::elapsedRealtime,
            notify = { notice ->
                val text = when (notice) {
                    PlaybackNotice.AUDIO_FALLBACK -> R.string.audio_fallback
                    PlaybackNotice.SWITCH_FAILED -> R.string.switch_failed
                }
                Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
            },
            log = { level, line -> Diagnostics.log(level, "playback", line) },
            preferences = { graph.settings.value.playback() },
        )
        scope.launch {
            playback.state.collect { state ->
                if (state.video != null && state.player == null && state.failure == null) awake.acquire(60_000)
                else if (awake.isHeld) awake.release()
                // Nothing will replace the stopped player. Clear it so system controls cannot restart stale media.
                if (state.failure != null && state.player == null) retired?.clearMediaItems()
            }
        }
    }

    override fun onBind(intent: Intent) =
        if (intent.action == LOCAL) LocalBinder() else super.onBind(intent)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) = select(null, "taskRemoved")

    override fun onDestroy() {
        playback.close()
        closeSession()
        scope.cancel()
        if (awake.isHeld) awake.release()
        super.onDestroy()
    }

    internal fun select(
        id: VideoId?, origin: String, row: SearchVideo? = null, queue: PlayQueue? = null, short: Boolean = row?.short == true,
    ) {
        playback.select(id, origin, row, queue, short)
        if (id == null) {
            closeSession()
            stopSelf()
        }
    }

    fun restore(saved: Bundle) {
        val video = saved.getString("video")?.let(::VideoId) ?: return
        playback.restore(PlaybackSnapshot(
            video,
            positionMs = saved.getLong("position"),
            play = saved.getBoolean("play"),
            height = saved.getInt("height").takeIf { it > 0 },
            muted = saved.getBoolean("muted"),
            speed = saved.getFloat("speed", 1f),
            audioId = saved.getString("audioId"),
            profiles = saved.getStringArrayList("profiles")?.map(::ProfileId).orEmpty(),
            startAt = saved.getString("startAt")?.let(::ProfileId),
            refreshed = saved.getString("refreshed")?.let(::ProfileId),
        ))
    }

    fun save(out: Bundle) {
        val state = playback.snapshot() ?: return
        out.putString("video", state.video.value)
        out.putLong("position", state.positionMs)
        out.putBoolean("play", state.play)
        out.putInt("height", state.height ?: 0)
        out.putBoolean("muted", state.muted)
        out.putFloat("speed", state.speed)
        out.putString("audioId", state.audioId)
        out.putStringArrayList("profiles", ArrayList(state.profiles.map { it.value }))
        out.putString("startAt", state.startAt?.value)
        out.putString("refreshed", state.refreshed?.value)
    }

    private fun closeSession() {
        session?.let {
            removeSession(it)
            it.release()
        }
        session = null
        retired?.release()
        retired = null
    }

    /**
     * The player that the notification, the lock screen and headsets control. Each video has its own
     * ExoPlayer without a playlist, so next and previous go to [PlaybackController].
     */
    private inner class SessionPlayer(exo: ExoPlayer) : ForwardingSimpleBasePlayer(exo) {
        override fun getState(): State {
            val state = super.getState()
            return state.buildUpon().setAvailableCommands(state.availableCommands.buildUpon()
                // Always offered, even before they can do anything. A button that comes and goes with
                // every video shifts the others in the notification.
                .addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS)
                .build()).build()
        }

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            when (seekCommand) {
                Player.COMMAND_SEEK_TO_NEXT -> playback.next()
                Player.COMMAND_SEEK_TO_PREVIOUS -> playback.previous()
                else -> return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
            }
            return Futures.immediateVoidFuture()
        }
    }

    private fun attach(exo: ExoPlayer) {
        val player = SessionPlayer(exo)
        val active = session
        if (active == null) {
            session = MediaSession.Builder(this, player).setSessionActivity(openPlayer(this)).build().also { addSession(it) }
        } else active.player = player
        retired?.release()
        retired = null
    }

    private fun createHandle(source: Extraction.Source, audio: AudioTrack?, start: PlayerStart, events: PlayerEvents): PlayerHandle =
        ExoHandle(source, audio, start, events)

    internal inner class ExoHandle(
        initial: Extraction.Source, audio: AudioTrack?, start: PlayerStart, private val events: PlayerEvents,
    ) : PlayerHandle, Player.Listener {
        @Volatile private var segmentPosition = start.positionMs
        private val clock = { segmentPosition }
        private var source = initial
        private var released = false
        private var rejoinedLive = false
        private var limits = start.height to start.autoHeight
        private var vertical = false
        val exo: ExoPlayer = createPlayer(this@PlaybackService, initial, audio, clock)
        val audioOnlyCapable get() = source is Extraction.Direct || source is Extraction.Combined

        init {
            constrain(start.height, start.autoHeight)
            if (!visible && audioOnlyCapable) {
                exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
            }
            exo.setPlaybackSpeed(start.speed)
            exo.volume = if (start.muted) 0f else 1f
            attach(exo)
            exo.addListener(this)
            val live = (initial as? Extraction.Hls)?.live == true
            if (!live && start.positionMs > 0) exo.seekTo(start.positionMs)
            exo.playWhenReady = start.playWhenReady
            exo.prepare()
            if (initial is Extraction.Segmented) scope.launch {
                // Segment sessions read the playback clock from a loader thread.
                while (!released) {
                    delay(1000)
                    if (!released) segmentPosition = exo.currentPosition
                }
            }
        }

        override val positionMs get() = exo.currentPosition
        override val playWhenReady get() = exo.playWhenReady
        override val muted get() = exo.volume == 0f
        override val live get() = exo.isCurrentMediaItemLive
        override val durationMs get() = exo.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        override val expectsProgress get() = exo.playWhenReady &&
            exo.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            (exo.playbackState == Player.STATE_READY || exo.playbackState == Player.STATE_BUFFERING)
        override val buffering get() = exo.playbackState == Player.STATE_BUFFERING
        override val bufferedMs get() = exo.totalBufferedDuration

        override fun constrain(height: Int?, autoHeight: Int) {
            limits = height to autoHeight
            // Auto limits the short side. A height from the menu is exact.
            val upright = vertical && height == null
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .setPreferredAudioLanguages()
                .setMinVideoSize(0, height ?: 0)
                .setMaxVideoSize(
                    // A widescreen video is lower than its quality says, so Auto limits both sides.
                    if (upright) autoHeight else if (height == null) longSide(autoHeight) else Int.MAX_VALUE,
                    if (upright) Int.MAX_VALUE else height ?: autoHeight,
                )
                .build()
        }

        override fun switchTo(source: Extraction.Source, audio: AudioTrack?) {
            this.source = source
            exo.stop() // Release the previous decoder before changing frame dimensions.
            exo.setMediaSource(playbackMedia(this@PlaybackService, source, audio, clock), exo.currentPosition)
            exo.prepare()
            if (!visible) applyVisibility(exo)
        }

        override fun restart() = exo.seekToDefaultPosition()

        override fun release() {
            if (released) return
            released = true
            detachView?.invoke()
            detachView = null
            exo.removeListener(this)
            // Stopping frees decoders and connections. The session keeps the player until a replacement attaches.
            exo.stop()
            retired?.release()
            retired = exo
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            segmentPosition = newPosition.positionMs
        }

        override fun onTracksChanged(tracks: Tracks) {
            val upright = tracks.groups.any { group ->
                group.type == C.TRACK_TYPE_VIDEO && (0 until group.length).any { group.getTrackFormat(it).run { height > width && width > 0 } }
            }
            if (upright && !vertical) {
                vertical = true
                constrain(limits.first, limits.second)
            }
            if (source is Extraction.Hls && playback.audioId == null) exo.preferOriginalAudio(tracks)
        }

        override fun onRenderedFirstFrame() = events.firstFrame()

        override fun onEvents(player: Player, changes: Player.Events) {
            if (changes.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED)) events.stateChanged()
            if (changes.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && exo.playbackState == Player.STATE_ENDED) scope.launch {
                // The next video of a playlist releases this player. Let Media3 finish dispatching first.
                yield()
                if (!released) events.ended()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            // Let Media3 finish dispatching the error before releasing the player.
            scope.launch {
                yield()
                if (released) return@launch
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && !rejoinedLive) {
                    rejoinedLive = true
                    Diagnostics.warn("playback", "behindLiveWindow action=rejoin")
                    exo.seekToDefaultPosition()
                    exo.prepare()
                    return@launch
                }
                val status = error.httpStatus()
                if (status != null) logHttpFailure(error, status)
                events.failed(error.problem(), status?.let { "HTTP $it" } ?: error.errorCodeName, status, error.retryAfter())
            }
        }
    }
}

/**
 * Which request failed, without the signed link: track type and itag, the byte offset and the
 * link's age. Repeated HTTP 403 on a fresh VisionOS Direct link needs this to tell causes apart.
 */
@UnstableApi
private fun logHttpFailure(error: PlaybackException, status: Int) {
    val failure = generateSequence<Throwable>(error) { it.cause }
        .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull() ?: return
    val spec = failure.dataSpec
    val uri = spec.uri
    val expires = uri.getQueryParameter("expire")?.toLongOrNull()
    val left = expires?.let { it - System.currentTimeMillis() / 1000 }
    Diagnostics.warn("playback", "httpFailure status=$status host=${uri.host?.substringBefore('.')} " +
        "mime=${uri.getQueryParameter("mime")} itag=${uri.getQueryParameter("itag")} offset=${spec.position} " +
        "length=${spec.length} expiresInS=$left server=${failure.headerFields["Server"]?.firstOrNull()}")
}

/** The ExoPlayer behind a controller handle, for views and tests. */
internal val PlayerHandle?.exo
    @UnstableApi get() = (this as? PlaybackService.ExoHandle)?.exo
