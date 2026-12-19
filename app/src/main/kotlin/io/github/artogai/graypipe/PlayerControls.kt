package io.github.artogai.graypipe

import android.view.Window
import android.view.View
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerControlView
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TimeBar
import io.github.artogai.graypipe.core.Chapter
import io.github.artogai.graypipe.core.Extraction
import java.util.Locale
import androidx.media3.ui.R as MediaR

@UnstableApi
internal class PlayerControls(
    private val view: PlayerView,
    window: Window,
    private val player: androidx.media3.exoplayer.ExoPlayer,
    private val sourceProvider: () -> Extraction.Source,
    private val onQuality: (Int?) -> Unit,
    provider: io.github.artogai.graypipe.core.StoryboardProvider,
    onAudio: (PlayerMenu) -> Unit,
    onBack: () -> Unit,
    onFullscreen: () -> Unit,
    onSpeed: (Float) -> Unit,
) : Player.Listener {
    private val source get() = sourceProvider()
    private val context = view.context
    private val mute = view.findViewById<android.widget.ImageButton>(R.id.mute)
    private val quality = view.findViewById<TextView>(R.id.quality)
    private val speed = view.findViewById<TextView>(R.id.speed)
    private val chapter = view.findViewById<TextView>(R.id.chapter)
    private val controller = view.findViewById<PlayerControlView>(MediaR.id.exo_controller)
    private var chapters = emptyList<Chapter>()
    private var active: Chapter? = null
    private var scrubbing = false
    private val preview = lazy { ScrubPreview(view, source.videoId, provider) }
    private val menu = PlayerMenu(view) { view.hideController() }
    private val gestures = PlayerGestures(view, window, player)
    private var preferredHeight: Int? = null

    init {
        view.findViewById<android.widget.ProgressBar>(MediaR.id.exo_buffering).indeterminateTintList =
            android.content.res.ColorStateList.valueOf(context.getColor(R.color.playback_red))
        view.setEnableComposeSurfaceSyncWorkaround(true)
        view.setKeepContentOnPlayerReset(true)
        view.player = player
        view.findViewById<TextView>(R.id.video_title).text = source.title ?: context.getString(R.string.app_name)
        view.findViewById<TextView>(R.id.channel).text = source.author
        view.findViewById<View>(R.id.close_video).setOnClickListener { onBack() }
        view.findViewById<View>(R.id.audio_tracks).setOnClickListener { onAudio(menu) }
        view.setFullscreenButtonClickListener { onFullscreen() }
        quality.setOnClickListener {
            val heights = when (val source = sourceProvider()) {
                is Extraction.Direct -> source.availableHeights + source.height
                is Extraction.Hls -> player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                    .flatMap { group ->
                        (0 until group.length).filter { group.isTrackSupported(it) }
                            .map { group.getTrackFormat(it).height }
                    }
            }.filter { it > 0 }.distinct().sortedDescending()
            val options = listOf(context.getString(R.string.auto_quality)) + heights.map { "${it}p" }
            menu.show(R.string.quality, options, heights.indexOf(preferredHeight) + 1) {
                onQuality(heights.getOrNull(it - 1))
            }
        }
        mute.setOnClickListener { player.volume = if (player.volume == 0f) 1f else 0f }
        speed.setOnClickListener {
            val speeds = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
            menu.show(R.string.speed, speeds.map(::speedText), speeds.indexOf(player.playbackParameters.speed)) {
                onSpeed(speeds[it])
                player.setPlaybackSpeed(speeds[it])
            }
        }
        chapter.visibility = View.GONE
        chapter.setOnClickListener {
            menu.show(R.string.chapters, chapters.map { "${time(it.startMs)}   ${it.title}" }, chapters.indexOf(active)) {
                player.seekTo(chapters[it].startMs)
            }
        }
        controller.setProgressUpdateListener { position, _ -> if (!scrubbing) showChapter(position) }
        (view.findViewById<View>(MediaR.id.exo_progress) as TimeBar).addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(bar: TimeBar, position: Long) {
                scrubbing = true
                scrub(position)
            }
            override fun onScrubMove(bar: TimeBar, position: Long) = scrub(position)
            override fun onScrubStop(bar: TimeBar, position: Long, canceled: Boolean) {
                scrubbing = false
                preview.value.hide()
                chapter.visibility = if (chapters.isEmpty()) View.GONE else View.VISIBLE
                showChapter(if (canceled) player.currentPosition else position)
            }
        })
        player.addListener(this)
        labels()
    }

    fun update(items: List<Chapter>, height: Int?) {
        preferredHeight = height
        if (items == chapters) return
        chapters = items
        val times = items.map { it.startMs }.filter { it > 0 }.toLongArray()
        view.setExtraAdGroupMarkers(times, BooleanArray(times.size))
        chapter.visibility = if (scrubbing || items.isEmpty()) View.GONE else View.VISIBLE
        showChapter(player.currentPosition)
    }

    private fun scrub(position: Long) {
        showChapter(position)
        chapter.visibility = View.GONE
        preview.value.show(position, player.duration, active?.title)
    }

    private fun showChapter(position: Long) {
        if (chapters.isEmpty()) return
        val next = chapters.lastOrNull { it.startMs <= position }
        if (active == next && chapter.text.isNotEmpty()) return
        active = next
        chapter.text = context.getString(R.string.chapter_label, next?.title ?: context.getString(R.string.chapters))
    }

    private fun labels() {
        val height = player.videoFormat?.height ?: (source as? Extraction.Direct)?.height ?: 0
        quality.text = if (height > 0) "${height}p" else context.getString(R.string.auto_quality)
        val muted = player.volume == 0f
        mute.setImageResource(if (muted) R.drawable.ic_muted else R.drawable.ic_volume)
        mute.contentDescription = context.getString(if (muted) R.string.unmute else R.string.mute)
        speed.text = speedText(player.playbackParameters.speed)
        view.keepScreenOn = player.playWhenReady && player.playbackState != Player.STATE_ENDED
    }

    override fun onEvents(player: Player, events: Player.Events) = labels()

    private fun speedText(value: Float) = value.toString().removeSuffix(".0") + "×"

    fun release() {
        if (preview.isInitialized()) preview.value.release()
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
