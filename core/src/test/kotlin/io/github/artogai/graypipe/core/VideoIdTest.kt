package io.github.artogai.graypipe.core

import kotlin.test.Test
import kotlin.test.assertFailsWith

class VideoIdTest {
    @Test
    fun rejectsBlankIds() {
        assertFailsWith<IllegalArgumentException> { VideoId("   ") }
    }
}
