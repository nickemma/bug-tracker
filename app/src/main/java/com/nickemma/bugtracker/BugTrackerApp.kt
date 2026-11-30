package com.nickemma.bugtracker

import android.app.Application
import android.content.Context
import com.nickemma.bugtracker.core.IssueRepository
import com.nickemma.bugtracker.core.port.DraftStore
import com.nickemma.bugtracker.core.sync.SyncEngine
import com.nickemma.bugtracker.data.local.AppDatabase
import com.nickemma.bugtracker.data.local.RoomDraftStore
import com.nickemma.bugtracker.data.local.RoomIssueStore
import com.nickemma.bugtracker.data.remote.RetrofitIssueRemote
import com.nickemma.bugtracker.sync.WorkManagerSyncScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.util.UUID

class BugTrackerApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.scheduler.schedulePeriodicSync()
        container.scheduler.requestSync() // push anything left over from the last session
    }
}

/** Manual dependency injection: the one place where ports meet their adapters. */
class AppContainer(context: Context) {
    private val database = AppDatabase.build(context)

    /** Outlives any screen, so a draft save started in onPause still finishes. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val issueStore = RoomIssueStore(database)
    val draftStore: DraftStore = RoomDraftStore(database.draftDao())
    val scheduler = WorkManagerSyncScheduler(context)

    val repository = IssueRepository(
        store = issueStore,
        scheduler = scheduler,
        clock = { System.currentTimeMillis() },
        ids = { UUID.randomUUID().toString() },
    )

    val syncEngine = SyncEngine(
        store = issueStore,
        remote = RetrofitIssueRemote.create(BuildConfig.API_BASE_URL, logRequests = BuildConfig.DEBUG),
    )
}
