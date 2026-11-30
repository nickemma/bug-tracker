package com.nickemma.bugtracker.core

import com.nickemma.bugtracker.core.domain.AppError
import com.nickemma.bugtracker.core.domain.IssueInput
import com.nickemma.bugtracker.core.domain.Status
import com.nickemma.bugtracker.core.domain.SyncState
import com.nickemma.bugtracker.core.sync.SyncEngine
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Two devices sharing one server, so every test checks both directions of sync. */
class SyncEngineTest {
    private val clock = FakeClock()
    private val server = FakeServer()
    private var nextId = 0

    private inner class Device {
        val store = FakeLocalStore()
        val remote = FakeRemote(server)
        val repository = IssueRepository(store, CountingScheduler(), clock) { "issue-${++nextId}" }
        val engine = SyncEngine(store, remote)
    }

    private val phone = Device()
    private val tablet = Device()

    @Test
    fun `create on one device reaches the server and the other device`() = runSuspend {
        val issue = phone.repository.create(IssueInput("Crash on login", "")).valueOrFail()

        val report = phone.engine.sync()
        tablet.engine.sync()

        assertEquals(1, report.pushed)
        assertEquals(SyncState.SYNCED, phone.store.rows.getValue(issue.id).syncState)
        assertEquals("Crash on login", tablet.repository.get(issue.id)?.title)
    }

    @Test
    fun `update made on the second device flows back to the first`() = runSuspend {
        val issue = phone.repository.create(IssueInput("Crash on login", "")).valueOrFail()
        phone.engine.sync()
        tablet.engine.sync()

        clock.advance()
        tablet.repository.update(issue.id, IssueInput("Crash on login", "Fixed in build 42", status = Status.RESOLVED))
        tablet.engine.sync()
        phone.engine.sync()

        assertEquals(Status.RESOLVED, phone.repository.get(issue.id)?.status)
    }

    @Test
    fun `delete syncs in both directions and removes the tombstone`() = runSuspend {
        val issue = phone.repository.create(IssueInput("Duplicate ticket", "")).valueOrFail()
        phone.engine.sync()
        tablet.engine.sync()

        clock.advance()
        tablet.repository.delete(issue.id)
        val report = tablet.engine.sync()
        phone.engine.sync()

        assertEquals(1, report.deleted)
        assertTrue(server.issues.getValue(issue.id).deleted)
        assertNull(tablet.store.rows[issue.id]) // tombstone cleared after server confirmed
        assertNull(phone.store.rows[issue.id]) // remote deletion applied
    }

    @Test
    fun `offline changes stay pending and go out when the network returns`() = runSuspend {
        phone.remote.offline = true
        val issue = phone.repository.create(IssueInput("Written on the train", "")).valueOrFail()

        val failed = phone.engine.sync()

        assertTrue(failed.shouldRetry) // the worker returns Result.retry()
        assertEquals(SyncState.PENDING_UPSERT, phone.store.rows.getValue(issue.id).syncState)

        phone.remote.offline = false
        val retried = phone.engine.sync()

        assertFalse(retried.shouldRetry)
        assertEquals(SyncState.SYNCED, phone.store.rows.getValue(issue.id).syncState)
        assertNotNull(server.issues[issue.id])
    }

    @Test
    fun `no connection stops the run after the first failed request`() = runSuspend {
        phone.repository.create(IssueInput("One", ""))
        phone.repository.create(IssueInput("Two", ""))
        phone.remote.offline = true

        phone.engine.sync()

        assertEquals(1, phone.remote.calls)
    }

    @Test
    fun `a server error is retried but a rejection is parked`() = runSuspend {
        val issue = phone.repository.create(IssueInput("Bad data", "")).valueOrFail()

        phone.remote.failWith = AppError.Server(503)
        assertTrue(phone.engine.sync().shouldRetry)
        assertNull(phone.store.rows.getValue(issue.id).syncError)

        phone.remote.failWith = AppError.Rejected(422, "priority not allowed")
        assertFalse(phone.engine.sync().shouldRetry)
        assertNotNull(phone.store.rows.getValue(issue.id).syncError)
        assertTrue(phone.store.pendingChanges().isEmpty()) // not resent on every run

        phone.remote.failWith = null
        phone.repository.retry(issue.id)
        phone.engine.sync()
        assertEquals(SyncState.SYNCED, phone.store.rows.getValue(issue.id).syncState)
    }

