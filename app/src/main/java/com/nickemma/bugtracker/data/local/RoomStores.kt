package com.nickemma.bugtracker.data.local

import androidx.room.withTransaction
import com.nickemma.bugtracker.core.domain.Issue
import com.nickemma.bugtracker.core.domain.IssueDraft
import com.nickemma.bugtracker.core.domain.IssueInput
import com.nickemma.bugtracker.core.port.DraftStore
import com.nickemma.bugtracker.core.port.IssueLocalStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Room adapter for the core IssueLocalStore port. */
class RoomIssueStore(private val db: AppDatabase) : IssueLocalStore {
    private val issues = db.issueDao()
    private val meta = db.syncMetaDao()

    /** Read side for the UI: a Flow that updates whenever the table changes. */
    fun observeVisible(): Flow<List<Issue>> = issues.observeVisible().map { rows -> rows.map { it.toDomain() } }

    fun observeUnsyncedCount(): Flow<Int> = issues.observeUnsyncedCount()

    override suspend fun upsert(issue: Issue) = issues.upsert(issue.toEntity())
    override suspend fun findById(id: String) = issues.findById(id)?.toDomain()
    override suspend fun visibleIssues() = issues.visible().map { it.toDomain() }
    override suspend fun pendingChanges() = issues.pending().map { it.toDomain() }

    override suspend fun replaceIfUnchanged(expectedUpdatedAt: Long, replacement: Issue) =
        issues.replaceIfUnchanged(expectedUpdatedAt, replacement.toEntity())

    override suspend fun deleteIfUnchanged(id: String, expectedUpdatedAt: Long) =
        issues.deleteIfUnchanged(id, expectedUpdatedAt) > 0

    override suspend fun markRejected(id: String, expectedUpdatedAt: Long, reason: String) =
        issues.markRejected(id, expectedUpdatedAt, reason) > 0

    override suspend fun deletePermanently(id: String) = issues.deleteById(id)

    override suspend fun lastPulledRevision() = meta.get(LAST_REVISION) ?: 0L
    override suspend fun saveLastPulledRevision(revision: Long) = meta.put(SyncMetaEntity(LAST_REVISION, revision))

    override suspend fun <R> inTransaction(block: suspend () -> R): R = db.withTransaction(block)

    private companion object {
        const val LAST_REVISION = "last_pulled_revision"
    }
}

/** Room adapter for the core DraftStore port. */
class RoomDraftStore(private val drafts: DraftDao) : DraftStore {
    override suspend fun save(draft: IssueDraft) = drafts.save(
        DraftEntity(
            draftKey = key(draft.issueId),
            title = draft.input.title,
            description = draft.input.description,
            priority = draft.input.priority,
            status = draft.input.status,
            savedAt = draft.savedAt,
        ),
    )

    override suspend fun load(issueId: String?): IssueDraft? = drafts.find(key(issueId))?.let {
        IssueDraft(issueId, IssueInput(it.title, it.description, it.priority, it.status), it.savedAt)
    }

    override suspend fun clear(issueId: String?) = drafts.delete(key(issueId))

    private fun key(issueId: String?) = issueId ?: NEW_ISSUE_KEY

    private companion object {
        const val NEW_ISSUE_KEY = "new"
    }
}

fun IssueEntity.toDomain() = Issue(id, title, description, priority, status, createdAt, updatedAt, syncState, syncError)

fun Issue.toEntity() = IssueEntity(id, title, description, priority, status, createdAt, updatedAt, syncState, syncError)
