package com.nickemma.bugtracker.ui.editor

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.nickemma.bugtracker.R
import com.nickemma.bugtracker.core.domain.AppError
import com.nickemma.bugtracker.core.domain.Priority
import com.nickemma.bugtracker.core.domain.Status
import com.nickemma.bugtracker.databinding.ActivityIssueEditorBinding
import com.nickemma.bugtracker.ui.label
import com.nickemma.bugtracker.ui.message
import kotlinx.coroutines.launch

class IssueEditorActivity : AppCompatActivity() {
    private lateinit var binding: ActivityIssueEditorBinding
    private val viewModel: IssueEditorViewModel by viewModels { IssueEditorViewModel.Factory }
    private var formBound = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityIssueEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        setTitle(if (viewModel.isNew) R.string.new_issue else R.string.edit_issue)

        binding.prioritySpinner.adapter = labels(Priority.entries.map { it.label(this) })
        binding.statusSpinner.adapter = labels(Status.entries.map { it.label(this) })
        binding.saveButton.setOnClickListener { viewModel.submit() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.loaded.collect { if (it && !formBound) bindForm() } }
                launch { viewModel.events.collect { onEvent(it) } }
            }
        }
    }

    /** Fill the form once from the ViewModel, then push every edit back into it. */
    private fun bindForm() {
        val input = viewModel.currentInput()
        binding.titleInput.setText(input.title)
        binding.descriptionInput.setText(input.description)
        binding.prioritySpinner.setSelection(input.priority.ordinal)
        binding.statusSpinner.setSelection(input.status.ordinal)

        binding.titleInput.doAfterTextChanged {
            binding.titleLayout.error = null
            viewModel.onTitleChanged(it?.toString().orEmpty())
        }
        binding.descriptionInput.doAfterTextChanged { viewModel.onDescriptionChanged(it?.toString().orEmpty()) }
        binding.prioritySpinner.onSelected { viewModel.onPriorityChanged(Priority.entries[it]) }
        binding.statusSpinner.onSelected { viewModel.onStatusChanged(Status.entries[it]) }
        formBound = true
    }

    override fun onPause() {
        super.onPause()
        viewModel.saveDraft() // nothing typed is lost if the user leaves now
    }

    private fun onEvent(event: EditorEvent) {
        when (event) {
            EditorEvent.Saved -> {
                Toast.makeText(this, R.string.saved_will_sync, Toast.LENGTH_SHORT).show()
                finish()
            }
            EditorEvent.Deleted, EditorEvent.Discarded -> finish()
            EditorEvent.DraftRestored ->
                Snackbar.make(binding.root, R.string.draft_restored, Snackbar.LENGTH_LONG).show()
            EditorEvent.NotFound -> {
                Toast.makeText(this, R.string.error_not_found, Toast.LENGTH_SHORT).show()
                finish()
            }
            is EditorEvent.Failed -> when (val error = event.error) {
                is AppError.Invalid -> {
                    binding.titleLayout.error = error.message(this)
                }
                else -> Snackbar.make(binding.root, error.message(this), Snackbar.LENGTH_LONG).show()
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_issue_editor, menu)
        menu.findItem(R.id.action_delete).isVisible = !viewModel.isNew
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> {
            finish() // the draft is saved in onPause
            true
        }
        R.id.action_discard -> {
            viewModel.discardChanges()
            true
        }
        R.id.action_delete -> {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.delete_issue_title)
                .setMessage(R.string.delete_issue_message)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.delete) { _, _ -> viewModel.delete() }
                .show()
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    private fun labels(items: List<String>) =
        ArrayAdapter(this, android.R.layout.simple_spinner_item, items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

    private fun Spinner.onSelected(action: (Int) -> Unit) {
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = action(position)
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    companion object {
        fun intent(context: Context, issueId: String?): Intent =
            Intent(context, IssueEditorActivity::class.java).putExtra(IssueEditorViewModel.EXTRA_ISSUE_ID, issueId)
    }
}
