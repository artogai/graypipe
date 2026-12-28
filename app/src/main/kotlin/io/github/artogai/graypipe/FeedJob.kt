package io.github.artogai.graypipe

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/**
 * Keeps a running refresh alive when the user switches apps. Unlike a foreground service, a job needs no notification.
 * It never starts a refresh itself.
 */
class FeedJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            graph.subscriptions.progress.first { it == null }
            jobFinished(params, false)
        }
        return true
    }

    /**
     * Android ran out of patience or the connection is gone. A hidden refresh ends, and the next start of the app checks
     * what is left. A visible one goes on and gets a new job when the app is hidden.
     */
    override fun onStopJob(params: JobParameters): Boolean {
        scope.coroutineContext.cancelChildren()
        graph.subscriptions.stopHiddenRefresh()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ID = 1

        /** Schedules a job only if there is none. A second one would stop the first. */
        fun keep(context: Context) {
            if (context.getSystemService(JobScheduler::class.java).getPendingJob(ID) == null) schedule(context)
        }

        fun schedule(context: Context) {
            context.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(ID, ComponentName(context, FeedJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
        }
    }
}
