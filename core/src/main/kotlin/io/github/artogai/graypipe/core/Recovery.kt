package io.github.artogai.graypipe.core

import kotlin.random.Random

enum class PlaybackProblem {
    RATE_LIMIT, ATTESTATION, OFFLINE, CONNECTION, SERVER, ACCESS, MISSING, STALLED, PLAYLIST, DECODER, FORMAT, OTHER
}

fun classifyHttp(status: Int?): PlaybackProblem? = when (status) {
    429 -> PlaybackProblem.RATE_LIMIT
    403, 410 -> PlaybackProblem.ACCESS
    404 -> PlaybackProblem.MISSING
    408 -> PlaybackProblem.CONNECTION
    in 500..599 -> PlaybackProblem.SERVER
    else -> null
}

sealed interface Recovery {
    data object Stop : Recovery
    data object WaitForNetwork : Recovery
    data class Retry(val delayMs: Long) : Recovery
    data class Resolve(val profile: ProfileId) : Recovery
}

/** One budget per video. Replacing an Android player must not reset this budget. */
class RecoveryBudget(private val jitter: () -> Long = { Random.nextLong(251) }) {
    private var retries = 0
    private var lastRetry = Long.MIN_VALUE

    fun decide(
        problem: PlaybackProblem,
        source: Extraction.Source,
        profiles: List<ProfileId>,
        refreshed: ProfileId?,
        expired: Boolean,
        nowMs: Long,
        alternateAudio: Boolean = false,
    ): Recovery {
        val index = profiles.indexOf(source.profile)
        if (index < 0 || problem == PlaybackProblem.RATE_LIMIT || problem == PlaybackProblem.ATTESTATION) return Recovery.Stop
        if (problem == PlaybackProblem.OFFLINE) return Recovery.WaitForNetwork
        val transport = problem == PlaybackProblem.CONNECTION || problem == PlaybackProblem.SERVER
        if (transport && !expired) {
            if (lastRetry != Long.MIN_VALUE && nowMs - lastRetry >= 120_000) retries = 0
            if (retries < 2) {
                lastRetry = nowMs
                return Recovery.Retry((1000L shl retries++) + jitter())
            }
            if (problem == PlaybackProblem.CONNECTION) return Recovery.Stop
        }
        val refreshable = expired || problem == PlaybackProblem.ACCESS ||
            problem == PlaybackProblem.MISSING || problem == PlaybackProblem.PLAYLIST ||
            (problem == PlaybackProblem.STALLED && (source is Extraction.Hls || source is Extraction.Segmented))
        // A fresh Direct link failed again on every access failure in phone logs, while HLS played.
        // Expired links and dub links still get their refresh.
        val next = profiles.getOrNull(index + 1)
        if (problem == PlaybackProblem.ACCESS && source is Extraction.Direct && !expired && !alternateAudio && next != null) {
            return Recovery.Resolve(next)
        }
        if (refreshable && refreshed != source.profile) return Recovery.Resolve(source.profile)
        if (!refreshable && problem == PlaybackProblem.OTHER) return Recovery.Stop
        return profiles.getOrNull(index + 1)?.let { Recovery.Resolve(it) } ?: Recovery.Stop
    }
}

/** A confirmed access failure moves a profile behind the others for ten minutes. */
class ProfileHistory {
    private val demoted = mutableMapOf<ProfileId, Long>()

    fun failed(profile: ProfileId, nowMs: Long) {
        demoted[profile] = nowMs + 600_000
    }

    fun order(profiles: List<ProfileId>, nowMs: Long): List<ProfileId> {
        demoted.entries.removeAll { it.value <= nowMs }
        return profiles.sortedBy { it in demoted }
    }
}
