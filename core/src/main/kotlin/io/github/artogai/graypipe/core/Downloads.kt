package io.github.artogai.graypipe.core

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** One track on YouTube's media servers. The link is signed, so there is no generated string form. */
class MediaFile(val itag: Int, val url: String, val bytes: Long)

enum class FileType(val extension: String, val mime: String) {
    MP4("mp4", "video/mp4"), WEBM("webm", "video/webm"), M4A("m4a", "audio/mp4"), OGG("ogg", "audio/ogg")
}

/** A video with its sound, or the sound alone. */
class DownloadOption(val type: FileType, val video: MediaFile?, val audio: MediaFile, val quality: Int?, val kbps: Int) {
    val bytes get() = (video?.bytes ?: 0) + audio.bytes
    /** The same choice in a later answer, where the links are new. */
    fun matches(other: DownloadOption) = type == other.type && video?.itag == other.video?.itag && audio.itag == other.audio.itag
}

class DownloadOptions(val title: String, val videos: List<DownloadOption>, val sounds: List<DownloadOption>)

enum class DownloadProblem { CONNECTION, ACCESS, SPACE, OTHER }

/** [status] is the HTTP status, if there was an answer. */
class DownloadFailure(val problem: DownloadProblem, cause: Throwable? = null, val status: Int? = null) : IOException(problem.name, cause)

interface DownloadProvider {
    /** Null when YouTube does not offer the files. [fresh] asks for new links. */
    suspend fun downloads(videoId: VideoId, fresh: Boolean = false): DownloadOptions?
    /** Reads a part of a file. Throws [DownloadFailure]. */
    suspend fun read(file: MediaFile, from: Long, length: Int): ByteArray
}

/** Where downloads go. Android joins the tracks and publishes the result to other apps. */
interface DownloadStore {
    /** For unfinished tracks. Nothing in it outlives the process. */
    val folder: File
    /** Returns the address of the new file, which is public from then on. [progress] takes a percentage. */
    suspend fun save(title: String, type: FileType, video: File?, audio: File, progress: (Int) -> Unit): String
}

/**
 * [id] names the download for [DownloadQueue.cancel]. [saving] while the tracks are joined, with its own [percent].
 * [speed] is in bytes per second and known only while data arrives.
 */
data class DownloadProgress(
    val id: Int, val title: String, val percent: Int, val waiting: Int,
    val saving: Boolean = false, val stall: Stall? = null, val speed: Long? = null,
)

/** Why no data arrives: the phone has no network, it has one that does not answer, or YouTube refuses the link. */
enum class Stall { OFFLINE, NO_ANSWER, REFUSED }

/** Either the [address] of the file or the [problem]. */
class DownloadResult(val title: String, val type: FileType, val address: String?, val problem: DownloadProblem?)

private const val PART = 1024 * 1024
/** Less free space than this is the likely cause of a failed write. */
const val FULL_STORAGE = 10L * PART
/** The speed over the last seconds. A single part would make the number jump. */
private class Meter(private val time: TimeSource) {
    private val marks = ArrayDeque<Pair<TimeMark, Long>>()
    private var total = 0L

    init { restart() }

    fun restart() {
        marks.clear()
        marks += time.markNow() to total
    }

    fun add(bytes: Int): Long? {
        total += bytes
        while (marks.size > 1 && marks[1].first.elapsedNow() >= 5.seconds) marks.removeFirst()
        val (start, before) = marks.first()
        marks += time.markNow() to total
        val millis = start.elapsedNow().inWholeMilliseconds
        return if (millis > 0) (total - before) * 1000 / millis else null
    }
}

/**
 * How long a download may get no new byte. Android tells when a network is back, but not when it works again. And a new
 * link is often refused too: in a phone log, three in a row before one worked.
 */
private val PATIENCE = 5.minutes

