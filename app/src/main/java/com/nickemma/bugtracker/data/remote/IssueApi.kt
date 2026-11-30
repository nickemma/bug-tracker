package com.nickemma.bugtracker.data.remote

import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

/** Wire format; matches the Issue struct in server/main.go. */
@Serializable
data class IssueDto(
    val id: String,
    val title: String,
    val description: String,
    val priority: String,
    val status: String,
    val createdAt: Long,
    val updatedAt: Long,
    val deleted: Boolean = false,
    val revision: Long = 0,
)

@Serializable
data class ChangeSetDto(
    val issues: List<IssueDto>,
    val latestRevision: Long,
)

/**
 * Retrofit generates the implementation. Suspend functions return the body
 * on 2xx and throw HttpException otherwise, or IOException with no network.
 */
interface IssueApi {
    @GET("issues")
    suspend fun changesSince(@Query("since") revision: Long): ChangeSetDto

    /** PUT with a client-generated id: create and update in one idempotent call. */
    @PUT("issues/{id}")
    suspend fun upsert(@Path("id") id: String, @Body issue: IssueDto): IssueDto

    @DELETE("issues/{id}")
    suspend fun delete(@Path("id") id: String, @Query("updatedAt") updatedAt: Long): IssueDto
}
