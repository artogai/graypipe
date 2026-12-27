package io.github.artogai.graypipe

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.artogai.graypipe.core.VideoId
import io.github.artogai.graypipe.core.YouTubeLink

// GrayPipe claims YouTube links itself and would get them back, so both name who opens them.

internal fun Context.openInBrowser(url: String) {
    val view = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    view.selector = Intent(Intent.ACTION_VIEW, Uri.fromParts("http", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
    runCatching { startActivity(view) }
}

/** The YouTube app, or the browser without it. */
internal fun Context.openInYouTube(video: VideoId) {
    val url = YouTubeLink.publicUrl(video)
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage("com.google.android.youtube"))
    } catch (_: ActivityNotFoundException) {
        openInBrowser(url)
    }
}
