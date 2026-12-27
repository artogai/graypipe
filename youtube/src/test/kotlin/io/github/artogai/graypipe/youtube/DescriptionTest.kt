package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.*
import kotlin.test.*

class DescriptionTest {
    private val id = VideoId("abcdefghijk")
    private val space = Channel("UCabcdefghijklmnopqrstuv", "@space")

    private fun info(text: String, vararg links: TextLink) =
        WatchInfo(emptyList(), null, text, null, null, null, null, emptyList(), links = links.toList())

    private fun links(text: String, seconds: Int = 4000) =
        info("translated", TextLink(0, 5, TextTarget.Author(space))).original(Description(text, seconds), id)
            .links.map { text.substring(it.start, it.end) to it.target }

    // YouTube turned 04:00 into 4:00 AM and dropped its link.
    @Test
    fun replacesATranslationWithTheTextOfTheAuthor() {
        val translated = info("00:00 — Start\n4:00 AM — Orbit", TextLink(0, 5, TextTarget.Watch(id, 0)))
        val text = "00:00 — Начало\n04:00 — Орбита\n1:02:30 — Посадка"
        val shown = translated.original(Description(text, 4000), id)
        assertEquals(text, shown.description)
        assertEquals(listOf("00:00" to 0, "04:00" to 240, "1:02:30" to 3750),
            shown.links.map { text.substring(it.start, it.end) to (it.target as TextTarget.Watch).seconds })
        assertSame(translated, translated.original(null, id))
    }

    @Test
    fun linksOnlyTimesWithinTheVideo() {
        assertEquals(listOf("1:07", "75:30"),
            links("(1:07) 75:30 1:59:59 21:9 1:2:3 10:75 12:34:56:78 v1:23", 5000).map { it.first })
        // A broadcast has no length, and its text names times of the day.
        assertEquals(emptyList(), links("Начало в 19:00", 0))
    }

    @Test
    fun linksAddresses() {
        val list = "PLabcdefghij-_1234"
        val video = VideoId("abcdefghij2")
        assertEquals(listOf(
            "https://example.org/a_(b)?t=1:07" to TextTarget.Web("https://example.org/a_(b)?t=1:07"),
            "http://example.org" to TextTarget.Web("http://example.org"),
            "https://youtu.be/abcdefghij2" to TextTarget.Watch(video, null),
            "https://www.youtube.com/watch?v=abcdefghijk&t=1m30s" to TextTarget.Watch(id, 90),
            "https://youtu.be/abcdefghijk?t=95" to TextTarget.Watch(id, 95),
            "https://www.youtube.com/watch?v=abcdefghij2&list=$list" to TextTarget.Watch(video, null, list),
            "https://www.youtube.com/playlist?list=$list" to TextTarget.Web("https://www.youtube.com/playlist?list=$list"),
            // Only the address says that this is a Short.
            "https://www.youtube.com/shorts/abcdefghij2" to TextTarget.Web("https://www.youtube.com/shorts/abcdefghij2"),
            "https://www.youtube.com/@Space" to TextTarget.Author(space),
            "https://www.youtube.com/@orbit" to TextTarget.Web("https://www.youtube.com/@orbit"),
        ), links("""(https://example.org/a_(b)?t=1:07), http://example.org. «https://youtu.be/abcdefghij2»
            https://www.youtube.com/watch?v=abcdefghijk&t=1m30s https://youtu.be/abcdefghijk?t=95
            https://www.youtube.com/watch?v=abcdefghij2&list=$list https://www.youtube.com/playlist?list=$list
            https://www.youtube.com/shorts/abcdefghij2; https://www.youtube.com/@Space! https://www.youtube.com/@orbit"""))
    }

    // The blank characters are no spaces, so the viewer would see only the first address.
    @Test
    fun leavesDisguisedAddressesAsText() {
        assertEquals(emptyList(), links("https://bank.example${"\u2800".repeat(20)}@other.example/x https://user:pw@other.example " +
            "https://bank.example\u3164\u3164.other.example https://!!!!"))
        assertEquals(listOf("https://пример.рф/путь"), links("https://пример.рф/путь").map { it.first })
    }

    // Returning to a video within half an hour asks for no new response, and the translation came back.
    @Test
    fun aRefusedVideoKeepsTheDescriptionOfTheOneBefore() {
        val other = VideoId("abcdefghij2")
        val answers = PlayerAnswers()
        answers.put(id, """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"${id.value}","shortDescription":"Орбита"}}""")
        answers.put(other, """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"For members"}}""")
        assertEquals("Орбита", answers[id]?.description?.text)
        assertEquals("For members", answers[other]?.refusal)
        answers.put(other, null)
        assertNull(answers[other])
    }

    // Many names in a description belong to other sites. YouTube marks its own.
    @Test
    fun linksOnlyMentionsThatYouTubeKnows() {
        assertEquals(listOf<Pair<String, TextTarget>>("@space" to TextTarget.Author(space)),
            links("With @space. Instagram: @orbit, mail me@space or @spaceship #space example.org"))
    }

    @Test
    fun readsTheDescriptionOfTheRightVideo() {
        fun body(id: String, text: String) = """{"videoDetails":{"videoId":"$id","lengthSeconds":"100","shortDescription":"$text"}}"""
        assertEquals(Description("Орбита", 100), parseDescription(body(id.value, "Орбита"), id))
        assertNull(parseDescription(body(id.value, ""), id))
        assertNull(parseDescription(body("abcdefghij2", "Other"), id))
        assertNull(parseDescription("""{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}""", id))
    }
}
