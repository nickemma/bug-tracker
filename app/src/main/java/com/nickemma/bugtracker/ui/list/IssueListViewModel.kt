package com.nickemma.bugtracker.ui.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.nickemma.bugtracker.BugTrackerApp
import com.nickemma.bugtracker.core.IssueRepository
import com.nickemma.bugtracker.core.domain.Issue
import com.nickemma.bugtracker.core.port.SyncScheduler
import com.nickemma.bugtracker.data.local.RoomIssueStore
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class IssueListViewModel(
    store: RoomIssueStore,
    private val repository: IssueRepository,
    private val scheduler: SyncScheduler,
) : ViewModel() {

    // WhileSubscribed(5 s) keeps the Room query alive through a rotation
    // (the new Activity subscribes within milliseconds) but stops it soon
    // after the screen really goes away.
    val issues: StateFlow<List<Issue>> = store.observeVisible()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val unsyncedCount: StateFlow<Int> = store.observeUnsyncedCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    fun syncNow() = scheduler.requestSync()

    fun retry(issue: Issue) {
        viewModelScope.launch { repository.retry(issue.id) }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as BugTrackerApp).container
                IssueListViewModel(container.issueStore, container.repository, container.scheduler)
            }
        }
    }
}
