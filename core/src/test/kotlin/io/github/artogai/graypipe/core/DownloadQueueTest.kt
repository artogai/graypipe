package io.github.artogai.graypipe.core

import java.io.File
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.jupiter.api.io.TempDir

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadQueueTest {
    @TempDir lateinit var temp: File
    private val id = VideoId("orbit000001")
    private val picture = ByteArray(2_500_000) { (it * 7).toByte() }
    private val sound = ByteArray(1_200_000) { (it * 3).toByte() }

    private fun option(link: String = "old", size: Int = picture.size) = DownloadOption(FileType.MP4,
        MediaFile(136, link, size.toLong()), MediaFile(140, link, sound.size.toLong()), 720, 128)

    private inner class Source : DownloadProvider {
        var link = "old"
        val reads = mutableListOf<Pair<Int, Long>>()
        var renewed = 0
        /** Throws to refuse a read. */
        var guard: suspend (MediaFile, Long) -> Unit = { _, _ -> }
        var fresh: () -> DownloadOption = { option("new") }
        override suspend fun downloads(videoId: VideoId, fresh: Boolean): DownloadOptions {
            if (fresh) renewed++
            return DownloadOptions("", listOf(fresh()), emptyList())
        }
        override suspend fun read(file: MediaFile, from: Long, length: Int): ByteArray {
            guard(file, from)
            reads += file.itag to from
            return (if (file.itag == 136) picture else sound).copyOfRange(from.toInt(), from.toInt() + length)
        }
    }

    private inner class Store : DownloadStore {
        var space = Long.MAX_VALUE
        override val folder get() = object : File(temp, "parts") {
            override fun getUsableSpace() = space
        }
        val saved = mutableListOf<Pair<String, Boolean>>()
        var hold: Deferred<Unit> = CompletableDeferred(Unit)
        var calls = 0
        var guard: () -> Unit = {}
        /** Runs when the file is already public. */
        var after: () -> Unit = {}
        override suspend fun save(title: String, type: FileType, video: File?, audio: File, progress: (Int) -> Unit): String {
            calls++
            progress(40)
            guard()
            hold.await()
            saved += title to (video?.readBytes().contentEquals(picture) && audio.readBytes().contentEquals(sound))
            after()
            return "saved:$title"
        }
    }

    private class Network : NetworkMonitor {
        val connected = CompletableDeferred<Unit>()
        var online = true
        override fun online() = online
        override fun current() = this
        override suspend fun awaitConnection(): Boolean { connected.await(); return true }
    }

    private val source = Source()
    private val store = Store()
    private val network = Network()

    private fun TestScope.queue(): Pair<DownloadQueue, List<DownloadResult>> {
        val dispatcher = StandardTestDispatcher(testScheduler)
        // The clock does not wait for a background scope.
        val scope = CoroutineScope(dispatcher + SupervisorJob())
        val queue = DownloadQueue(source, network, store, scope, dispatcher, testScheduler.timeSource)
        val results = mutableListOf<DownloadResult>()
        scope.launch { queue.results.collect(results::add) }
        return queue to results
    }

    @Test
    fun loadsInPartsOneVideoAfterAnother() = runTest {
        val gate = CompletableDeferred<Unit>()
        source.guard = { _, _ -> gate.await() }
        val (queue, results) = queue()
        queue.add(id, "First", option())
        runCurrent()
        queue.add(id, "Second", option())
        assertEquals(1, queue.state.value?.waiting)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("First" to true, "Second" to true), store.saved)
        assertEquals(listOf("saved:First", "saved:Second"), results.map { it.address })
        assertEquals(listOf(136 to 0L, 136 to 1048576L, 136 to 2097152L, 140 to 0L, 140 to 1048576L), source.reads.take(5))
        assertNull(queue.state.value)
        assertFalse(store.folder.exists(), "Unfinished tracks do not stay")
    }

    @Test
    fun refusedLinkIsRenewedAndTheFileContinues() = runTest {
        source.guard = { file, from -> if (file.url == "old" && from > 0) throw DownloadFailure(DownloadProblem.ACCESS) }
        val (queue, results) = queue()
        queue.add(id, "Video", option())
        advanceUntilIdle()
        assertEquals(listOf("Video" to true), store.saved)
        assertEquals("saved:Video", results.single().address)
        assertEquals(1, source.reads.count { it == 136 to 0L }, "The loaded part is kept")
        assertEquals(2, source.renewed, "Once for each track")
    }

    @Test
    fun anotherFileBehindTheNewLinkStartsOver() = runTest {
        source.guard = { file, from -> if (file.url == "old" && from > 0) throw DownloadFailure(DownloadProblem.ACCESS) }
        val (queue, _) = queue()
        queue.add(id, "Video", option(size = picture.size + 100))
        advanceUntilIdle()
        assertEquals(2, source.reads.count { it == 136 to 0L })
        assertEquals(listOf("Video" to true), store.saved)
    }

    @Test
    fun refusalsGetFiveMinutes() = runTest {
        var refuses = false
        source.guard = { _, from -> if (from > 0 && refuses) throw DownloadFailure(DownloadProblem.ACCESS) }
        val (queue, results) = queue()
        refuses = true
        queue.add(id, "Accepted in time", option())
        advanceTimeBy(4 * 60_000L)
        assertTrue(results.isEmpty(), "Four minutes are not the end")
        assertTrue(source.renewed in 8..15, "${source.renewed} new links")
        refuses = false
        advanceUntilIdle()
        assertEquals(listOf("Accepted in time" to true), store.saved)
        assertEquals(1, source.reads.count { it == 136 to 0L }, "The loaded part is kept")
        store.saved.clear()
    }

    // The router was away, and the address of the phone may have changed.
    @Test
    fun refusalAfterALongSilenceGetsItsOwnTime() = runTest {
        var problem: DownloadProblem? = DownloadProblem.CONNECTION
        source.guard = { file, from -> if (from > 0 && file.url == "old") problem?.let { throw DownloadFailure(it) } }
        val (queue, results) = queue()
        queue.add(id, "Video", option())
        advanceTimeBy(290_000)
        problem = DownloadProblem.ACCESS
        advanceUntilIdle()
        assertEquals(listOf<DownloadProblem?>(null), results.map { it.problem })
        assertEquals(listOf("Video" to true), store.saved)
    }

    @Test
    fun publishedFileIsReportedEvenWhenItIsCancelled() = runTest {
        val (queue, results) = queue()
        store.after = { queue.cancel(queue.state.value!!.id) }
        queue.add(id, "Cancelled", option())
        advanceUntilIdle()
        store.after = { queue.fail() }
        queue.add(id, "Ended", option())
        advanceUntilIdle()
        assertEquals("saved:Cancelled", results.first().address)
        assertEquals(listOf("Cancelled", "Ended"), results.map { it.title }, "One result for each")
    }

    @Test
    fun refusalsEndTheDownloadAndTheNextOneStarts() = runTest {
        val end = testScheduler.timeSource.markNow()
        source.guard = { _, _ -> if (end.elapsedNow().inWholeMinutes < 6) throw DownloadFailure(DownloadProblem.ACCESS) }
        val (queue, results) = queue()
        queue.add(id, "Refused", option())
        queue.add(id, "Next", option())
        advanceUntilIdle()
        assertEquals(listOf(DownloadProblem.ACCESS, null), results.map { it.problem })
        assertEquals(listOf("Next" to true), store.saved)
    }

    @Test
    fun lostConnectionWaitsAndContinues() = runTest {
        source.guard = { _, from -> if (from > 0 && !network.online) throw DownloadFailure(DownloadProblem.CONNECTION) }
        val (queue, results) = queue()
        network.online = false
        queue.add(id, "Video", option())
        advanceTimeBy(3_600_000)
        assertEquals(Stall.OFFLINE, queue.state.value?.stall)
        assertTrue(results.isEmpty(), "An hour offline does not end it")
        network.online = true
        network.connected.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("Video" to true), store.saved)
        assertEquals(1, source.reads.count { it == 136 to 0L })
    }

    // The service lets the phone sleep while it is offline.
    @Test
    fun returnedNetworkIsKnownBeforeTheNextPart() = runTest {
        val gate = CompletableDeferred<Unit>()
        source.guard = { _, _ -> if (!network.online) throw DownloadFailure(DownloadProblem.CONNECTION) else gate.await() }
        val (queue, _) = queue()
        network.online = false
        queue.add(id, "Video", option())
        runCurrent()
        assertEquals(Stall.OFFLINE, queue.state.value?.stall)
        network.online = true
        network.connected.complete(Unit)
        runCurrent()
        assertNull(queue.state.value!!.stall)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("Video" to true), store.saved)
    }

    @Test
    fun storageThatFillsUpIsNamed() = runTest {
        source.guard = { file, _ -> if (file.itag == 140) store.space = 1_000_000 }
        val (queue, results) = queue()
        queue.add(id, "Before joining", option())
        advanceUntilIdle()
        assertEquals(DownloadProblem.SPACE, results.single().problem)
        assertEquals(0, store.calls, "Android may write a broken file without an error")

        source.guard = { _, _ -> }
        store.space = Long.MAX_VALUE
        store.guard = { store.space = 0; throw java.io.IOException("write failed") }
        queue.add(id, "While joining", option())
        advanceUntilIdle()
        assertEquals(DownloadProblem.SPACE, results.last().problem)
    }

    // The phone is on a Wi-Fi without internet, for example while the router restarts.
    @Test
    fun silentNetworkGetsFiveMinutes() = runTest {
        var works = true
        source.guard = { _, from -> if (from > 0 && !works) throw DownloadFailure(DownloadProblem.CONNECTION) }
        val (queue, results) = queue()
        works = false
        queue.add(id, "Back in time", option())
        advanceTimeBy(4 * 60_000L)
        assertEquals(Stall.NO_ANSWER, queue.state.value?.stall)
        assertTrue(results.isEmpty(), "Four minutes are not the end")
        works = true
        advanceUntilIdle()
        assertEquals(listOf("Back in time" to true), store.saved)
        assertEquals(1, source.reads.count { it == 136 to 0L }, "The loaded part is kept")

        works = false
        queue.add(id, "Lost", option())
        advanceTimeBy(6 * 60_000L)
        assertEquals(DownloadProblem.CONNECTION, results.last().problem)
        assertNull(queue.state.value)
    }

    @Test
    fun speedFollowsTheLastSecondsAndLeavesOutPauses() = runTest {
        var pause = 500L
        var fail = false
        source.guard = { _, _ ->
            delay(pause)
            if (fail) throw DownloadFailure(DownloadProblem.CONNECTION)
        }
        val (queue, _) = queue()
        queue.add(id, "Video", option())
        advanceTimeBy(600)
        assertEquals(2 * 1024 * 1024L, queue.state.value?.speed)
        fail = true
        advanceTimeBy(600)
        assertNull(queue.state.value?.speed, "No speed without data")
        fail = false
        pause = 1000
        advanceTimeBy(2_000)
        assertEquals(1024 * 1024L, queue.state.value?.speed)
        advanceUntilIdle()
        assertEquals(listOf("Video" to true), store.saved)
    }

    @Test
    fun savingShowsItsOwnProgress() = runTest {
        val hold = CompletableDeferred<Unit>()
        store.hold = hold
        val (queue, _) = queue()
        queue.add(id, "Video", option())
        advanceUntilIdle()
        assertEquals(DownloadProgress(1, "Video", 40, 0, saving = true), queue.state.value)
        hold.complete(Unit)
        advanceUntilIdle()
        assertNull(queue.state.value)
    }

    @Test
    fun cancelStopsOnlyTheCurrentDownload() = runTest {
        val gate = CompletableDeferred<Unit>()
        source.guard = { _, _ -> gate.await() }
        val (queue, results) = queue()
        queue.add(id, "Cancelled", option())
        queue.add(id, "Kept", option())
        runCurrent()
        val id = queue.state.value!!.id
        queue.cancel(id)
        runCurrent()
        assertEquals("Kept", queue.state.value?.title)
        queue.cancel(id)
        runCurrent()
        assertEquals("Kept", queue.state.value?.title, "A second tap means the same download")
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("Kept" to true), store.saved)
        assertEquals(listOf("Kept"), results.map { it.title }, "Cancelling is not a failure")
    }

    // Android allows six hours of downloads a day.
    @Test
    fun everyDownloadThatEndsEarlyIsReported() = runTest {
        source.guard = { _, _ -> awaitCancellation() }
        val (queue, results) = queue()
        listOf("One", "Two", "Three").forEach { queue.add(id, it, option()) }
        runCurrent()
        queue.fail()
        advanceUntilIdle()
        assertEquals(listOf("One", "Two", "Three"), results.map { it.title })
        assertEquals(setOf(DownloadProblem.OTHER), results.map { it.problem }.toSet<DownloadProblem?>())
        assertNull(queue.state.value)
    }

    @Test
    fun fileNamesAreSafeAndFit() {
        assertEquals("What is 1 2 Part one.mp4", fileName("What is 1/2?  Part: \"one\"", FileType.MP4))
        assertEquals("Video.m4a", fileName("///", FileType.M4A))
        assertEquals("hidden.ogg", fileName("..hidden", FileType.OGG))
        val long = fileName("Ж".repeat(300), FileType.MP4)
        assertEquals("Ж".repeat(100) + ".mp4", long)
        assertEquals("🚀".repeat(50) + ".mp4", fileName("🚀".repeat(80), FileType.MP4))
    }
}
