package com.nickemma.bugtracker.ui.editor

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.nickemma.bugtracker.BugTrackerApp
import com.nickemma.bugtracker.core.IssueRepository
import com.nickemma.bugtracker.core.domain.AppError
import com.nickemma.bugtracker.core.domain.IssueDraft
import com.nickemma.bugtracker.core.domain.IssueInput
import com.nickemma.bugtracker.core.domain.Outcome
import com.nickemma.bugtracker.core.domain.Priority
import com.nickemma.bugtracker.core.domain.Status
import com.nickemma.bugtracker.core.port.DraftStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

sealed interface EditorEvent {
    data object Saved : EditorEvent
    data object Deleted : EditorEvent
    data object Discarded : EditorEvent
    data object DraftRestored : EditorEvent
    data object NotFound : EditorEvent
    data class Failed(val error: AppError) : EditorEvent
}

/**
 * Keeps an in-progress issue safe through every lifecycle event:
 * - rotation: this ViewModel survives, and so does everything in it;
 * - process death: the form lives in SavedStateHandle, which Android restores;
 * - pause / app closed: saveDraft() copies the form into Room, restored on next open.
 */
class IssueEditorViewModel(
    private val handle: SavedStateHandle,
    private val repository: IssueRepository,
    private val drafts: DraftStore,
    private val appScope: CoroutineScope,
) : ViewModel() {

    val issueId: String? = handle[EXTRA_ISSUE_ID]
    val isNew: Boolean get() = issueId == null

    val loaded: StateFlow<Boolean> = handle.getStateFlow(KEY_LOADED, false)

    // A buffered channel holds one-off events while the screen is stopped,
    // so a "Saved" event sent during rotation is still delivered.
    private val eventChannel = Channel<EditorEvent>(Channel.BUFFERED)
    val events: Flow<EditorEvent> = eventChannel.receiveAsFlow()

    init {
        if (!loaded.value) viewModelScope.launch { load() }
    }

    /** First open only: a saved draft wins over the stored issue. */
    private suspend fun load() {
        val draft = drafts.load(issueId)
        val stored = issueId?.let { repository.get(it) }
        if (issueId != null && draft == null && stored == null) {
            eventChannel.send(EditorEvent.NotFound)
            return
        }
        val input = draft?.input
            ?: stored?.let { IssueInput(it.title, it.description, it.priority, it.status) }
            ?: IssueInput(title = "", description = "")
        handle[KEY_TITLE] = input.title
        handle[KEY_DESCRIPTION] = input.description
        handle[KEY_PRIORITY] = input.priority.name
        handle[KEY_STATUS] = input.status.name
        handle[KEY_LOADED] = true
        if (draft != null) eventChannel.send(EditorEvent.DraftRestored)
    }

    fun currentInput() = IssueInput(
        title = handle[KEY_TITLE] ?: "",
        description = handle[KEY_DESCRIPTION] ?: "",
        priority = handle.get<String>(KEY_PRIORITY)?.let(Priority::valueOf) ?: Priority.MEDIUM,
        status = handle.get<String>(KEY_STATUS)?.let(Status::valueOf) ?: Status.OPEN,
    )

    fun onTitleChanged(value: String) = setField(KEY_TITLE, value)
    fun onDescriptionChanged(value: String) = setField(KEY_DESCRIPTION, value)
    fun onPriorityChanged(value: Priority) = setField(KEY_PRIORITY, value.name)
    fun onStatusChanged(value: Status) = setField(KEY_STATUS, value.name)

    private fun setField(key: String, value: String) {
        if (handle.get<String>(key) == value) return
        handle[key] = value
        handle[KEY_DIRTY] = true
    }

    /**
     * Called from onPause. Uses the application scope, not viewModelScope,
     * because when the user leaves the screen the ViewModel is cleared and
     * its scope cancelled, possibly before the write finishes.
     */
    fun saveDraft() {
        if (handle.get<Boolean>(KEY_DONE) == true || handle.get<Boolean>(KEY_DIRTY) != true) return
        val draft = IssueDraft(issueId, currentInput(), System.currentTimeMillis())
        appScope.launch { drafts.save(draft) }
    }

    fun submit() {
        viewModelScope.launch {
            val input = currentInput()
            val result = if (issueId == null) repository.create(input) else repository.update(issueId, input)
            when (result) {
                is Outcome.Success -> finishWith(EditorEvent.Saved)
                is Outcome.Failure -> eventChannel.send(EditorEvent.Failed(result.error))
            }
        }
    }

    fun delete() {
        val id = issueId ?: return
        viewModelScope.launch {
            repository.delete(id)
            finishWith(EditorEvent.Deleted)
        }
    }

    fun discardChanges() {
        viewModelScope.launch { finishWith(EditorEvent.Discarded) }
    }

    private suspend fun finishWith(event: EditorEvent) {
        handle[KEY_DONE] = true // stops onPause from saving the draft again
        appScope.launch { drafts.clear(issueId) }
        eventChannel.send(event)
    }

    companion object {
        const val EXTRA_ISSUE_ID = "issue_id"
        private const val KEY_TITLE = "title"
        private const val KEY_DESCRIPTION = "description"
        private const val KEY_PRIORITY = "priority"
        private const val KEY_STATUS = "status"
        private const val KEY_LOADED = "loaded"
        private const val KEY_DIRTY = "dirty"
        private const val KEY_DONE = "done"

        val Factory = viewModelFactory {
            initializer {
                val container = (this[APPLICATION_KEY] as BugTrackerApp).container
                IssueEditorViewModel(
                    handle = createSavedStateHandle(), // pre-filled with the Intent extras
                    repository = container.repository,
                    drafts = container.draftStore,
                    appScope = container.appScope,
                )
            }
        }
    }
}
