package io.github.artogai.graypipe

import android.annotation.SuppressLint
import android.app.*
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.inspector.MediaExtractorCompat
import io.github.artogai.graypipe.core.*
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

private const val CHANNEL = "downloads"
private const val PROGRESS = 1003
/** How much earlier than its stated length a track may end, in microseconds. A still picture can last for seconds. */
private const val TAIL = 10_000_000L
/** Every update of the notification creates a new Cancel button, and a tap on the old one is lost. */
private val REFRESH = 3.seconds

/** Runs downloads and tells how they ended. [DownloadService] keeps the process alive meanwhile. */
internal class Downloads(private val app: Application, source: DownloadProvider, network: NetworkMonitor) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val queue = DownloadQueue(source, network, PublicFolder(app), scope)
    val state = queue.state

    init {
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, app.getString(R.string.downloads), NotificationManager.IMPORTANCE_LOW))
        scope.launch { queue.results.collect(::tell) }
    }

    /** Call while the app is visible, because Android limits service starts from the background. */
    fun add(video: VideoId, title: String, option: DownloadOption) {
        queue.add(video, title, option)
        app.startForegroundService(Intent(app, DownloadService::class.java))
        Toast.makeText(app, R.string.download_started, Toast.LENGTH_SHORT).show()
    }

    fun cancel(id: Int) = queue.cancel(id)

    /** Android ends the service after six hours a day. */
    fun timeOut() = queue.fail()

    private fun tell(result: DownloadResult) {
        val text = app.getString(when (result.problem) {
            null -> R.string.download_saved
            DownloadProblem.CONNECTION -> R.string.download_connection
            DownloadProblem.ACCESS -> R.string.download_refused
            DownloadProblem.SPACE -> R.string.download_space
            DownloadProblem.OTHER -> R.string.download_failed
        })
        if (!notifications.areNotificationsEnabled()) return Toast.makeText(app, text, Toast.LENGTH_LONG).show()
        val notification = Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_download)
            .setContentTitle(result.title).setContentText(text).setAutoCancel(true)
        // Every file has its own number, also after a restart. Android would reuse the action of an equal one.
        val id = (result.address ?: result.title).hashCode()
        result.address?.let {
            val open = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(it), result.type.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val chooser = Intent.createChooser(open, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            notification.setContentIntent(PendingIntent.getActivity(app, id, chooser, PendingIntent.FLAG_IMMUTABLE))
        }
        notifications.notify("ended", id, notification.build())
    }
}

/** Shows the progress and keeps the download going while the app is hidden. */
class DownloadService : Service() {
    private val downloads get() = graph.downloads
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "graypipe:download")
            .apply { setReferenceCounted(false) }
    }

    private var updates: Job? = null
    /** The newest start. Android ignores a stop for an older one, so a download added meanwhile goes on. */
    private var latest = 0

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latest = startId
        if (intent?.action == CANCEL) downloads.cancel(intent.getIntExtra(ID, 0))
        // Android publishes this one with a delay. After Cancel it could hide the next download.
        else startForeground(PROGRESS, notification(downloads.state.value))
        if (updates?.isActive != true) updates = scope.launch {
            while (true) {
                val shown = downloads.state.value ?: break
                show(shown)
                // Percent and speed can wait, a new state cannot.
                withTimeoutOrNull(REFRESH) { downloads.state.first { it?.step() != shown.step() } }
                downloads.state.first { it != shown }
            }
            stopSelf(latest)
        }
        return START_NOT_STICKY
    }

    private fun DownloadProgress.step() = listOf(id, waiting, saving, stall)

    // The queue bounds each wait, and onDestroy releases the lock.
    @SuppressLint("WakelockTimeout")
    private fun show(progress: DownloadProgress) {
        if (progress.stall == Stall.OFFLINE) awake.release() else awake.acquire()
        getSystemService(NotificationManager::class.java).notify(PROGRESS, notification(progress))
    }

    private fun notification(progress: DownloadProgress?): Notification {
        // The next download may already run when a second tap arrives, so each has its own action.
        val id = progress?.id ?: 0
        val cancel = PendingIntent.getService(this, id,
            Intent(this, DownloadService::class.java).setAction(CANCEL).putExtra(ID, id), PendingIntent.FLAG_IMMUTABLE)
        val text = when {
            progress == null -> null
            progress.stall == Stall.REFUSED -> getString(R.string.waiting_youtube)
            progress.stall != null -> getString(R.string.waiting_network)
            progress.saving -> getString(R.string.download_saving, progress.percent)
            else -> listOfNotNull("${progress.percent}%", progress.speed?.let { "${size(it)}/s" }).joinToString(" · ")
        }
        val waiting = progress?.waiting?.takeIf { it > 0 }?.let { getString(R.string.download_waiting, it) }
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_download)
            .setContentTitle(progress?.title ?: getString(R.string.downloads))
            .setContentText(listOfNotNull(text, waiting).joinToString(" · "))
            .setProgress(100, progress?.percent ?: 0, progress == null || progress.stall != null)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            // Otherwise Android folds it together with finished downloads and hides the progress.
            .setGroup("progress")
            .addAction(Notification.Action.Builder(null, getString(android.R.string.cancel), cancel).build())
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        downloads.timeOut()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        awake.release()
        super.onDestroy()
    }

    private companion object {
        const val CANCEL = "io.github.artogai.graypipe.CANCEL_DOWNLOAD"
        const val ID = "id"
    }
}

/** Android 10 made it possible to add files to Download without a permission. */
internal val canDownload = Build.VERSION.SDK_INT >= 29

