package com.nickemma.bugtracker.data.remote

import com.nickemma.bugtracker.core.domain.AppError
import com.nickemma.bugtracker.core.domain.ChangeSet
import com.nickemma.bugtracker.core.domain.Issue
import com.nickemma.bugtracker.core.domain.Outcome
import com.nickemma.bugtracker.core.domain.Priority
import com.nickemma.bugtracker.core.domain.RemoteIssue
import com.nickemma.bugtracker.core.domain.Status
import com.nickemma.bugtracker.core.port.IssueRemoteSource
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Retrofit adapter for the core IssueRemoteSource port. Turns exceptions into AppError values. */
class RetrofitIssueRemote(private val api: IssueApi) : IssueRemoteSource {

    override suspend fun fetchChanges(sinceRevision: Long): Outcome<ChangeSet> = call {
        val dto = api.changesSince(sinceRevision)
        ChangeSet(dto.issues.map { it.toDomain() }, dto.latestRevision)
    }

    override suspend fun upsert(issue: Issue): Outcome<RemoteIssue> = call {
        api.upsert(issue.id, issue.toDto()).toDomain()
    }

    override suspend fun delete(issue: Issue): Outcome<RemoteIssue> = call {
        api.delete(issue.id, issue.updatedAt).toDomain()
    }

    /** One place that maps every failure to a typed, generic Outcome. */
    private suspend fun <T> call(request: suspend () -> T): Outcome<T> = try {
        Outcome.Success(request())
    } catch (e: CancellationException) {
        throw e // never swallow coroutine cancellation
    } catch (e: IOException) {
        Outcome.Failure(AppError.Network) // offline, DNS failure, timeout
    } catch (e: HttpException) {
        Outcome.Failure(AppError.fromHttpStatus(e.code(), e.message()))
    } catch (e: IllegalArgumentException) {
        // kotlinx SerializationException and unknown enum names both land here
        Outcome.Failure(AppError.Unexpected(e.message ?: "Malformed server response"))
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun create(baseUrl: String, logRequests: Boolean): RetrofitIssueRemote {
            val client = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .apply {
                    if (logRequests) {
                        addInterceptor(HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC })
                    }
                }
                .build()
            val api = Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(client)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(IssueApi::class.java)
            return RetrofitIssueRemote(api)
        }
    }
}

private fun Issue.toDto() = IssueDto(
    id = id,
    title = title,
    description = description,
    priority = priority.name,
    status = status.name,
    createdAt = createdAt,
    updatedAt = updatedAt,
)

private fun IssueDto.toDomain() = RemoteIssue(
    id = id,
    title = title,
    description = description,
    // A tombstone may carry empty fields; fall back so parsing never fails on it.
    priority = Priority.entries.firstOrNull { it.name == priority } ?: Priority.MEDIUM,
    status = Status.entries.firstOrNull { it.name == status } ?: Status.OPEN,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deleted = deleted,
    revision = revision,
)
