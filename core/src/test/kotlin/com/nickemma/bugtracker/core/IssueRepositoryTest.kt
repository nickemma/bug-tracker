package com.nickemma.bugtracker.core

import com.nickemma.bugtracker.core.domain.AppError
import com.nickemma.bugtracker.core.domain.InputError
import com.nickemma.bugtracker.core.domain.IssueInput
import com.nickemma.bugtracker.core.domain.Outcome
import com.nickemma.bugtracker.core.domain.Priority
import com.nickemma.bugtracker.core.domain.Status
import com.nickemma.bugtracker.core.domain.SyncState
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IssueRepositoryTest {
    private val store = FakeLocalStore()
    private val scheduler = CountingScheduler()
    private val clock = FakeClock()
    private var nextId = 0
    private val repository = IssueRepository(store, scheduler, clock) { "id-${++nextId}" }

    @Test
    fun `create saves a pending issue locally and requests a sync`() = runSuspend {
        val issue = repository.create(IssueInput("  Crash on login  ", "Stack trace attached", Priority.HIGH)).valueOrFail()

        assertEquals("Crash on login", issue.title) // trimmed
        assertEquals(Status.OPEN, issue.status)
        assertEquals(SyncState.PENDING_UPSERT, store.rows.getValue(issue.id).syncState)
        assertEquals(1, scheduler.requests)
    }

    @Test
    fun `create rejects a blank title without saving anything`() = runSuspend {
        val failure = assertIs<Outcome.Failure>(repository.create(IssueInput("   ", "no title")))

        assertEquals(AppError.Invalid(listOf(InputError.TITLE_REQUIRED)), failure.error)
        assertTrue(store.rows.isEmpty())
        assertEquals(0, scheduler.requests)
    }

    @Test
    fun `update moves updatedAt forward and clears a previous rejection`() = runSuspend {
        val created = repository.create(IssueInput("A", "")).valueOrFail()
        store.rows[created.id] = created.copy(syncError = "rejected")
        clock.time = 0 // device clock jumped backwards

        val updated = repository.update(created.id, IssueInput("A", "more detail", status = Status.IN_PROGRESS)).valueOrFail()

        assertTrue(updated.updatedAt > created.updatedAt)
        assertNull(updated.syncError)
        assertEquals(Status.IN_PROGRESS, store.rows.getValue(created.id).status)
    }

    @Test
    fun `updating a deleted issue reports NotFound`() = runSuspend {
        val created = repository.create(IssueInput("A", "")).valueOrFail()
        repository.delete(created.id)

        val failure = assertIs<Outcome.Failure>(repository.update(created.id, IssueInput("B", "")))

        assertEquals(AppError.NotFound, failure.error)
    }

    @Test
    fun `delete hides the issue but keeps a tombstone to sync`() = runSuspend {
        val created = repository.create(IssueInput("A", "")).valueOrFail()

        repository.delete(created.id)

        assertTrue(repository.list().isEmpty())
        assertNull(repository.get(created.id))
        assertEquals(SyncState.PENDING_DELETE, store.rows.getValue(created.id).syncState)
    }

    @Test
    fun `deleting twice is harmless`() = runSuspend {
        val created = repository.create(IssueInput("A", "")).valueOrFail()
        repository.delete(created.id)

        assertIs<Outcome.Success<Unit>>(repository.delete(created.id))
    }
}