    @Test
    fun `newer local edit beats an older server change`() = runSuspend {
        val issue = phone.repository.create(IssueInput("Original", "")).valueOrFail()
        phone.engine.sync()
        tablet.engine.sync()

        clock.advance()
        tablet.repository.update(issue.id, IssueInput("Tablet edit", ""))
        tablet.engine.sync()
        clock.advance()
        phone.remote.offline = true
        phone.repository.update(issue.id, IssueInput("Phone edit, made later", ""))
        phone.engine.sync()

        phone.remote.offline = false
        phone.engine.sync()
        tablet.engine.sync()

        assertEquals("Phone edit, made later", server.issues.getValue(issue.id).title)
        assertEquals("Phone edit, made later", tablet.repository.get(issue.id)?.title)
    }

    @Test
    fun `a pull does not overwrite a newer pending local edit`() = runSuspend {
        val issue = phone.repository.create(IssueInput("Original", "")).valueOrFail()
        phone.engine.sync()
        tablet.engine.sync()

        clock.advance()
        tablet.repository.update(issue.id, IssueInput("Tablet edit", ""))
        tablet.engine.sync()
        clock.advance()
        phone.repository.update(issue.id, IssueInput("Phone edit, made later", ""))

        phone.remote.failPushesWith = AppError.Server(503) // push fails, pull still succeeds
        val report = phone.engine.sync()

        assertTrue(report.shouldRetry)
        assertEquals("Phone edit, made later", phone.repository.get(issue.id)?.title)
        assertEquals(SyncState.PENDING_UPSERT, phone.store.rows.getValue(issue.id).syncState)
    }

    @Test
    fun `older local edit loses to a newer server change`() = runSuspend {
        val issue = phone.repository.create(IssueInput("Original", "")).valueOrFail()
        phone.engine.sync()
        tablet.engine.sync()

        clock.advance()
        phone.remote.offline = true
        phone.repository.update(issue.id, IssueInput("Phone edit, made first", ""))
        clock.advance()
        tablet.repository.update(issue.id, IssueInput("Tablet edit, made later", ""))
        tablet.engine.sync()

        phone.remote.offline = false
        phone.engine.sync()

        assertEquals("Tablet edit, made later", phone.repository.get(issue.id)?.title)
        assertEquals(SyncState.SYNCED, phone.store.rows.getValue(issue.id).syncState)
    }

    @Test
    fun `a delete older than a server edit loses and the edit comes back`() = runSuspend {
        val issue = phone.repository.create(IssueInput("Flaky test", "")).valueOrFail()
        phone.engine.sync()
        tablet.engine.sync()

        clock.advance()
        phone.remote.offline = true
        phone.repository.delete(issue.id) // deleted first, offline
        clock.advance()
        tablet.repository.update(issue.id, IssueInput("Flaky test", "Still failing on CI"))
        tablet.engine.sync()

        phone.remote.offline = false
        phone.engine.sync()

        assertEquals("Still failing on CI", phone.repository.get(issue.id)?.description)
        assertEquals(false, server.issues.getValue(issue.id).deleted)
    }

    @Test
    fun `an edit older than a server delete loses and the issue disappears`() = runSuspend {
        val issue = phone.repository.create(IssueInput("Old bug", "")).valueOrFail()
        phone.engine.sync()
        tablet.engine.sync()

        clock.advance()
        phone.remote.offline = true
        phone.repository.update(issue.id, IssueInput("Old bug", "edited offline first"))
        clock.advance()
        tablet.repository.delete(issue.id)
        tablet.engine.sync()

        phone.remote.offline = false
        phone.engine.sync()

        assertNull(phone.store.rows[issue.id])
    }

    @Test
    fun `an edit made while a push is in flight is not overwritten`() = runSuspend {
        val issue = phone.repository.create(IssueInput("v1", "")).valueOrFail()
        val pushed = phone.store.rows.getValue(issue.id)
        clock.advance()
        phone.repository.update(issue.id, IssueInput("v2", "")) // happens during the request

        val replaced = phone.store.replaceIfUnchanged(pushed.updatedAt, pushed.copy(syncState = SyncState.SYNCED))

        assertFalse(replaced)
        assertEquals("v2", phone.store.rows.getValue(issue.id).title)
        assertEquals(SyncState.PENDING_UPSERT, phone.store.rows.getValue(issue.id).syncState)
    }
}
