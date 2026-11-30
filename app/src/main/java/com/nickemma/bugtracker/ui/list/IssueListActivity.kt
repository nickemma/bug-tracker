package com.nickemma.bugtracker.ui.list

import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.nickemma.bugtracker.R
import com.nickemma.bugtracker.databinding.ActivityIssueListBinding
import com.nickemma.bugtracker.ui.editor.IssueEditorActivity
import kotlinx.coroutines.launch

class IssueListActivity : AppCompatActivity() {
    private lateinit var binding: ActivityIssueListBinding
    private val viewModel: IssueListViewModel by viewModels { IssueListViewModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityIssueListBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val adapter = IssueAdapter(
            onClick = { startActivity(IssueEditorActivity.intent(this, it.id)) },
            onRetry = {
                viewModel.retry(it)
                Toast.makeText(this, R.string.retrying, Toast.LENGTH_SHORT).show()
            },
        )
        binding.issueList.adapter = adapter
        binding.newIssueButton.setOnClickListener { startActivity(IssueEditorActivity.intent(this, null)) }

        // Collect only while the screen is visible: collection stops in onStop
        // and restarts in onStart, so a paused screen does no work.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.issues.collect { issues ->
                        adapter.submitList(issues)
                        binding.emptyText.visibility = if (issues.isEmpty()) View.VISIBLE else View.GONE
                    }
                }
                launch {
                    viewModel.unsyncedCount.collect { count ->
                        binding.syncStatus.text = if (count == 0) {
                            getString(R.string.all_synced)
                        } else {
                            resources.getQuantityString(R.plurals.changes_waiting, count, count)
                        }
                    }
                }
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_issue_list, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_sync -> {
            viewModel.syncNow()
            true
        }
        else -> super.onOptionsItemSelected(item)
    }
}
