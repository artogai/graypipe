package io.github.artogai.graypipe

import android.app.*
import android.content.Intent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Keeps an existing refresh alive when the user switches apps. Never schedules work. */
class FeedService : Service() {
    private val model get() = (application as GrayPipeApp).subscriptions
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channel = "feed"
        val title = getString(R.string.refreshing_feed)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, title, NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_play).setContentTitle(title)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .build()
        startForeground(1002, notification)
        scope.launch {
            model.progress.first { it == null }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) = finishRefresh()
    override fun onTimeout(startId: Int, fgsType: Int) = finishRefresh()

    private fun finishRefresh() {
        model.cancelRefresh()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
