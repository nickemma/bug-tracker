package com.nickemma.bugtracker.core.port

import com.nickemma.bugtracker.core.domain.ChangeSet
import com.nickemma.bugtracker.core.domain.Issue
import com.nickemma.bugtracker.core.domain.IssueDraft
import com.nickemma.bugtracker.core.domain.Outcome
import com.nickemma.bugtracker.core.domain.RemoteIssue

/** Local persistence. Implemented with Room in the app module. */
interface IssueLocalStore {
    suspend fun upsert(issue: Issue)
    suspend fun findById(id: String): Issue?

    /** Everything except tombstones, newest first. */
    suspend fun visibleIssues(): List<Issue>

    /** Rows waiting to be pushed, excluding ones the server permanently rejected. */
    suspend fun pendingChanges(): List<Issue>

    /** Replace a row only if nobody edited it since [expectedUpdatedAt]. */
    suspend fun replaceIfUnchanged(expectedUpdatedAt: Long, replacement: Issue): Boolean

    /** Remove a row only if nobody edited it since [expectedUpdatedAt]. */
    suspend fun deleteIfUnchanged(id: String, expectedUpdatedAt: Long): Boolean

    /** Record a permanent rejection so the row stops being retried until the user edits it. */
    suspend fun markRejected(id: String, expectedUpdatedAt: Long, reason: String): Boolean

    suspend fun deletePermanently(id: String)

    suspend fun lastPulledRevision(): Long
    suspend fun saveLastPulledRevision(revision: Long)

    /** Run [block] atomically (Room: withTransaction). */
    suspend fun <R> inTransaction(block: suspend () -> R): R
}

/**
 * The server. Implemented with Retrofit in the app module.
 * PUT and DELETE both return the copy the server kept, which may be newer
 * than what was sent (last-write-wins).
 */
interface IssueRemoteSource {
    suspend fun fetchChanges(sinceRevision: Long): Outcome<ChangeSet>
    suspend fun upsert(issue: Issue): Outcome<RemoteIssue>
    suspend fun delete(issue: Issue): Outcome<RemoteIssue>
}

/** Asks the platform to run a sync when the network allows (WorkManager in the app). */
fun interface SyncScheduler {
    fun requestSync()
}

/** Saves half-finished forms. Implemented with Room in the app module. */
interface DraftStore {
    suspend fun save(draft: IssueDraft)
    suspend fun load(issueId: String?): IssueDraft?
    suspend fun clear(issueId: String?)
}

fun interface Clock {
    fun now(): Long
}

fun interface IdGenerator {
    fun newId(): String
}
