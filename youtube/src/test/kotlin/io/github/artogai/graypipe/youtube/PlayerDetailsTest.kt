package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.AudioTrack
import io.github.artogai.graypipe.core.VideoId
import kotlinx.coroutines.*
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class PlayerDetailsTest {
    private val id = VideoId("a1234567890")
    private val other = VideoId("b1234567890")
    private val empty = PlayerDetails(emptyList(), emptyList(), null)

    @Test
    fun concurrentConsumersShareOneLookupEvenForEmptyLists() = runBlocking {
        var calls = 0
        val cache = PlayerDetailsCache {
            calls++
            yield()
            empty
        }
        val consumers = List(3) { async { cache.get(id) } }
        consumers.awaitAll().forEach { assertSame(empty, it) }
        assertSame(empty, cache.get(id))
        assertEquals(1, calls)
    }

    @Test
    fun replacesVideoAndRefreshesExpiredOrInvalidatedLinks() = runBlocking {
        var time = Instant.fromEpochSeconds(100)
        val calls = mutableListOf<VideoId>()
        val cache = PlayerDetailsCache({ time }) {
            calls.add(it)
            val track = AudioTrack("en", "English", "", null, emptyMap(), time + 10.seconds)
            PlayerDetails(listOf(track), emptyList(), null)
        }
        val first = cache.get(id)
        time += 9.seconds
        assertSame(first, cache.get(id))
        time += 1.seconds
        assertNotSame(first, cache.get(id))
        cache.get(other)
        cache.invalidate(id)
        cache.get(other)
        cache.invalidate(other)
        cache.get(other)
        assertEquals(listOf(id, id, other, other), calls)
    }

    @Test
    fun transientFailureDoesNotCauseRequestBurstOrPoisonCache() = runBlocking {
        var time = Instant.fromEpochSeconds(100)
        var calls = 0
        val cache = PlayerDetailsCache({ time }) { if (++calls == 1) null else empty }
        repeat(3) { assertNull(cache.get(id)) }
        time += 5.seconds
        assertSame(empty, cache.get(id))
        assertEquals(2, calls)
    }

    @Test
    fun malformedAudioLeavesCaptionsAndPreviewAvailableWithoutDownloads() {
        val body = """{
            "playabilityStatus":{"status":"OK"},
            "videoDetails":{"videoId":"${id.value}","lengthSeconds":"100"},
            "streamingData":{"adaptiveFormats":"bad"},
            "captions":{"playerCaptionsTracklistRenderer":{"captionTracks":[
                {"baseUrl":"https://www.youtube.com/api/timedtext","languageCode":"en"}
            ]}},
            "storyboards":{"playerStoryboardSpecRenderer":{
                "spec":"https://i.ytimg.com/sb/demo|48#27#100#10#10#0#default#sample"
            }}
        }"""
        val details = assertNotNull(parsePlayerDetails(body, id, true, { error("text") }, { error("sheet") }))
        assertTrue(details.audio.isEmpty())
        assertEquals("en", details.captions?.single()?.label)
        assertNotNull(details.storyboard?.overview)
        assertNull(parsePlayerDetails(body, other, true, { null }, { null }))
    }
}
