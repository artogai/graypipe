package io.github.artogai.graypipe.core

@JvmInline
value class VideoId(val value: String) {
    init {
        require(value.isNotBlank()) { "Video ID must not be blank" }
    }
}
