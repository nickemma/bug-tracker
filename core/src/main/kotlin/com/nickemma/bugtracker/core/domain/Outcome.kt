package com.nickemma.bugtracker.core.domain

/**
 * Generic result of an operation that can fail in an expected way.
 * `out T` makes Outcome<Issue> usable where Outcome<Any> is expected,
 * and Failure is an Outcome<Nothing>, so it fits any T.
 */
sealed interface Outcome<out T> {
    data class Success<out T>(val value: T) : Outcome<T>
    data class Failure(val error: AppError) : Outcome<Nothing>
}

inline fun <T, R> Outcome<T>.map(transform: (T) -> R): Outcome<R> = when (this) {
    is Outcome.Success -> Outcome.Success(transform(value))
    is Outcome.Failure -> this
}

/** Every failure the app knows how to explain or recover from. */
sealed interface AppError {
    /** True when trying again later may succeed. */
    val retryable: Boolean

    /** No connection, DNS failure or timeout. */
    data object Network : AppError {
        override val retryable = true
    }

    /** The server failed (5xx) or asked the client to wait and try again (408, 429). */
    data class Server(val code: Int) : AppError {
        override val retryable = true
    }

    /** The server refused the request (4xx); repeating it unchanged will fail again. */
    data class Rejected(val code: Int, val reason: String) : AppError {
        override val retryable = false
    }

    /** The issue was deleted (here or on another device) before the edit was saved. */
    data object NotFound : AppError {
        override val retryable = false
    }

    /** Input failed local validation before anything was saved. */
    data class Invalid(val errors: List<InputError>) : AppError {
        override val retryable = false
    }

    /** A bug or malformed response. Not retried, so it cannot loop forever. */
    data class Unexpected(val reason: String) : AppError {
        override val retryable = false
    }

    companion object {
        fun fromHttpStatus(code: Int, reason: String): AppError = when (code) {
            // 408 Request Timeout and 429 Too Many Requests are temporary, like a 5xx.
            in 500..599, 408, 429 -> Server(code)
            else -> Rejected(code, reason)
        }
    }
}
