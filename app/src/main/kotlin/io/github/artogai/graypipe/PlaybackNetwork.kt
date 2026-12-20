package io.github.artogai.graypipe

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistTracker
import io.github.artogai.graypipe.core.NetworkMonitor
import io.github.artogai.graypipe.core.PlaybackProblem
import io.github.artogai.graypipe.core.classifyHttp
import io.github.artogai.graypipe.core.SegmentFailure
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal class AndroidNetwork(private val manager: ConnectivityManager) : NetworkMonitor {
    override fun online() = manager.online()
    override fun current(): Any? = manager.activeNetwork
    override suspend fun awaitConnection() = manager.awaitConnection()
}

internal fun ConnectivityManager.online(): Boolean =
    getNetworkCapabilities(activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

/** Subscribe only after losing the default network. Closing the video cancels the callback. */
internal suspend fun ConnectivityManager.awaitConnection(): Boolean = withTimeoutOrNull(60_000) {
    val changes = callbackFlow<Network?> {
        val observer = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) { trySend(null) }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) trySend(network)
            }
        }
        registerDefaultNetworkCallback(observer)
        awaitClose { unregisterNetworkCallback(observer) }
    }
    changes.first { candidate ->
        if (candidate == null) return@first false
        // Android may briefly make cellular the default while reconnecting Wi-Fi.
        delay(1200)
        candidate == activeNetwork && online()
    }
    true
} ?: false

@UnstableApi
internal fun PlaybackException.problem(): PlaybackProblem {
    generateSequence(cause) { it.cause }.filterIsInstance<SegmentFailure>().firstOrNull()?.let { return it.problem }
    classifyHttp(httpStatus())?.let { return it }
    if (generateSequence(cause) { it.cause }.any {
            it is HlsPlaylistTracker.PlaylistStuckException || it is HlsPlaylistTracker.PlaylistResetException
        }) return PlaybackProblem.PLAYLIST
    return when (errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_TIMEOUT -> PlaybackProblem.CONNECTION
        PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> PlaybackProblem.PLAYLIST
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> PlaybackProblem.DECODER
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> PlaybackProblem.FORMAT
        else -> PlaybackProblem.OTHER
    }
}
