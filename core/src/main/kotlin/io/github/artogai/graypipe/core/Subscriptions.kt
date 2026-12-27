package io.github.artogai.graypipe.core

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

const val MINUTE = 60_000L
const val DAY = 1440 * MINUTE
const val FEED_RETENTION = 180 * DAY

data class Subscription(
    val channel: Channel,
    val generation: Long,
    val checked: Long = 0,
    val next: Long = 0,
    val failures: Int = 0,
    val latest: Long = 0,
    val reconciled: Long = 0,
) {
    fun due(now: Long, manual: Boolean): Boolean {
        if (now >= next) return true
        if (!manual || failures != 0) return false
        val minutes = when ((next - checked) / MINUTE) {
            15L -> 5
            30L -> 10
            60L -> 15
            240L -> 30
            else -> 60
        }
        return now >= checked + minutes * MINUTE
    }
}

/** [exact] tells whether the time is Atom's. [fromTab] tells whether a channel tab gave the title. */
data class Publication(
    val video: SearchVideo, val published: Long, val exact: Boolean = true, val fromTab: Boolean = true,
)

private val exactViews = Regex("""^(\d+) views""")

/**
 * Writes an exact count from Atom as YouTube's lists do: "385123 views" becomes "385K views" or
 * "385 тыс. просмотров", always rounded down.
 */
fun shortViews(detail: String, russian: Boolean = false) = exactViews.replace(detail) { match ->
    val count = match.groupValues[1].toLongOrNull() ?: return@replace match.value
    val (unit, mark) = when {
        count >= 1_000_000_000 -> 1_000_000_000L to if (russian) " млрд" else "B"
        count >= 1_000_000 -> 1_000_000L to if (russian) " млн" else "M"
        count >= 1_000 -> 1_000L to if (russian) " тыс." else "K"
        else -> 1L to ""
    }
    val whole = count / unit
    val tenth = count % unit * 10 / unit
    val number = if (whole < 10 && tenth > 0) "$whole${if (russian) ',' else '.'}$tenth" else "$whole"
    val word = when {
        !russian -> "views"
        unit > 1 || count % 100 in 11..14 -> "просмотров"
        count % 10 == 1L -> "просмотр"
        count % 10 in 2..4 -> "просмотра"
        else -> "просмотров"
    }
    "$number$mark $word"
}

/** Whether the Atom feed contributed. Only diagnostics read it. */
enum class AtomStatus { OK, MISSING, REJECTED }

data class ChannelUpdate(
    val channel: Channel,
    val videos: List<Publication>,
    val reconciled: Boolean,
    val atom: AtomStatus = AtomStatus.OK,
    /** Videos to drop from the feed, such as scheduled streams and videos for members that an earlier version saved. */
    val withdrawn: List<VideoId> = emptyList(),
    /** Some new entries could not be confirmed because a tab failed. Ask again soon. */
    val partial: Boolean = false,
    // Only diagnostics read the rest: which tabs were asked and what became of new Atom entries.
    val tabs: Set<ChannelTab> = emptySet(),
    val new: Int = 0,
    val added: Int = 0,
    val upcoming: Int = 0,
)

interface SubscriptionStore {
    val channels: Flow<List<Subscription>>
    val videos: Flow<List<Publication>>
    suspend fun follow(channels: List<Channel>): Int
    suspend fun unfollow(id: String)
    /** Saved videos that a channel tab has confirmed. Only a tab gives a duration; Atom has none. */
    suspend fun confirmed(channelId: String): Set<VideoId>
    suspend fun save(subscription: Subscription, update: ChannelUpdate?)
    suspend fun prune(before: Long)
}

fun interface ChannelSource {
    // Keep the last deadline available even after a short cooldown expires mid-batch.
    fun rateLimitUntil(): Long = 0
    suspend fun load(subscription: Subscription, seed: List<SearchVideo>, confirmed: Set<VideoId>): ChannelUpdate
}

internal fun interval(times: List<Long>, now: Long): Long {
    val sorted = times.distinct().sortedDescending()
    val age = now - (sorted.firstOrNull() ?: 0)
    val gap = if (sorted.size < 2) DAY else (sorted.first() - sorted.last()) / (sorted.size - 1)
    return when {
        sorted.isEmpty() || age > 90 * DAY -> DAY
        age > 30 * DAY -> DAY / 2
        age > 7 * DAY || gap > 7 * DAY -> 240 * MINUTE
        age > 2 * DAY || gap > DAY -> 60 * MINUTE
        gap >= DAY / 2 -> 30 * MINUTE
        else -> 15 * MINUTE
    }
}

