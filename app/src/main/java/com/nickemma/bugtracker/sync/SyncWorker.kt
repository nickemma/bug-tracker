package com.nickemma.bugtracker.sync

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.nickemma.bugtracker.BugTrackerApp
import com.nickemma.bugtracker.core.port.SyncScheduler
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Runs one sync. WorkManager persists the request, so it survives the app
 * closing and the device rebooting, and it only starts once there is a network.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val engine = (applicationContext as BugTrackerApp).container.syncEngine
        return try {
            val report = engine.sync()
            Log.i(TAG, "attempt ${runAttemptCount + 1}: $report")
            when {
                !report.shouldRetry -> Result.success()
                runAttemptCount + 1 < MAX_ATTEMPTS -> Result.retry() // exponential backoff
                else -> Result.failure() // data stays pending in Room; the next edit or periodic run tries again
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "sync crashed", e)
            if (runAttemptCount + 1 < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object {
        const val UNIQUE_NAME = "issue-sync"
        const val PERIODIC_NAME = "issue-sync-periodic"
        const val MAX_ATTEMPTS = 8
        private const val TAG = "SyncWorker"
    }
}

/** WorkManager adapter for the core SyncScheduler port. */
class WorkManagerSyncScheduler(context: Context) : SyncScheduler {
    private val workManager = WorkManager.getInstance(context)

    private val needsNetwork = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    override fun requestSync() {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(needsNetwork)
            // Starts at WorkManager's 10 s minimum and roughly doubles each retry, capped at 5 hours.
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .build()
        // APPEND_OR_REPLACE: a change made during a running sync queues one more run,
        // instead of being dropped (KEEP) or cancelling the run in progress (REPLACE).
        workManager.enqueueUniqueWork(SyncWorker.UNIQUE_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** Pulls other people's changes even when this user makes none. */
    fun schedulePeriodicSync() {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(needsNetwork)
            .build()
        workManager.enqueueUniquePeriodicWork(SyncWorker.PERIODIC_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}
