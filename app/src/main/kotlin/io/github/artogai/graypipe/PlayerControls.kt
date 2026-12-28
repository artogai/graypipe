package io.github.artogai.graypipe

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.widget.Toast
import io.github.artogai.graypipe.core.VideoId
import io.github.artogai.graypipe.core.YouTubeLink
import android.view.Window
import android.view.View
import android.widget.TextView
import android.widget.LinearLayout
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TimeBar
import io.github.artogai.graypipe.core.Chapter
import io.github.artogai.graypipe.core.Extraction
import io.github.artogai.graypipe.core.qualityStep
import io.github.artogai.graypipe.core.PlaybackController
import kotlinx.coroutines.*
import java.util.Locale
import androidx.media3.ui.R as MediaR

/** Measure the title and actions together, including when the controller starts hidden. */
internal class PlayerHeader(context: android.content.Context, attrs: android.util.AttributeSet) :
    LinearLayout(context, attrs) {
    private val name by lazy { findViewById<TextView>(R.id.video_title) }
    private var expanded = false
    var full = false
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    override fun onFinishInflate() {
        super.onFinishInflate()
        name.setOnClickListener {
            expanded = !expanded
            requestLayout()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val title = findViewById<LinearLayout>(R.id.title_row)
        (name.parent as View).visibility = if (full) VISIBLE else GONE
        findViewById<android.widget.ImageButton>(R.id.close_video).apply {
            val icon = if (full) R.drawable.ic_back else R.drawable.ic_down
            if (tag != icon) {
                tag = icon
                setImageResource(icon)
                contentDescription = context.getString(if (full) R.string.back else R.string.minimize)
            }
        }
        val compact = full && MeasureSpec.getSize(widthMeasureSpec) < 520 * resources.displayMetrics.density
        val target = if (compact) VERTICAL else HORIZONTAL
        if (orientation != target) {
            orientation = target
            title.gravity = if (compact) android.view.Gravity.CENTER_VERTICAL else android.view.Gravity.TOP
            title.layoutParams = LayoutParams(if (compact) LayoutParams.MATCH_PARENT else 0,
                LayoutParams.WRAP_CONTENT, if (compact) 0f else 1f)
        }
        // Align the first title line with the 48 dp buttons, even when the title expands.
        val font = name.paint.fontMetricsInt
        val inset = if (compact) 0 else
            ((48 * resources.displayMetrics.density - (font.bottom - font.top)) / 2).toInt().coerceAtLeast(0)
        if (name.paddingTop != inset) name.setPadding(0, inset, 0, 0)
        val lines = if (expanded) Int.MAX_VALUE else if (compact) 2 else 1
        if (name.maxLines != lines) name.maxLines = lines
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

@UnstableApi
internal class PlayerControls(
    private val view: PlayerView,
    window: Window,
    private val player: androidx.media3.exoplayer.ExoPlayer,
    private val playback: PlaybackController,
    provider: io.github.artogai.graypipe.core.StoryboardProvider,
    onBack: () -> Unit,
    onMinimize: () -> Unit,
    onFullscreen: (vertical: Boolean) -> Unit,
    private val onHorizontal: () -> Unit,
    /** Null where Android cannot save files for other apps. */
    onDownload: ((VideoId) -> Unit)?,
) : Player.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** A finger is on the seek bar. */
    var seeking = false
        private set
    private var audioMenu: Job? = null
    private val source get() = checkNotNull(playback.source)
    private val live get() = (source as? Extraction.Hls)?.live == true || player.isCurrentMediaItemLive
    private val context = view.context
    private val mute = view.findViewById<android.widget.ImageButton>(R.id.mute)
    private val quality = view.findViewById<TextView>(R.id.quality)
    private val speed = view.findViewById<TextView>(R.id.speed)
    private val next = view.findViewById<View>(R.id.next_video)
    private var chapters = emptyList<Chapter>()
    private val footer = view.findViewById<PlayerFooter>(R.id.player_footer)
    private val preview = lazy { ScrubPreview(view, source.videoId, provider, playback.label) }
    private val menu = PlayerMenu(view)
    private val subtitles = SubtitleControls(view, player, source.videoId, playback.captions, menu, playback.label)
    private val gestures = PlayerGestures(view, window, player)
    private var preferredHeight: Int? = null
    private var buffering = false
    private var full = false
    private val showBuffering = Runnable { view.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING) }

    init {
        view.findViewById<android.widget.ProgressBar>(MediaR.id.exo_buffering).indeterminateTintList =
            android.content.res.ColorStateList.valueOf(context.getColor(R.color.playback_red))
        view.setEnableComposeSurfaceSyncWorkaround(true)
        view.setKeepContentOnPlayerReset(true)
        view.player = player
        view.findViewById<TextView>(R.id.video_title).text = source.title ?: context.getString(R.string.app_name)
        view.findViewById<TextView>(R.id.channel).text = source.author
        view.findViewById<View>(R.id.close_video).setOnClickListener {
            if (full) onBack() else onMinimize()
        }
        view.findViewById<View>(R.id.more).setOnClickListener {
            val options = buildList<Pair<Int, () -> Unit>> {
                add(R.string.audio_tracks to ::showAudio)
                if (chapters.isNotEmpty()) add(R.string.chapters to ::showChapters)
                if (onDownload != null) add(R.string.download to {
                    menu.dismiss()
                    onDownload(source.videoId)
                })
            }
            menu.show(R.string.more, options.map { context.getString(it.first) }, -1) { options[it].second() }
        }
        next.setOnClickListener { playback.next() }
        view.findViewById<View>(R.id.previous_video).setOnClickListener { playback.previous() }
        view.findViewById<View>(R.id.live_edge).setOnClickListener {
            menu.dismiss()
            player.seekToDefaultPosition()
            player.play()
        }
        val link = view.findViewById<View>(R.id.copy_link)
        link.setOnClickListener {
            menu.dismiss()
            copyLink(YouTubeLink.publicUrl(source.videoId))
        }
        link.setOnLongClickListener {
            if (live) {
                shareLink()
                return@setOnLongClickListener true
            }
            val position = player.currentPosition.coerceAtLeast(0) + 500L // Match the Media3 time display.
            val options = listOf(
                context.getString(R.string.copy_at, time(position)),
                context.getString(R.string.share),
            )
            menu.show(R.string.link_options, options, -1) { index ->
                if (index == 0) copyLink(YouTubeLink.publicUrl(source.videoId, position))
                else shareLink()
            }
            true
        }
        // Media3 also calls this when the button is set to the state it should show.
        view.setFullscreenButtonClickListener { pressed ->
            if (pressed == full) return@setFullscreenButtonClickListener
            // Before the first frame only the list, the link or the source may know the shape.
            onFullscreen(player.videoSize.run { if (height > 0) height > width else playback.upright })
            // The window may ignore the request. The button follows the layout, not the tap.
            view.setFullscreenButtonState(full)
        }
        quality.setOnClickListener {
            // Heights to ask for, with the names to show.
            val heights = when (val source = source) {
                is Extraction.Combined -> listOf(player.videoFormat?.let { it.height to it.step() } ?: (360 to 360))
                is Extraction.Segmented -> (source.availableHeights + source.height).map { it to source.qualityStep(it) }
                is Extraction.Direct -> (source.availableHeights + source.height).map { it to source.qualityStep(it) }
                is Extraction.Hls -> player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                    .flatMap { group ->
                        (0 until group.length).filter { group.isTrackSupported(it) }
                            .map { index -> group.getTrackFormat(index).let { it.height to it.step() } }
                    }
            }.filter { it.first > 0 }.sortedByDescending { it.first }.distinctBy { it.second }
            val options = listOf(context.getString(R.string.auto_quality)) + heights.map { "${it.second}p" }
            menu.show(R.string.quality, options, heights.indexOfFirst { it.first == preferredHeight } + 1) {
                playback.quality(heights.getOrNull(it - 1)?.first)
            }
        }
        mute.setOnClickListener { player.volume = if (player.volume == 0f) 1f else 0f }
        speed.setOnClickListener {
            val speeds = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
            menu.show(R.string.speed, speeds.map(::speedText), speeds.indexOf(player.playbackParameters.speed)) {
                playback.speed = speeds[it]
                player.setPlaybackSpeed(speeds[it])
            }
        }
        (view.findViewById<View>(MediaR.id.exo_progress) as TimeBar).addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(bar: TimeBar, position: Long) {
                seeking = true
                footer.scrubbing(true)
                scrub(position)
            }
            override fun onScrubMove(bar: TimeBar, position: Long) = scrub(position)
            override fun onScrubStop(bar: TimeBar, position: Long, canceled: Boolean) {
                seeking = false
                footer.scrubbing(false)
                if (preview.isInitialized()) preview.value.hide()
                if (player.playWhenReady) view.hideController()
            }
        })
        player.addListener(this)
        labels()
        // The size may be known already, when the video started before this view.
        view.post { onVideoSizeChanged(player.videoSize) }
    }

    override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
        if (videoSize.width > videoSize.height) onHorizontal()
    }

    override fun onRenderedFirstFrame() {
        if (!live) preview.value.preload()
    }

    private fun copyLink(url: String) {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(context.getString(R.string.video_link), url))
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(context, R.string.link_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun shareLink() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, YouTubeLink.publicUrl(source.videoId))
        }
        val chooser = Intent.createChooser(send, context.getString(R.string.share))
        chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, MainActivity::class.java)))
        context.startActivity(chooser)
    }

    fun update(items: List<Chapter>, height: Int?, hasNext: Boolean, mini: Boolean, full: Boolean) {
        next.isEnabled = hasNext
        next.alpha = if (hasNext) 1f else .3f
        if (view.useController == mini) {
            menu.dismiss()
            view.useController = !mini
            if (mini) view.hideController()
        }
        this.full = full
        gestures.layoutChanged(mini, full)
        view.findViewById<PlayerHeader>(MediaR.id.exo_top_controls).full = full
        view.setFullscreenButtonState(full)
        preferredHeight = height
        if (items == chapters) return
        chapters = items
        val times = items.map { it.startMs }.filter { it > 0 }.toLongArray()
        view.setExtraAdGroupMarkers(times, BooleanArray(times.size))
    }

    private fun showAudio() {
        if (audioMenu?.isActive == true) return
        audioMenu = scope.launch {
            val stillOpen = if (playback.audioReady) { { true } } else menu.loading(R.string.audio_tracks)
            val tracks = playback.audioTracks()
            if (!stillOpen()) return@launch
            if (tracks == null || tracks.size < 2 && playback.audioId == null) {
                menu.dismiss()
                val text = if (tracks == null) R.string.audio_tracks_failed else R.string.no_audio_options
                Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val options = listOf(context.getString(R.string.audio_default)) + tracks.map { it.name }
            menu.show(R.string.audio_tracks, options, tracks.indexOfFirst { it.id == playback.audioId } + 1) { i ->
                playback.selectAudio(tracks.getOrNull(i - 1)?.id)
            }
        }
    }

    private fun showChapters() {
        val items = chapters
        val selected = items.indexOfLast { it.startMs <= player.currentPosition }
        menu.show(R.string.chapters, items.map { "${time(it.startMs)}   ${it.title}" }, selected) {
            player.seekTo(items[it].startMs)
        }
    }

    private fun scrub(position: Long) {
        val behind = if (live) footer.behindSeconds(position) else null
        preview.value.show(position, player.duration, chapters.lastOrNull { it.startMs <= position }?.title, behind)
    }

    private fun Format.step() = if (width > 0 && height > 0) qualityStep(width, height) else height.coerceAtLeast(0)

    private fun labels() {
        val vod = if (live) View.GONE else View.VISIBLE
        footer.livePlayer = if (live) player else null
        view.findViewById<View>(R.id.more).visibility = vod
        view.findViewById<View>(R.id.captions).visibility = vod
        val step = player.videoFormat?.step() ?: (source as? Extraction.Direct)?.run { qualityStep(height) } ?: 0
        quality.text = if (step > 0) "${step}p" else context.getString(R.string.auto_quality)
        val muted = player.volume == 0f
        mute.setImageResource(if (muted) R.drawable.ic_muted else R.drawable.ic_volume)
        mute.contentDescription = context.getString(if (muted) R.string.unmute else R.string.mute)
        speed.text = speedText(player.playbackParameters.speed)
        val waiting = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING
        if (waiting != buffering) {
            buffering = waiting
            view.removeCallbacks(showBuffering)
            if (waiting) view.postDelayed(showBuffering, 400)
            else view.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        }
        view.keepScreenOn = player.playWhenReady && player.playbackState != Player.STATE_ENDED
    }

    override fun onEvents(player: Player, events: Player.Events) {
        labels()
        subtitles.refresh()
    }

    private fun speedText(value: Float) = value.toString().removeSuffix(".0") + "×"

    fun release() {
        scope.cancel()
        footer.livePlayer = null
        if (preview.isInitialized()) preview.value.release()
        subtitles.release()
        view.removeCallbacks(showBuffering)
        gestures.release()
        menu.dismiss()
        player.removeListener(this)
        view.player = null
    }
}

internal fun time(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
}
