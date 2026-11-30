package com.nickemma.bugtracker.core

import com.nickemma.bugtracker.core.domain.AppError
import com.nickemma.bugtracker.core.domain.ChangeSet
import com.nickemma.bugtracker.core.domain.Issue
import com.nickemma.bugtracker.core.domain.Outcome
import com.nickemma.bugtracker.core.domain.Priority
import com.nickemma.bugtracker.core.domain.RemoteIssue
import com.nickemma.bugtracker.core.domain.Status
import com.nickemma.bugtracker.core.domain.SyncState
import com.nickemma.bugtracker.core.port.Clock
import com.nickemma.bugtracker.core.port.IssueLocalStore
import com.nickemma.bugtracker.core.port.IssueRemoteSource
import com.nickemma.bugtracker.core.port.SyncScheduler
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/** Runs a suspend test body. The fakes never suspend, so this completes synchronously. */
fun runSuspend(block: suspend () -> Unit) {
    var outcome: Result<Unit>? = null
    block.startCoroutine(Continuation(EmptyCoroutineContext) { outcome = it })
    (outcome ?: error("Test body suspended; fakes must not suspend")).getOrThrow()
}

fun <T> Outcome<T>.valueOrFail(): T = when (this) {
    is Outcome.Success -> value
    is Outcome.Failure -> throw AssertionError("Expected success but got $error")
}

class FakeClock(var time: Long = 1_000L) : Clock {
    override fun now() = time
    fun advance(ms: Long = 1_000L) {
        time += ms
    }
}

class CountingScheduler : SyncScheduler {
    var requests = 0
    override fun requestSync() {
        requests++
    }
}

/** In-memory stand-in for the Room adapter, with the same conditional-write rules. */
class FakeLocalStore : IssueLocalStore {
    val rows = linkedMapOf<String, Issue>()
    private var revision = 0L

    override suspend fun upsert(issue: Issue) {
        rows[issue.id] = issue
    }

    override suspend fun findById(id: String) = rows[id]

    override suspend fun visibleIssues() =
        rows.values.filter { it.syncState != SyncState.PENDING_DELETE }.sortedByDescending { it.updatedAt }

    override suspend fun pendingChanges() =
        rows.values.filter { it.syncState != SyncState.SYNCED && it.syncError == null }.sortedBy { it.updatedAt }

    override suspend fun replaceIfUnchanged(expectedUpdatedAt: Long, replacement: Issue): Boolean {
        val current = rows[replacement.id] ?: return false
        if (current.updatedAt != expectedUpdatedAt) return false
        rows[replacement.id] = replacement
        return true
    }

    override suspend fun deleteIfUnchanged(id: String, expectedUpdatedAt: Long): Boolean {
        val current = rows[id] ?: return false
        if (current.updatedAt != expectedUpdatedAt) return false
        rows.remove(id)
        return true
    }

    override suspend fun markRejected(id: String, expectedUpdatedAt: Long, reason: String): Boolean {
        val current = rows[id] ?: return false
        if (current.updatedAt != expectedUpdatedAt) return false
        rows[id] = current.copy(syncError = reason)
        return true
    }

    override suspend fun deletePermanently(id: String) {
        rows.remove(id)
    }

    override suspend fun lastPulledRevision() = revision
    override suspend fun saveLastPulledRevision(revision: Long) {
        this.revision = revision
    }

    override suspend fun <R> inTransaction(block: suspend () -> R): R = block()
}

/**
 * In-memory server with the same rules as server/main.go: revision counter,
 * idempotent PUT and DELETE, tombstones, last-write-wins on updatedAt.
 */
class FakeServer {
    val issues = linkedMapOf<String, RemoteIssue>()
    private var revision = 0L

    fun put(issue: Issue): RemoteIssue {
        val existing = issues[issue.id]
        if (existing != null && existing.updatedAt > issue.updatedAt) return existing // stale write loses
        val stored = RemoteIssue(
            issue.id, issue.title, issue.description, issue.priority, issue.status,
            issue.createdAt, issue.updatedAt, deleted = false, revision = ++revision,
        )
        issues[issue.id] = stored
        return stored
    }

    fun delete(issue: Issue): RemoteIssue {
        val existing = issues[issue.id]
        if (existing != null && existing.updatedAt > issue.updatedAt) return existing // stale delete loses
        val tombstone = (existing ?: RemoteIssue(issue.id, "", "", Priority.LOW, Status.OPEN, issue.createdAt, 0, false, 0))
            .copy(deleted = true, updatedAt = issue.updatedAt, revision = ++revision)
        issues[issue.id] = tombstone
        return tombstone
    }

    fun changesSince(since: Long) = ChangeSet(issues.values.filter { it.revision > since }, revision)
}

/** One device's connection to the shared FakeServer, with switchable failures. */
class FakeRemote(private val server: FakeServer) : IssueRemoteSource {
    var offline = false
    var failWith: AppError? = null // applied to every call while set
    var failPushesWith: AppError? = null // applied to PUT and DELETE only
    var calls = 0

    private fun <T> call(push: Boolean, action: () -> T): Outcome<T> {
        calls++
        if (offline) return Outcome.Failure(AppError.Network)
        failWith?.let { return Outcome.Failure(it) }
        if (push) failPushesWith?.let { return Outcome.Failure(it) }
        return Outcome.Success(action())
    }

    override suspend fun fetchChanges(sinceRevision: Long) = call(push = false) { server.changesSince(sinceRevision) }
    override suspend fun upsert(issue: Issue) = call(push = true) { server.put(issue) }
    override suspend fun delete(issue: Issue) = call(push = true) { server.delete(issue) }
}