data class RefreshState(val done: Int, val total: Int, val errors: Int = 0)

// All entry points share one coordinator. A second gesture never enqueues another pass.
class SubscriptionRefresh(
    private val store: SubscriptionStore,
    private val source: ChannelSource,
    private val clock: () -> Long = System::currentTimeMillis,
    private val parallelism: Int = 3,
    private val log: (LogLevel, String) -> Unit = { level, line -> Diagnostics.log(level, "feed", line) },
) {
    private val gate = Mutex()
    private var retryAfter = 0L
    private val progress = MutableStateFlow<RefreshState?>(null)
    val state = progress.asStateFlow()

    suspend fun refresh(manual: Boolean = false, seeds: Map<String, List<SearchVideo>> = emptyMap()) {
        if (!gate.tryLock()) return
        var summary: PassSummary? = null
        val job = LogLabel.job('f')
        try {
            val start = clock()
            val initialLimit = source.rateLimitUntil()
            if (start < maxOf(retryAfter, initialLimit)) return
            store.prune(start - FEED_RETENTION)
            val following = seeds.isNotEmpty()
            val pending = store.channels.first().filter {
                if (following) it.channel.id in seeds && it.checked == 0L && it.due(start, false)
                else it.due(start, manual)
            }
                // Prefer new and frequently publishing channels. Preserve oldest-first order
                // for checks overdue by a day so interrupted batches cannot starve quiet channels.
                .sortedWith(compareBy<Subscription> {
                    when {
                        it.next == 0L || it.next <= start - DAY -> 0L
                        it.failures > 0 -> DAY
                        else -> it.next - it.checked
                    }
                }.thenBy { it.next })
                .take(if (manual || following) Int.MAX_VALUE else 100)
            if (pending.isEmpty()) return
            progress.value = RefreshState(0, pending.size)
            log(LogLevel.INFO, "$job start manual=$manual channels=${pending.size}")
            val pass = PassSummary(start).also { summary = it }
            val lock = Mutex()
            var consecutive = 0
            var stop: SearchFailure? = null
            val queue = pending.withIndex().iterator()
            coroutineScope {
                repeat(parallelism.coerceIn(1, 3).coerceAtMost(pending.size)) {
                    launch {
                        while (isActive) {
                            val (number, sub) = lock.withLock {
                                if (stop != null || !queue.hasNext() || source.rateLimitUntil() > initialLimit) null
                                else queue.next()
                            } ?: break
                            // The number identifies the channel within this pass only.
                            val outcome = withContext(LogLabel("$job ch=${number + 1}")) {
                                checkChannel(sub, seeds[sub.channel.id].orEmpty())
                            }
                            val failure = outcome as? SearchFailure
                            lock.withLock {
                                pass.add(outcome)
                                val p = checkNotNull(progress.value)
                                progress.value = p.copy(done = p.done + 1,
                                    errors = p.errors + if (failure == null) 0 else 1)
                                consecutive = if (failure == null) 0 else consecutive + 1
                                if (failure != null && (failure.problem == SearchProblem.RATE_LIMIT || consecutive >= 6)) {
                                    stop = failure
                                    if (source.rateLimitUntil() <= initialLimit) retryAfter = clock() + MINUTE
                                }
                            }
                        }
                    }
                }
            }
            // Let in-flight responses reach storage before ending the pass.
            if (source.rateLimitUntil() > initialLimit) {
                pass.stop = "RATE_LIMIT"
                throw SearchFailure(SearchProblem.RATE_LIMIT)
            }
            stop?.let {
                pass.stop = if (it.problem == SearchProblem.RATE_LIMIT) "RATE_LIMIT" else "FAILURES"
                throw it
            }
        } catch (e: CancellationException) {
            summary?.stop = "CANCELLED"
            throw e
        } finally {
            summary?.let { log(it.level, "$job ${it.line(clock())}") }
            progress.value = null
            gate.unlock()
        }
    }

    /** Returns the saved update or the failure. */
    private suspend fun checkChannel(sub: Subscription, seed: List<SearchVideo>): Any {
        val confirmed = store.confirmed(sub.channel.id)
        val result = try {
            source.load(sub, seed, confirmed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e !is SearchFailure) Diagnostics.warnOnce("feed", "Unexpected channel error", e)
            val failure = e as? SearchFailure ?: SearchFailure(SearchProblem.FORMAT)
            if (failure.problem != SearchProblem.RATE_LIMIT) backOff(sub)
            log(LogLevel.WARN, labelled("failed=${failure.problem}" +
                if (failure.problem == SearchProblem.RATE_LIMIT) "" else " retryInMin=${retryDelay(sub.failures) / MINUTE}"))
            return failure
        }
        val now = clock()
        val times = result.videos.map { it.published }
        val latest = maxOf(sub.latest, times.maxOrNull() ?: 0)
        // A rate limit is not the channel's failure: leave it due for the pass after the pause.
        val limited = source.rateLimitUntil() > now
        val next = now + if (!result.partial) interval(times + listOfNotNull(latest.takeIf { it > 0 }), now)
            else if (limited) 0 else retryDelay(sub.failures)
        describe(result, (next - now) / MINUTE)?.let {
            log(if (result.partial || result.atom != AtomStatus.OK) LogLevel.WARN else LogLevel.INFO, labelled(it))
        }
        try {
            store.save(sub.copy(
                checked = now, latest = latest,
                failures = if (!result.partial) 0 else if (limited) sub.failures else sub.failures + 1,
                next = next,
                reconciled = if (result.reconciled) now else sub.reconciled,
            ), result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A result the store rejects must not block this channel on every later pass.
            // A store that cannot record the failure either surfaces the original error.
            try { backOff(sub) } catch (_: Exception) { throw e }
            Diagnostics.warnOnce("feed", "Store rejected a channel update", e)
            return SearchFailure(SearchProblem.FORMAT)
        }
        return result
    }

    /** A line only for a channel where something happened. Most have a readable feed and nothing new. */
    private fun describe(update: ChannelUpdate, nextInMin: Long): String? {
        if (update.new == 0 && !update.partial && update.atom == AtomStatus.OK) return null
        return buildString {
            append("new=").append(update.new).append(" added=").append(update.added)
            append(" upcoming=").append(update.upcoming)
            val rest = update.new - update.added - update.upcoming
            if (rest > 0) append(if (update.partial) " waiting=" else " unlisted=").append(rest)
            if (update.atom != AtomStatus.OK) append(" atom=").append(update.atom)
            if (update.partial) append(" partial retryInMin=").append(nextInMin)
        }
    }

    private suspend fun backOff(sub: Subscription) {
        store.save(sub.copy(failures = sub.failures + 1, next = clock() + retryDelay(sub.failures)), null)
    }

    private fun retryDelay(failures: Int) = (5L shl failures.coerceAtMost(6)) * MINUTE
}

/** Counts for one refresh pass, logged as its last line without channel identities. */
private class PassSummary(private val start: Long) {
    private var ok = 0
    private val tabs = mutableMapOf<ChannelTab, Int>()
    private var partial = 0
    private val atom = mutableMapOf<AtomStatus, Int>()
    private val failed = sortedMapOf<SearchProblem, Int>()
    var stop: String? = null

    fun add(outcome: Any) {
        if (outcome is SearchFailure) failed.merge(outcome.problem, 1, Int::plus)
        else if (outcome is ChannelUpdate) {
            if (outcome.partial) partial++ else ok++
            outcome.tabs.forEach { tabs.merge(it, 1, Int::plus) }
            atom.merge(outcome.atom, 1, Int::plus)
        }
    }

    // Closing the app cancels a pass, so that is no problem.
    val level get() = if (failed.isEmpty() && partial == 0 && atom.keys.all { it == AtomStatus.OK } &&
        (stop == null || stop == "CANCELLED")) LogLevel.INFO else LogLevel.WARN

    fun line(now: Long) = buildString {
        append("done ok=").append(ok).append(" partial=").append(partial).append(" failed=").append(failed.values.sum())
        failed.forEach { (problem, count) -> append(' ').append(problem).append('=').append(count) }
        append(" atom=").append(atom[AtomStatus.OK] ?: 0)
        append(" rejected=").append(atom[AtomStatus.REJECTED] ?: 0)
        append(" missing=").append(atom[AtomStatus.MISSING] ?: 0)
        append(" videosTab=").append(tabs[ChannelTab.VIDEOS] ?: 0)
        append(" liveTab=").append(tabs[ChannelTab.LIVE] ?: 0)
        stop?.let { append(" stop=").append(it) }
        append(" ms=").append(now - start)
    }
}
