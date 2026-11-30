package com.nickemma.bugtracker.ui.list

import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.nickemma.bugtracker.R
import com.nickemma.bugtracker.core.domain.Issue
import com.nickemma.bugtracker.core.domain.SyncState
import com.nickemma.bugtracker.databinding.ItemIssueBinding
import com.nickemma.bugtracker.ui.label

class IssueAdapter(
    private val onClick: (Issue) -> Unit,
    private val onRetry: (Issue) -> Unit,
) : ListAdapter<Issue, IssueAdapter.Holder>(Diff) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemIssueBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))

    inner class Holder(private val binding: ItemIssueBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(issue: Issue) {
            val context = binding.root.context
            binding.title.text = issue.title
            binding.meta.text = context.getString(
                R.string.issue_meta,
                issue.priority.label(context),
                issue.status.label(context),
                DateUtils.getRelativeTimeSpanString(issue.createdAt),
            )
            binding.syncBadge.visibility = View.VISIBLE
            when {
                issue.syncError != null -> {
                    binding.syncBadge.text = context.getString(R.string.sync_failed_tap_retry, issue.syncError)
                    binding.syncBadge.setOnClickListener { onRetry(issue) }
                }
                issue.syncState != SyncState.SYNCED -> {
                    binding.syncBadge.text = context.getString(R.string.waiting_to_sync)
                    binding.syncBadge.setOnClickListener(null)
                    binding.syncBadge.isClickable = false
                }
                else -> binding.syncBadge.visibility = View.GONE
            }
            binding.root.setOnClickListener { onClick(issue) }
        }
    }

    private object Diff : DiffUtil.ItemCallback<Issue>() {
        override fun areItemsTheSame(old: Issue, new: Issue) = old.id == new.id
        override fun areContentsTheSame(old: Issue, new: Issue) = old == new
    }
}
