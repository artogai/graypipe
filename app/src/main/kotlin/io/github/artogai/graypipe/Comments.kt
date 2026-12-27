package io.github.artogai.graypipe

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.*

internal class CommentList(first: String, private val job: String, private val kind: String) {
    private val data = CommentThread(first)
    var comments by mutableStateOf(emptyList<Comment>())
    var more by mutableStateOf(true)
    var problem by mutableStateOf<SearchProblem?>(null)
    // As with result pages, a request outlives scrolling and leaving composition.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loading: Job? = null

    fun request(api: CommentProvider) {
        if (loading?.isActive == true) return
        if (comments.isEmpty() && problem == null) Diagnostics.info("page", "$job open $kind")
        loading = scope.launch(LogLabel(job)) {
            try {
                data.load(api)
                comments = data.comments
                more = data.next != null
            } catch (e: SearchFailure) {
                Diagnostics.error("page", "$job shown=error problem=${e.problem}")
                problem = e.problem
            }
        }
    }
}

/** Comments of one video: top-level comments and at most one open reply thread. */
internal class CommentsPanel(first: String) {
    private val job = LogLabel.job('p')
    val top = CommentList(first, job, "comments")
    fun replies(cursor: String) = CommentList(cursor, job, "replies")
    var thread by mutableStateOf<Pair<Comment, CommentList>?>(null)
    /** Where the comments were scrolled when a thread opened. */
    var returnTo = 0 to 0
    val shown get() = thread?.second ?: top
}

/** Recommended and Comments switch the list below the title and channel. The line slides as on channel tabs. */
@Composable
internal fun WatchTabs(available: Boolean, count: String?, comments: Boolean, select: (Boolean) -> Unit) {
    val line = MaterialTheme.colorScheme.onSurface
    val place by animateFloatAsState(if (comments) 1f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec())
    // Left edge and width of each tab. Only the choice is animated, so a late count does not move the line.
    val tabs = remember { mutableStateListOf(Offset.Zero, Offset.Zero) }
    fun Modifier.measured(index: Int) = onPlaced { tabs[index] = Offset(it.positionInParent().x, it.size.width.toFloat()) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).drawBehind {
        val (left, width) = lerp(tabs[0], tabs[1], place)
        drawRect(line, Offset(left, size.height - 2.dp.toPx()), Size(width, 2.dp.toPx()))
    }) {
        WatchTab(stringResource(R.string.recommended), null, !comments, Modifier.measured(0)) { select(false) }
        if (available) WatchTab(stringResource(R.string.comments), count, comments, Modifier.measured(1)) { select(true) }
    }
}

@Composable
private fun WatchTab(label: String, count: String?, selected: Boolean, modifier: Modifier, click: () -> Unit) {
    Row(modifier.heightIn(min = 48.dp).clickable(onClick = click)
        .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = if (selected) Color.White else Color.LightGray, style = MaterialTheme.typography.titleSmall)
        if (count != null) Text(count, Modifier.padding(start = 6.dp), color = Color.LightGray,
            style = MaterialTheme.typography.bodySmall)
    }
}

internal fun LazyListScope.commentItems(
    entry: CommentsEntry?, loaded: Boolean, panel: CommentsPanel?, follow: (CommentTarget) -> Unit,
    open: (Comment) -> Unit, close: () -> Unit,
) {
    // The first cursor arrives with the recommendations, after the first frame.
    if (panel == null) {
        item {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                if (!loaded) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                else Text(entry?.message ?: stringResource(R.string.no_comments), color = Color.LightGray)
            }
        }
        return
    }
    val thread = panel.thread
    if (thread != null) {
        item(key = "replies") {
            Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back)) }
                Text(stringResource(R.string.replies), style = MaterialTheme.typography.titleSmall)
            }
        }
        item(key = "parent") { CommentRow(thread.first, full = true, follow = follow, replies = null) }
        item { HorizontalDivider(Modifier.padding(start = 52.dp, top = 4.dp), color = Color.White.copy(alpha = .12f)) }
    }
    val list = panel.shown
    items(list.comments, key = { "comment:" + it.id }) { comment ->
        CommentRow(comment, full = false, follow = follow, replies = if (thread == null) open else null)
    }
    // The list keeps its place by the key of the first visible row. With one key for both, the spinner of an empty
    // list would hold that place when the comments arrive above it, and the list would open at its end.
    item(key = if (list.comments.isEmpty()) "comments-empty" else "comments-end") {
        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
            val problem = list.problem
            when {
                problem != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(when (problem) {
                        SearchProblem.RATE_LIMIT -> R.string.rate_limit
                        SearchProblem.NETWORK -> R.string.network_failure
                        SearchProblem.FORMAT -> R.string.search_failed
                    }))
                    TextButton(onClick = { list.problem = null }) { Text(stringResource(R.string.retry)) }
                }
                list.more -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                list.comments.isEmpty() -> Text(stringResource(R.string.no_comments), color = Color.LightGray)
            }
        }
    }
}

@Composable
private fun CommentRow(comment: Comment, full: Boolean, follow: (CommentTarget) -> Unit, replies: ((Comment) -> Unit)?) {
    var expanded by remember(comment.id) { mutableStateOf(full) }
    val gray = Color(0xFFB6B6BC)
    val author = comment.channel?.let { CommentTarget.Author(it) }
    Row(Modifier.fillMaxWidth().clickable(enabled = !full) { expanded = !expanded }.padding(start = 12.dp, end = 12.dp, top = 10.dp)) {
        val avatar = Modifier.size(32.dp).clip(CircleShape).clickable(enabled = author != null) { author?.let(follow) }
        val image = comment.channel?.image
        if (image != null) Thumbnail(image, avatar, false)
        else Box(avatar.background(Color.DarkGray), contentAlignment = Alignment.Center) {
            Text(comment.author.removePrefix("@").take(1), style = MaterialTheme.typography.labelSmall)
        }
        Column(Modifier.padding(start = 10.dp).weight(1f)) {
            if (comment.pinned) Text(stringResource(R.string.pinned), color = gray, style = MaterialTheme.typography.labelSmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                val name = Modifier.then(if (comment.byCreator) Modifier.clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF3F3F46)).padding(horizontal = 6.dp) else Modifier)
                Text(comment.author, name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = if (comment.byCreator) Color.White else gray, style = MaterialTheme.typography.labelMedium)
                comment.time?.let {
                    Text(" · $it", color = gray, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                }
            }
            Text(linked(comment, follow), Modifier.padding(top = 2.dp), maxLines = if (expanded) Int.MAX_VALUE else 4,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_like), stringResource(R.string.likes), Modifier.size(14.dp), tint = gray)
                comment.likes?.let { Text(it, Modifier.padding(start = 6.dp), color = gray, style = MaterialTheme.typography.labelMedium) }
                if (comment.hearted) Icon(painterResource(R.drawable.ic_heart), stringResource(R.string.hearted),
                    Modifier.padding(start = 14.dp).size(14.dp), tint = gray)
                val label = comment.replies
                if (replies != null && label != null && comment.repliesFrom != null) {
                    TextButton(onClick = { replies(comment) }, Modifier.padding(start = 8.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = gray)) { Text(label) }
                }
            }
        }
    }
}

@Composable
private fun linked(comment: Comment, follow: (CommentTarget) -> Unit): AnnotatedString {
    val style = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary))
    return buildAnnotatedString {
        append(comment.text)
        comment.links.forEach { link ->
            addLink(LinkAnnotation.Clickable(link.start.toString(), style) { follow(link.target) }, link.start, link.end)
        }
    }
}
