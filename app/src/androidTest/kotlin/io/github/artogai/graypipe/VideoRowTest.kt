package io.github.artogai.graypipe

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import io.github.artogai.graypipe.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class VideoRowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    // Views and age are longer in some languages. They wrap, and the title gives way, so rows keep their height.
    @Test fun longViewsAndAgeFit() {
        val title = "A long title that takes all three lines of a row and then goes on for a few more words after that"
        val details = listOf("35K · 1h ago", "169 тыс. просмотров · 8 часов назад", "288 тыс. · Трансляция закончилась 5 ч назад")
        ui.runOnUiThread {
            ui.activity.setContent {
                VideoListWidth(true) { width ->
                    Column {
                        details.forEachIndexed { i, it ->
                            VideoRow(SearchVideo(VideoId("orbit00000$i"), title, null, "Orbit $i", null, "1:05:50", false, it), width, {}, {})
                        }
                    }
                }
            }
        }
        for (it in details) {
            val layout = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(it, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layout)
            assertFalse(it, layout.single().run { isLineEllipsized(lineCount - 1) })
        }
        val tops = List(3) { ui.onNodeWithText("Orbit $it").fetchSemanticsNode().boundsInRoot }
        assertEquals(tops[1].top - tops[0].top, tops[2].top - tops[1].top, 1f)
    }
}
