package com.nickemma.bugtracker.ui

import android.content.Context
import com.nickemma.bugtracker.R
import com.nickemma.bugtracker.core.domain.AppError
import com.nickemma.bugtracker.core.domain.InputError
import com.nickemma.bugtracker.core.domain.IssueInput
import com.nickemma.bugtracker.core.domain.Priority
import com.nickemma.bugtracker.core.domain.Status

/** Display text lives here, in string resources, not in the core model. */
fun Priority.label(context: Context): String = context.getString(
    when (this) {
        Priority.LOW -> R.string.priority_low
        Priority.MEDIUM -> R.string.priority_medium
        Priority.HIGH -> R.string.priority_high
        Priority.CRITICAL -> R.string.priority_critical
    },
)

fun Status.label(context: Context): String = context.getString(
    when (this) {
        Status.OPEN -> R.string.status_open
        Status.IN_PROGRESS -> R.string.status_in_progress
        Status.RESOLVED -> R.string.status_resolved
        Status.CLOSED -> R.string.status_closed
    },
)

fun InputError.message(context: Context): String = when (this) {
    InputError.TITLE_REQUIRED -> context.getString(R.string.error_title_required)
    InputError.TITLE_TOO_LONG -> context.getString(R.string.error_title_too_long, IssueInput.TITLE_MAX)
    InputError.DESCRIPTION_TOO_LONG -> context.getString(R.string.error_description_too_long, IssueInput.DESCRIPTION_MAX)
}

fun AppError.message(context: Context): String = when (this) {
    is AppError.Invalid -> errors.joinToString("\n") { it.message(context) }
    AppError.Network -> context.getString(R.string.error_network)
    AppError.NotFound -> context.getString(R.string.error_not_found)
    is AppError.Server -> context.getString(R.string.error_server, code)
    is AppError.Rejected -> reason
    is AppError.Unexpected -> context.getString(R.string.error_unexpected)
}
