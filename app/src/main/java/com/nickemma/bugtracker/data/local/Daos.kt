package com.nickemma.bugtracker.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
abstract class IssueDao {
    /** Live list for the UI; Room re-emits whenever the table changes. */
    @Query("SELECT * FROM issues WHERE sync_state != 'PENDING_DELETE' ORDER BY updated_at DESC")
    abstract fun observeVisible(): Flow<List<IssueEntity>>

    @Query("SELECT * FROM issues WHERE sync_state != 'PENDING_DELETE' ORDER BY updated_at DESC")
    abstract suspend fun visible(): List<IssueEntity>

    @Query("SELECT * FROM issues WHERE id = :id")
    abstract suspend fun findById(id: String): IssueEntity?

    /** Oldest change first, skipping rows the server permanently rejected. */
    @Query("SELECT * FROM issues WHERE sync_state != 'SYNCED' AND sync_error IS NULL ORDER BY updated_at ASC")
    abstract suspend fun pending(): List<IssueEntity>

    @Query("SELECT COUNT(*) FROM issues WHERE sync_state != 'SYNCED'")
    abstract fun observeUnsyncedCount(): Flow<Int>

    /** Insert, or update if the id exists (create and update share one path). */
    @Upsert
    abstract suspend fun upsert(issue: IssueEntity)

    @Query("DELETE FROM issues WHERE id = :id")
    abstract suspend fun deleteById(id: String)

    /** Conditional delete: returns 0 if the row was edited after the request was sent. */
    @Query("DELETE FROM issues WHERE id = :id AND updated_at = :expectedUpdatedAt")
    abstract suspend fun deleteIfUnchanged(id: String, expectedUpdatedAt: Long): Int

    @Query("UPDATE issues SET sync_error = :reason WHERE id = :id AND updated_at = :expectedUpdatedAt")
    abstract suspend fun markRejected(id: String, expectedUpdatedAt: Long, reason: String): Int

    /** Read-check-write in one transaction, so no edit can slip in between. */
    @Transaction
    open suspend fun replaceIfUnchanged(expectedUpdatedAt: Long, replacement: IssueEntity): Boolean {
        val current = findById(replacement.id) ?: return false
        if (current.updatedAt != expectedUpdatedAt) return false
        upsert(replacement)
        return true
    }
}

@Dao
interface DraftDao {
    @Query("SELECT * FROM drafts WHERE draft_key = :key")
    suspend fun find(key: String): DraftEntity?

    @Upsert
    suspend fun save(draft: DraftEntity)

    @Query("DELETE FROM drafts WHERE draft_key = :key")
    suspend fun delete(key: String)
}

@Dao
interface SyncMetaDao {
    @Query("SELECT value FROM sync_meta WHERE name = :name")
    suspend fun get(name: String): Long?

    @Upsert
    suspend fun put(meta: SyncMetaEntity)
}