/** Downloads one video at a time, in the order they were asked for. Call from one thread. */
class DownloadQueue(
    private val source: DownloadProvider, private val network: NetworkMonitor, private val store: DownloadStore,
    private val scope: CoroutineScope, private val io: CoroutineDispatcher = Dispatchers.IO,
    private val time: TimeSource = TimeSource.Monotonic,
) {
    private class Request(val id: Int, val video: VideoId, val title: String, val option: DownloadOption) {
        private val sent = AtomicBoolean()
        /** True for the first result. There is only one. */
        fun end() = sent.compareAndSet(false, true)
    }

    private val waiting = ArrayDeque<Request>()
    private val progress = MutableStateFlow<DownloadProgress?>(null)
    /** Null when there is nothing to do. */
    val state: StateFlow<DownloadProgress?> = progress.asStateFlow()
    private val done = Channel<DownloadResult>(Channel.UNLIMITED)
    val results = done.receiveAsFlow()
    private var worker: Job? = null
    private var current: Pair<Request, Job>? = null
    private var last = 0

    fun add(video: VideoId, title: String, option: DownloadOption) {
        waiting += Request(++last, video, title, option)
        if (worker?.isActive == true) return progress.update { it?.copy(waiting = waiting.size) }
        progress.value = DownloadProgress(last, title, 0, 0)
        worker = scope.launch {
            while (true) {
                val request = waiting.removeFirstOrNull() ?: break
                progress.value = DownloadProgress(request.id, request.title, 0, waiting.size)
                val job = launch { run(request) }
                current = request to job
                job.join()
                current = null
            }
            progress.value = null
        }
    }

    /** Stops the download if it is still the current one. The next one starts. */
    fun cancel(id: Int) {
        current?.takeIf { it.first.id == id }?.second?.cancel()
    }

    /** Ends all downloads as failed. */
    fun fail() {
        val ended = listOfNotNull(current?.takeIf { it.second.isActive }?.first) + waiting
        waiting.clear()
        current?.second?.cancel()
        ended.filter { it.end() }.forEach { done.trySend(DownloadResult(it.title, it.option.type, null, DownloadProblem.OTHER)) }
    }

    private suspend fun run(request: Request) {
        val option = request.option
        val folder = store.folder
        val audio = File(folder, "audio")
        val video = option.video?.let { File(folder, "video") }
        fun end(address: String?, problem: DownloadProblem?) {
            if (request.end()) done.trySend(DownloadResult(request.title, option.type, address, problem))
        }
        try {
            withContext(io) {
                folder.deleteRecursively()
                // The tracks and the joined file exist side by side for a moment.
                if (!folder.mkdirs() || folder.usableSpace < option.bytes * 2) throw DownloadFailure(DownloadProblem.SPACE)
            }
            if (video != null) load(request, video, 0) { it.video }
            load(request, audio, option.video?.bytes ?: 0) { it.audio }
            progress.update { it?.copy(percent = 0, saving = true, speed = null) }
            withContext(io) {
                // Something else may have filled the storage. Android 10 then joins a broken file without an error.
                if (folder.usableSpace < option.bytes) throw DownloadFailure(DownloadProblem.SPACE)
                val address = store.save(request.title, option.type, video, audio) { percent -> progress.update { it?.copy(percent = percent) } }
                // The file is public now. A cancellation from here on must not hide that.
                end(address, null)
            }
            Diagnostics.info("download", "saved type=${option.type} quality=${option.quality} bytes=${option.bytes}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val problem = (e as? DownloadFailure)?.problem
                ?: if (withContext(io) { folder.usableSpace } < FULL_STORAGE) DownloadProblem.SPACE else DownloadProblem.OTHER
            Diagnostics.warn("download", "failed type=${option.type} problem=$problem cause=${(e.cause ?: e).javaClass.simpleName}")
            end(null, problem)
        } finally {
            withContext(NonCancellable + io) { folder.deleteRecursively() }
        }
    }

    /** Continues where a lost connection or a refused link stopped. [before] are the bytes of the tracks already loaded. */
    private suspend fun load(request: Request, target: File, before: Long, track: (DownloadOption) -> MediaFile?) {
        var file = checkNotNull(track(request.option))
        var at = 0L
        var silences = 0
        var alive = time.markNow()
        // Refusals can follow a long silence, so they have their own time. Both end with a new part.
        var refusals = 0
        var refused: TimeMark? = null
        val meter = Meter(time)
        withContext(io) { RandomAccessFile(target, "rw") }.use { out ->
            while (at < file.bytes) {
                try {
                    val part = source.read(file, at, minOf(PART.toLong(), file.bytes - at).toInt())
                    withContext(io) { out.write(part) }
                    at += part.size
                    silences = 0
                    alive = time.markNow()
                    refusals = 0
                    refused = null
                    val percent = ((before + at) * 100 / request.option.bytes).toInt().coerceAtMost(100)
                    val speed = meter.add(part.size)
                    progress.update { it?.copy(percent = percent, stall = null, speed = speed) }
                } catch (e: DownloadFailure) {
                    val count = if (e.problem == DownloadProblem.ACCESS) ++refusals else ++silences
                    Diagnostics.warn("download", "retry itag=${file.itag} problem=${e.problem} status=${e.status} failures=$count position=$at")
                    suspend fun pause(stall: Stall, since: TimeMark) {
                        if (since.elapsedNow() >= PATIENCE) throw e
                        progress.update { it?.copy(stall = stall, speed = null) }
                        delay(minOf(1 shl minOf(count - 1, 5), 30).seconds)
                    }
                    when (e.problem) {
                        DownloadProblem.CONNECTION -> if (network.online()) pause(Stall.NO_ANSWER, alive) else {
                            progress.update { it?.copy(stall = Stall.OFFLINE, speed = null) }
                            while (!network.online()) network.awaitConnection()
                            progress.update { it?.copy(stall = null) }
                            // The new network gets its own time.
                            silences = 0
                            alive = time.markNow()
                            refusals = 0
                            refused = null
                        }
                        DownloadProblem.ACCESS -> {
                            pause(Stall.REFUSED, refused ?: time.markNow().also { refused = it })
                            // The link expired or was refused. A new one continues the same file.
                            val fresh = source.downloads(request.video, fresh = true)?.run { videos + sounds }
                                ?.firstOrNull(request.option::matches)?.let(track)
                            if (fresh != null && fresh.bytes != file.bytes) {
                                at = 0
                                withContext(io) { out.setLength(0); out.seek(0) }
                            }
                            if (fresh != null) file = fresh
                        }
                        else -> throw e
                    }
                    // The pause is not a part of the speed.
                    meter.restart()
                }
            }
        }
    }
}

/** A file name from a title. Android allows 255 bytes, and a letter can take four. */
fun fileName(title: String, type: FileType): String {
    val clean = title.map { if (it in "\\/:*?\"<>|" || it.isISOControl()) ' ' else it }.joinToString("")
        .replace(Regex("\\s+"), " ").trim().trimStart('.')
    var name = clean
    while (name.encodeToByteArray().size > 200) name = name.dropLast(if (name.last().isLowSurrogate()) 2 else 1)
    return name.trim().ifEmpty { "Video" } + "." + type.extension
}
