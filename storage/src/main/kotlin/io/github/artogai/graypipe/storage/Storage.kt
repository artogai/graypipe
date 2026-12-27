package io.github.artogai.graypipe.storage

import androidx.room3.*
import io.github.artogai.graypipe.core.*
import kotlinx.coroutines.flow.*

@Entity(tableName = "channels")
data class Creator(@PrimaryKey val id: String, val name: String, val image: String?, val detail: String?) {
    fun model() = Channel(id, name, image, detail)
}

@Entity(tableName = "subscriptions", indices = [Index(value = ["creator"], unique = true)],
    foreignKeys = [ForeignKey(entity = Creator::class, parentColumns = ["id"], childColumns = ["creator"], onDelete = ForeignKey.CASCADE)])
data class Following(
    @PrimaryKey(autoGenerate = true) val generation: Long = 0,
    val creator: String, val added: Long,
    val checked: Long = 0, val next: Long = 0, val failures: Int = 0,
    val latest: Long = 0, val reconciled: Long = 0,
)

// A collaboration can appear on several followed channels. Each channel keeps its own copy,
// so unfollowing one of them leaves the others intact.
@Entity(tableName = "videos", primaryKeys = ["videoId", "creator"], indices = [Index("creator"), Index("published", "videoId")],
    foreignKeys = [ForeignKey(entity = Creator::class, parentColumns = ["id"], childColumns = ["creator"], onDelete = ForeignKey.CASCADE)])
data class Upload(
    val videoId: String, val creator: String, val title: String, val thumbnail: String?,
    val duration: String?, val detailText: String?, val live: Boolean, val published: Long, val exact: Boolean,
)

data class SubscriptionRow(@Embedded val author: Creator, @Embedded val sub: Following)
data class UploadRow(@Embedded val author: Creator, @Embedded val upload: Upload)

@Dao
interface FeedDao {
    @Query("SELECT * FROM channels JOIN subscriptions ON id = creator ORDER BY name COLLATE NOCASE, id")
    fun subscriptions(): Flow<List<SubscriptionRow>>

    // Show each video once. Prefer an exact timestamp, then the first channel by ID.
    @Query("""SELECT * FROM videos AS v JOIN channels ON v.creator = id WHERE NOT EXISTS (
        SELECT 1 FROM videos AS o WHERE o.videoId = v.videoId AND (o.exact > v.exact OR (o.exact = v.exact AND o.creator < v.creator))
    ) ORDER BY v.published DESC, v.videoId DESC""")
    fun feed(): Flow<List<UploadRow>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertChannels(rows: List<Creator>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFollowing(rows: List<Following>): List<Long>

    @Query("DELETE FROM channels WHERE id = :id")
    suspend fun remove(id: String)

    @Query("SELECT * FROM subscriptions WHERE generation = :generation")
    suspend fun current(generation: Long): Following?

    @Update suspend fun update(row: Following)
    @Update suspend fun rename(row: Creator)

    @Query("SELECT * FROM videos WHERE creator = :id AND videoId IN (:ids)")
    suspend fun existing(id: String, ids: List<String>): List<Upload>

    @Query("SELECT videoId FROM videos WHERE creator = :id AND duration IS NOT NULL")
    suspend fun confirmed(id: String): List<String>

    @Upsert suspend fun save(rows: List<Upload>)

    @Query("DELETE FROM videos WHERE creator = :id AND videoId IN (:ids)")
    suspend fun forget(id: String, ids: List<String>)

    // Earlier versions saved scheduled streams from Atom: no views, no duration and not live.
    // Confirmed uploads come from the Videos tab with a duration, so this removes only the leftovers.
    @Query("""DELETE FROM videos WHERE published < :before
        OR (detailText = '0 views' AND duration IS NULL AND NOT live)""")
    suspend fun prune(before: Long)
}

@Database(entities = [Creator::class, Following::class, Upload::class], version = 1)
abstract class SubscriptionDatabase : RoomDatabase() {
    abstract fun feedDao(): FeedDao
}

private fun Channel.row() = Creator(id, title, image, detail)

class RoomSubscriptions(private val db: SubscriptionDatabase) : SubscriptionStore {
    private val dao = db.feedDao()
    override val channels = dao.subscriptions().map { rows ->
        rows.map { (channel, s) ->
            Subscription(channel.model(), s.generation, s.checked, s.next, s.failures, s.latest, s.reconciled)
        }
    }
    override val videos = dao.feed().map { rows ->
        rows.map { (channel, v) ->
            Publication(SearchVideo(VideoId(v.videoId), v.title, v.thumbnail, channel.name, channel.model(),
                v.duration, v.live, v.detailText), v.published, v.exact)
        }
    }

    override suspend fun follow(channels: List<Channel>): Int = db.withWriteTransaction {
        val unique = channels.distinctBy { it.id }
        val added = System.currentTimeMillis()
        dao.insertChannels(unique.map { it.row() })
        dao.insertFollowing(unique.map { Following(creator = it.id, added = added) }).count { it != -1L }
    }

    override suspend fun unfollow(id: String) = dao.remove(id)
    override suspend fun prune(before: Long) = dao.prune(before)
    override suspend fun confirmed(channelId: String) = dao.confirmed(channelId).map(::VideoId).toSet()

    override suspend fun save(subscription: Subscription, update: ChannelUpdate?) {
        db.withWriteTransaction {
            // Discard results from before an unsubscribe, including a rapid re-subscribe.
            val row = dao.current(subscription.generation) ?: return@withWriteTransaction
            require(row.creator == subscription.channel.id)
            if (update != null) {
                require(update.channel.id == row.creator)
                if (subscription.channel != update.channel) dao.rename(update.channel.row())
                val old = dao.existing(row.creator, update.videos.map { it.video.id.value }).associateBy { it.videoId }
                val changes = update.videos.mapNotNull { item ->
                    val v = item.video
                    val prior = old[v.id.value]
                    val time = if (item.exact) item.published else prior?.published ?: item.published
                    if (time < subscription.checked - FEED_RETENTION) return@mapNotNull null
                    Upload(v.id.value, row.creator, if (item.fromTab) v.title else prior?.title ?: v.title, prior?.thumbnail ?: v.image,
                        v.duration ?: prior?.duration, v.detail ?: prior?.detailText, v.live,
                        time, item.exact || prior?.exact == true).takeUnless { it == prior }
                }
                if (changes.isNotEmpty()) dao.save(changes)
                if (update.withdrawn.isNotEmpty()) dao.forget(row.creator, update.withdrawn.map { it.value })
            }
            dao.update(row.copy(checked = subscription.checked, next = subscription.next, failures = subscription.failures,
                latest = subscription.latest, reconciled = subscription.reconciled))
        }
    }
}
