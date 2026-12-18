package io.github.artogai.graypipe.youtube

import io.github.artogai.graypipe.core.VideoId
import kotlin.test.Test
import kotlin.test.assertNotEquals

class VideoIdentityTest {
    @Test
    fun videoIdsAreCaseSensitive() {
        assertNotEquals(VideoId("a1234567890"), VideoId("A1234567890"))
    }
}
