package com.nickemma.bugtracker.core

import com.nickemma.bugtracker.core.domain.AppError
import com.nickemma.bugtracker.core.domain.Issue
import com.nickemma.bugtracker.core.domain.IssueInput
import com.nickemma.bugtracker.core.domain.Outcome
import com.nickemma.bugtracker.core.domain.SyncState
import com.nickemma.bugtracker.core.port.Clock
import com.nickemma.bugtracker.core.port.IdGenerator
import com.nickemma.bugtracker.core.port.IssueLocalStore
import com.nickemma.bugtracker.core.port.SyncScheduler

/**
 * Offline-first CRUD. Every write lands in the local store first, marked
 * pending, and then a background sync is requested. The UI never waits
 * on the network.
 */
class IssueRepository(
    private val store: IssueLocalStore,
    private val scheduler: SyncScheduler,
    private val clock: Clock,
    private val ids: IdGenerator,
) {
    suspend fun create(input: IssueInput): Outcome<Issue> {
        val errors = input.validate()
        if (errors.isNotEmpty()) return Outcome.Failure(AppError.Invalid(errors))

        val now = clock.now()
        val issue = Issue(
            id = ids.newId(),
            title = input.title.trim(),
            description = input.description.trim(),
            priority = input.priority,
            status = input.status,
            createdAt = now,
            updatedAt = now,
            syncState = SyncState.PENDING_UPSERT,
        )
        store.upsert(issue)
        scheduler.requestSync()
        return Outcome.Success(issue)
    }

    suspend fun get(id: String): Issue? =
        store.findById(id)?.takeIf { it.syncState != SyncState.PENDING_DELETE }

    suspend fun list(): List<Issue> = store.visibleIssues()

    suspend fun update(id: String, input: IssueInput): Outcome<Issue> {
        val errors = input.validate()
        if (errors.isNotEmpty()) return Outcome.Failure(AppError.Invalid(errors))

        val existing = get(id) ?: return Outcome.Failure(AppError.NotFound)
        val updated = existing.copy(
            title = input.title.trim(),
            description = input.description.trim(),
            priority = input.priority,
            status = input.status,
            updatedAt = nextTimestamp(existing),
            syncState = SyncState.PENDING_UPSERT,
            syncError = null, // an edit gives a rejected change a fresh chance
        )
        store.upsert(updated)
        scheduler.requestSync()
        return Outcome.Success(updated)
    }

    /**
     * Soft delete: the row becomes a hidden tombstone so the deletion itself
     * can be synced. The sync engine removes it once the server confirms.
     */
    suspend fun delete(id: String): Outcome<Unit> {
        val existing = get(id) ?: return Outcome.Success(Unit) // already gone: deleting is idempotent
        store.upsert(
            existing.copy(
                updatedAt = nextTimestamp(existing),
                syncState = SyncState.PENDING_DELETE,
                syncError = null,
            ),
        )
        scheduler.requestSync()
        return Outcome.Success(Unit)
    }

    /** Lets the user retry a change the server rejected, e.g. after the server is fixed. */
    suspend fun retry(id: String) {
        val existing = store.findById(id) ?: return
        if (existing.syncError != null) {
            store.upsert(existing.copy(syncError = null))
            scheduler.requestSync()
        }
    }

    /** updatedAt must always move forward, even if the device clock jumps back. */
    private fun nextTimestamp(existing: Issue) = maxOf(clock.now(), existing.updatedAt + 1)
}
