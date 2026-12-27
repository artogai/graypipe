package io.github.artogai.graypipe

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.artogai.graypipe.core.VideoId
import io.github.artogai.graypipe.core.YouTubeLink

// GrayPipe claims YouTube links itself and would get them back, so both name who opens them.

/**
 * YouTube redirects phones from the other hosts to m.youtube.com. A browser looks for an app again at a redirect
 * and hands the link back to GrayPipe, so start at the last address.
 */
internal fun Context.openInBrowser(url: String) {
    val view = Intent(Intent.ACTION_VIEW, Uri.parse(url.replaceFirst("://www.youtube.com/", "://m.youtube.com/")))
    view.selector = Intent(Intent.ACTION_VIEW, Uri.fromParts("http", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
    runCatching { startActivity(view) }
}

/** The YouTube app, or the browser without it. */
internal fun Context.openInYouTube(video: VideoId) {
    val url = YouTubeLink.publicUrl(video)
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage("com.google.android.youtube"))
    } catch (_: ActivityNotFoundException) {
        openInBrowser("https://www.youtube.com/watch?v=${video.value}")
    }
}
