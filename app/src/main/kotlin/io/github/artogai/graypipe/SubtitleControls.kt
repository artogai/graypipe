package io.github.artogai.graypipe

import android.view.View
import androidx.core.view.doOnAttach
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.Toast
import androidx.media3.common.Player
import androidx.media3.common.text.Cue
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.*
import androidx.media3.ui.R as MediaR

@UnstableApi
internal class SubtitleControls(
    private val view: PlayerView,
    private val player: Player,
    private val videoId: VideoId,
    private val state: CaptionState,
    private val menu: PlayerMenu,
    label: LogLabel,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + label)
    private val button = view.findViewById<ImageButton>(R.id.captions)
    private val frame = view.findViewById<FrameLayout>(MediaR.id.exo_content_frame)
    private val display = SubtitleView(view.context)
    private var shown: Caption? = null
    private var loading: Job? = null
    private val tick = Runnable { refresh() }
    private var lifecycle: Lifecycle? = null
    private val observer = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> refresh()
            Lifecycle.Event.ON_STOP -> display.removeCallbacks(tick)
            else -> Unit
        }
    }

    init {
        frame.addView(display, -1, -1)
        display.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> positionText() }
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { positionText() })
        view.doOnAttach {
            lifecycle = it.findViewTreeLifecycleOwner()?.lifecycle
            lifecycle?.addObserver(observer)
        }
        button.setOnClickListener { open() }
        updateButton()
        refresh()
    }

    private fun positionText() {
        if (display.height == 0) return
        val controls = view.findViewById<View>(R.id.player_footer)
        val spaceBelowVideo = (view.height - display.height) / 2
        val overlap = if (view.isControllerFullyVisible) controls.height - spaceBelowVideo else 0
        display.setBottomPaddingFraction((overlap.toFloat() / display.height).coerceIn(.08f, .40f))
    }

    private fun open() {
        if (loading?.isActive == true) return
        loading = scope.launch {
            val options = state.tracks ?: run {
                val stillOpen = menu.loading(R.string.captions)
                val tracks = state.provider.captions(videoId)
                if (!stillOpen()) return@launch
                if (tracks == null) {
                    menu.dismiss()
                    return@launch errorMessage(R.string.captions_failed)
                }
                state.tracks = tracks
                tracks
            }
            if (options.isEmpty()) {
                menu.dismiss()
                return@launch errorMessage(R.string.no_captions)
            }
            val labels = options.map {
                if (it.automatic && !it.label.contains("auto-generated", true))
                    view.context.getString(R.string.captions_auto, it.label) else it.label
            }
            menu.show(R.string.captions, listOf(view.context.getString(R.string.off)) + labels,
                options.indexOfFirst { it.id == state.selected } + 1) { index ->
                select(options.getOrNull(index - 1))
            }
        }
    }

    private fun select(track: CaptionTrack?) {
        if (state.selected == track?.id) return
        loading = scope.launch {
            val cues = if (track == null) emptyList() else track.load()
            if (cues == null) {
                state.tracks = null
                return@launch errorMessage(R.string.captions_failed)
            }
            state.selected = track?.id
            state.cues = cues
            updateButton()
            refresh()
        }
    }

    private fun updateButton() {
        button.setColorFilter(view.context.getColor(
            if (state.selected == null) android.R.color.white else R.color.playback_red,
        ))
    }

    private fun errorMessage(message: Int) {
        Toast.makeText(view.context, message, Toast.LENGTH_SHORT).show()
    }

    fun refresh() {
        display.removeCallbacks(tick)
        if (state.cues.isEmpty() && shown == null) return
        val cue = state.cues.captionAt(player.currentPosition)
        if (cue != shown) {
            shown = cue
            display.setCues(cue?.let { listOf(Cue.Builder().setText(it.text).build()) } ?: emptyList())
        }
        if (player.isPlaying && lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true) {
            // Seeks and speed changes arrive as player events and reschedule this check.
            val next = state.cues.nextChange(player.currentPosition) ?: return
            val speed = player.playbackParameters.speed.coerceAtLeast(.1f)
            display.postDelayed(tick, ((next - player.currentPosition) / speed).toLong().coerceIn(16, 1_000))
        }
    }

    fun release() {
        view.setControllerVisibilityListener(null as PlayerView.ControllerVisibilityListener?)
        lifecycle?.removeObserver(observer)
        scope.cancel()
        display.removeCallbacks(tick)
        frame.removeView(display)
    }
}
