package com.nickemma.bugtracker.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.nickemma.bugtracker.core.domain.Priority
import com.nickemma.bugtracker.core.domain.Status
import com.nickemma.bugtracker.core.domain.SyncState

/**
 * One issue ticket. Room stores the enums as their names (TEXT).
 * sync_state and sync_error are local bookkeeping and never sent to the server.
 */
@Entity(
    tableName = "issues",
    indices = [Index("sync_state"), Index("updated_at")],
)
data class IssueEntity(
    @PrimaryKey val id: String, // UUID generated on the device
    val title: String,
    val description: String,
    val priority: Priority,
    val status: Status,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "sync_state") val syncState: SyncState,
    @ColumnInfo(name = "sync_error") val syncError: String?,
)

/** A half-finished form. draft_key is the issue id, or "new" for a ticket not yet created. */
@Entity(tableName = "drafts")
data class DraftEntity(
    @PrimaryKey @ColumnInfo(name = "draft_key") val draftKey: String,
    val title: String,
    val description: String,
    val priority: Priority,
    val status: Status,
    @ColumnInfo(name = "saved_at") val savedAt: Long,
)

/** Small key/value table; holds the last server revision pulled. */
@Entity(tableName = "sync_meta")
data class SyncMetaEntity(
    @PrimaryKey val name: String,
    val value: Long,
)
