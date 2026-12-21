package eu.kanade.domain.sync.repository

import eu.kanade.domain.sync.model.SyncPayload

/**
 * Provider-agnostic contract for pulling and pushing metadata deltas to a cloud database.
 */
interface CloudSyncRepository {
    suspend fun fetchCloudLastSyncedAt(
        userId: String,
        accessToken: String?,
    ): Result<Long> = Result.success(0L)

    suspend fun pull(
        userId: String,
        sinceEpochSeconds: Long,
        accessToken: String?,
        onProgress: ((table: String, count: Int) -> Unit)? = null,
    ): Result<SyncPayload>

    suspend fun push(
        payload: SyncPayload,
        accessToken: String?,
        onProgress: ((table: String, count: Int) -> Unit)? = null,
    ): Result<Unit>
}
