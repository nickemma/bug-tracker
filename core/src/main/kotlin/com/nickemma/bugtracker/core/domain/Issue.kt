package com.nickemma.bugtracker.core.domain

enum class Priority { LOW, MEDIUM, HIGH, CRITICAL }

enum class Status { OPEN, IN_PROGRESS, RESOLVED, CLOSED }

/** Where a local row stands relative to the server. */
enum class SyncState {
    /** Matches the server copy. */
    SYNCED,

    /** Created or edited offline; must be sent with PUT. */
    PENDING_UPSERT,

    /** Deleted offline; kept as a tombstone until the server confirms. */
    PENDING_DELETE,
}

/**
 * An issue ticket. The id is a UUID made on the device, so a ticket created
 * offline never clashes with one created elsewhere, and a retried PUT
 * cannot create a duplicate.
 */
data class Issue(
    val id: String,
    val title: String,
    val description: String,
    val priority: Priority,
    val status: Status,
    val createdAt: Long, // epoch milliseconds
    val updatedAt: Long, // epoch milliseconds, used for last-write-wins
    val syncState: SyncState = SyncState.PENDING_UPSERT,
    val syncError: String? = null, // set when the server permanently rejected the change
)

/** What the user types on the form. */
data class IssueInput(
    val title: String,
    val description: String,
    val priority: Priority = Priority.MEDIUM,
    val status: Status = Status.OPEN,
) {
    /** Returns codes, not text: the UI turns them into translated messages. */
    fun validate(): List<InputError> = buildList {
        if (title.isBlank()) add(InputError.TITLE_REQUIRED)
        if (title.trim().length > TITLE_MAX) add(InputError.TITLE_TOO_LONG)
        if (description.length > DESCRIPTION_MAX) add(InputError.DESCRIPTION_TOO_LONG)
    }

    companion object {
        const val TITLE_MAX = 120
        const val DESCRIPTION_MAX = 5_000
    }
}

enum class InputError { TITLE_REQUIRED, TITLE_TOO_LONG, DESCRIPTION_TOO_LONG }

/** An in-progress form, saved so nothing typed is lost. issueId is null for a new ticket. */
data class IssueDraft(
    val issueId: String?,
    val input: IssueInput,
    val savedAt: Long,
)
