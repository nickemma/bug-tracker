package com.nickemma.bugtracker.core.sync

import com.nickemma.bugtracker.core.domain.AppError
import com.nickemma.bugtracker.core.domain.Issue
import com.nickemma.bugtracker.core.domain.Outcome
import com.nickemma.bugtracker.core.domain.RemoteIssue
import com.nickemma.bugtracker.core.domain.SyncState
import com.nickemma.bugtracker.core.port.IssueLocalStore
import com.nickemma.bugtracker.core.port.IssueRemoteSource

data class SyncFailure(val issueId: String?, val error: AppError)

data class SyncReport(
    val pushed: Int,
    val deleted: Int,
    val pulled: Int,
    val failures: List<SyncFailure>,
) {
    /** The worker asks WorkManager for a retry with backoff when this is true. */
    val shouldRetry: Boolean get() = failures.any { it.error.retryable }
}

/**
 * Two-way sync in two phases:
 * 1. Push: send every pending local change (PUT for create/update, DELETE for tombstones).
 * 2. Pull: fetch server changes since the last revision seen and merge them.
 *
 * Conflicts use last-write-wins on updatedAt. All local writes are
 * conditional, so an edit made while a request is in flight is never lost;
 * it stays pending and goes out on the next run.
 */
class SyncEngine(
    private val store: IssueLocalStore,
    private val remote: IssueRemoteSource,
) {
    suspend fun sync(): SyncReport {
        val failures = mutableListOf<SyncFailure>()
        var pushed = 0
        var deleted = 0

        for (issue in store.pendingChanges()) {
            val outcome = when (issue.syncState) {
                SyncState.PENDING_UPSERT -> remote.upsert(issue)
                SyncState.PENDING_DELETE -> remote.delete(issue)
                SyncState.SYNCED -> continue
            }
            when (outcome) {
                is Outcome.Success -> {
                    adopt(issue, outcome.value)
                    if (issue.syncState == SyncState.PENDING_DELETE) deleted++ else pushed++
                }

                is Outcome.Failure -> {
                    failures += SyncFailure(issue.id, outcome.error)
                    if (!outcome.error.retryable) {
                        store.markRejected(issue.id, issue.updatedAt, describe(outcome.error))
                    }
                    // Without a connection every later request would fail too.
                    if (outcome.error == AppError.Network) {
                        return SyncReport(pushed, deleted, pulled = 0, failures = failures)
                    }
                }
            }
        }

        return when (val pull = pull()) {
            is Outcome.Success -> SyncReport(pushed, deleted, pull.value, failures)
            is Outcome.Failure -> SyncReport(pushed, deleted, 0, failures + SyncFailure(null, pull.error))
        }
    }

    /**
     * Store the copy the server kept. Usually that is what was sent; if the
     * server held a newer edit or a newer deletion, that one wins locally too.
     * Conditional on [sent].updatedAt so an edit made meanwhile is not lost.
     */
    private suspend fun adopt(sent: Issue, kept: RemoteIssue) {
        if (kept.deleted) {
            store.deleteIfUnchanged(sent.id, sent.updatedAt)
        } else {
            store.replaceIfUnchanged(sent.updatedAt, kept.toSyncedIssue())
        }
    }

    private suspend fun pull(): Outcome<Int> {
        val since = store.lastPulledRevision()
        val changes = when (val result = remote.fetchChanges(since)) {
            is Outcome.Success -> result.value
            is Outcome.Failure -> return result
        }
        val applied = store.inTransaction {
            var count = 0
            for (change in changes.issues) {
                if (merge(change)) count++
            }
            store.saveLastPulledRevision(changes.latestRevision)
            count
        }
        return Outcome.Success(applied)
    }

    /** Returns true when the local store changed. */
    private suspend fun merge(change: RemoteIssue): Boolean {
        val local = store.findById(change.id)

        // A pending local change that is newer wins; it will be pushed next run.
        if (local != null && local.syncState != SyncState.SYNCED && local.updatedAt >= change.updatedAt) {
            return false
        }
        return when {
            change.deleted && local == null -> false
            change.deleted -> {
                store.deletePermanently(change.id)
                true
            }
            else -> {
                store.upsert(change.toSyncedIssue())
                true
            }
        }
    }

    private fun describe(error: AppError): String = when (error) {
        is AppError.Rejected -> "Server rejected the change (${error.code}): ${error.reason}"
        is AppError.Invalid -> error.errors.joinToString()
        is AppError.Unexpected -> "Unexpected error: ${error.reason}"
        is AppError.Server -> "Server error ${error.code}"
        AppError.Network -> "No connection"
        AppError.NotFound -> "Not found"
    }
}
