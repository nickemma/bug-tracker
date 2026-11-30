package com.nickemma.bugtracker.core.domain

/** The server's copy of an issue. [revision] is the server's change counter. */
data class RemoteIssue(
    val id: String,
    val title: String,
    val description: String,
    val priority: Priority,
    val status: Status,
    val createdAt: Long,
    val updatedAt: Long,
    val deleted: Boolean,
    val revision: Long,
) {
    fun toSyncedIssue() = Issue(
        id = id,
        title = title,
        description = description,
        priority = priority,
        status = status,
        createdAt = createdAt,
        updatedAt = updatedAt,
        syncState = SyncState.SYNCED,
        syncError = null,
    )
}

/** Everything that changed on the server after a revision, including deletions. */
data class ChangeSet(
    val issues: List<RemoteIssue>,
    val latestRevision: Long,
)