/** Unfinished tracks. They are not in the cache, because Android and the viewer can empty it at any time. */
internal val Context.downloadParts get() = File(noBackupFilesDir, "download")

/** Where finished files go. */
private val publicFolder = Environment.DIRECTORY_DOWNLOADS + "/GrayPipe"

/**
 * A file that was being joined when the process ended is hidden and can take gigabytes. Android would keep it for a
 * week. [before] in epoch seconds spares the downloads of this process.
 */
internal fun Context.clearHalfJoined(before: Long) = try {
    if (canDownload) clearPending(before) else Unit
} catch (e: Exception) {
    // The shared storage can be missing. The next start tries again.
    Diagnostics.warn("download", "clearing failed cause=${e.javaClass.simpleName}")
}

@RequiresApi(29)
private fun Context.clearPending(before: Long) {
    val table = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val where = "${MediaStore.MediaColumns.IS_PENDING} = 1 AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND " +
        "${MediaStore.MediaColumns.DATE_ADDED} < ?"
    val values = arrayOf("$publicFolder/", "$before")
    val id = arrayOf(MediaStore.MediaColumns._ID)
    val rows = if (Build.VERSION.SDK_INT >= 30) contentResolver.query(table, id, Bundle().apply {
        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where)
        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, values)
    }, null) else @Suppress("DEPRECATION") contentResolver.query(MediaStore.setIncludePending(table), id, where, values, null)
    val files = rows?.use { generateSequence { it.takeIf { it.moveToNext() }?.getLong(0) }.toList() }.orEmpty()
    files.forEach { contentResolver.delete(ContentUris.withAppendedId(table, it), null, null) }
    if (files.isNotEmpty()) Diagnostics.info("download", "cleared unfinished=${files.size}")
}

/** Puts files into Download/GrayPipe, where every app finds them. */
private class PublicFolder(private val app: Application) : DownloadStore {
    override val folder get() = app.downloadParts

    @RequiresApi(29)
    override suspend fun save(title: String, type: FileType, video: File?, audio: File, progress: (Int) -> Unit): String {
        val files = app.contentResolver
        val target = checkNotNull(files.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName(title, type))
                put(MediaStore.MediaColumns.MIME_TYPE, type.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, publicFolder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        try {
            checkNotNull(files.openFileDescriptor(target, "rw")).use {
                join(app, it.fileDescriptor, type, listOfNotNull(video?.to("video/"), audio to "audio/"), progress)
            }
            // After this line the file is saved, also when Cancel comes a moment later.
            currentCoroutineContext().ensureActive()
            files.update(target, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Throwable) {
            // Deleting the file gives its space back, so look before.
            val full = e !is CancellationException && folder.usableSpace < FULL_STORAGE
            files.delete(target, null, null)
            throw if (full) DownloadFailure(DownloadProblem.SPACE, e) else e
        }
        return target.toString()
    }
}

/**
 * Copies the tracks into one file without encoding them again. The reader comes from Media3: Android's own asks
 * another process for every sample, and a 34-minute video has 150,000 of them. That took three times as long.
 */
@OptIn(UnstableApi::class)
@RequiresApi(29)
private suspend fun join(
    context: Context, target: FileDescriptor, type: FileType, parts: List<Pair<File, String>>, progress: (Int) -> Unit,
) {
    val muxer = MediaMuxer(target, when (type) {
        FileType.MP4, FileType.M4A -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
        FileType.WEBM -> MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
        FileType.OGG -> MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
    })
    val inputs = parts.map { MediaExtractorCompat(context) }
    try {
        val formats = inputs.zip(parts) { input, (file, kind) ->
            input.setDataSource(file.path)
            val track = (0 until input.trackCount).first {
                input.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith(kind)
            }
            input.selectTrack(track)
            input.getTrackFormat(track)
        }
        val tracks = formats.map(muxer::addTrack)
        muxer.start()
        var buffer = ByteBuffer.allocateDirect(1024 * 1024)
        val info = MediaCodec.BufferInfo()
        // Sound may start before zero, which the muxer does not take. Move all tracks, so they stay in step.
        val shift = -minOf(0L, inputs.minOf { it.sampleTime })
        val total = parts.sumOf { it.first.length() }.coerceAtLeast(1)
        val ends = LongArray(inputs.size)
        var copied = 0L
        var shown = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val next = inputs.indices.filter { inputs[it].sampleTrackIndex >= 0 }.minByOrNull { inputs[it].sampleTime } ?: break
            val input = inputs[next]
            if (input.sampleSize > buffer.capacity()) buffer = ByteBuffer.allocateDirect(input.sampleSize.toInt() * 2)
            val key = input.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            buffer.clear()
            info.set(0, input.readSampleData(buffer, 0), input.sampleTime + shift, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            muxer.writeSampleData(tracks[next], buffer, info)
            ends[next] = input.sampleTime
            input.advance()
            copied += info.size
            val percent = (copied * 100 / total).toInt().coerceAtMost(100)
            if (percent > shown) progress(percent.also { shown = it })
        }
        // The reader takes any error for the end of the track. Half a video must not look like a saved one.
        for ((format, end) in formats.zip(ends.asIterable())) {
            if (format.containsKey(MediaFormat.KEY_DURATION) && end < format.getLong(MediaFormat.KEY_DURATION) - TAIL)
                throw IOException("A track ended early")
        }
        muxer.stop()
    } finally {
        inputs.forEach { it.release() }
        muxer.release()
    }
}
