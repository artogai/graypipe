package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.Chapter
import kotlin.test.Test
import kotlin.test.assertEquals

class ChaptersTest {
    @Test
    fun readsAuthorChaptersInOrderOnceAndSkipsBadRows() {
        fun row(seconds: Int) = """{"macroMarkersListItemRenderer":{
            "title":{"runs":[{"text":"Part "},{"text":"$seconds"}]},
            "onTap":{"watchEndpoint":{"startTimeSeconds":$seconds}}}}"""
        val json = """{"engagementPanels":[{"engagementPanelSectionListRenderer":{
            "panelIdentifier":"engagement-panel-macro-markers-description-chapters",
            "content":{"macroMarkersListRenderer":{"contents":[
                ${row(23)}, {}, ${row(-1)}, ${row(0)}, ${row(23)}
            ]}}}}]}"""
        assertEquals(listOf(Chapter(0, "Part 0"), Chapter(23_000, "Part 23")), parseChapters(json))
    }

    @Test
    fun readsAutomaticMarkersWithMillisecondTimestamps() {
        val json = """{"playerOverlays":{"playerOverlayRenderer":{"decoratedPlayerBarRenderer":{
            "decoratedPlayerBarRenderer":{"playerBar":{"multiMarkersPlayerBarRenderer":{
                "markersMap":[{"key":"AUTO_CHAPTERS","value":{"chapters":[
                    {"chapterRenderer":{"title":{"simpleText":"Demo"},"timeRangeStartMillis":"12500"}}
                ]}}]
            }}}}}}}"""
        assertEquals(listOf(Chapter(12500, "Demo")), parseChapters(json))
        assertEquals(emptyList(), parseChapters("{}"))
    }
}
