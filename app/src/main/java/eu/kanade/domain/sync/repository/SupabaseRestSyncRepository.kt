package eu.kanade.domain.sync.repository

import eu.kanade.domain.sync.model.RemoteAnime
import eu.kanade.domain.sync.model.RemoteAnimeCategoryAssignment
import eu.kanade.domain.sync.model.RemoteAnimeHistory
import eu.kanade.domain.sync.model.RemoteCategory
import eu.kanade.domain.sync.model.RemoteChapter
import eu.kanade.domain.sync.model.RemoteEpisode
import eu.kanade.domain.sync.model.RemoteHistory
import eu.kanade.domain.sync.model.RemoteManga
import eu.kanade.domain.sync.model.RemoteMangaCategory
import eu.kanade.domain.sync.model.RemoteUserPreferences
import eu.kanade.domain.sync.model.SyncPayload
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import logcat.LogPriority
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import tachiyomi.core.common.util.system.logcat
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Supabase PostgREST implementation of [CloudSyncRepository] reading project config from
 * [BuildConfig] (`local.properties`).
 */
class SupabaseRestSyncRepository(
    private val networkHelper: NetworkHelper,
    private val baseUrlProvider: () -> String = { BuildConfig.SUPABASE_URL },
    private val anonKeyProvider: () -> String = { BuildConfig.SUPABASE_ANON_KEY },
) : CloudSyncRepository {

    private val syncClient by lazy {
        networkHelper.client.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun fetchCloudLastSyncedAt(
        userId: String,
        accessToken: String?,
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            val (baseUrl, anonKey) = requireConfig()
            val url = "$baseUrl/rest/v1/user_preferences".toHttpUrl().newBuilder()
                .addQueryParameter("select", "user_id,preferences")
                .addQueryParameter("user_id", "eq.$userId")
                .addQueryParameter("limit", "1")
                .build()

            val request = Request.Builder()
                .url(url)
                .header("apikey", anonKey)
                .header("Authorization", "Bearer ${accessToken?.takeIf { it.isNotBlank() } ?: anonKey}")
                .header("Accept", "application/json")
                .get()
                .build()

            executeWithRetry("user_preferences", request).use { response ->
                val body = response.body.string()
                if (!response.isSuccessful) {
                    val message = "Failed to fetch cloud last synced timestamp (HTTP ${response.code}): $body"
                    logcat(LogPriority.ERROR) { "CloudSync metadata error: $message" }
                    error(message)
                }
                val rows: List<RemoteUserPreferences> = if (body.isBlank()) {
                    emptyList()
                } else {
                    json.decodeFromString(body)
                }
                rows.firstOrNull()
                    ?.preferences
                    ?.get(CLOUD_LAST_SYNCED_KEY)
                    ?.jsonPrimitive
                    ?.longOrNull
                    ?: 0L
            }
        }
    }

    override suspend fun pull(
        userId: String,
        sinceEpochSeconds: Long,
        accessToken: String?,
        onProgress: ((table: String, count: Int) -> Unit)?,
    ): Result<SyncPayload> = withContext(Dispatchers.IO) {
        runCatching {
            val (baseUrl, anonKey) = requireConfig()
            val sinceIso = if (sinceEpochSeconds > 0L) {
                Instant.ofEpochSecond(sinceEpochSeconds).toString()
            } else {
                null
            }

            val mangas = fetchTable<RemoteManga>(baseUrl, anonKey, accessToken, "mangas", userId, sinceIso, onProgress)
            val chapters = fetchTable<RemoteChapter>(baseUrl, anonKey, accessToken, "chapters", userId, sinceIso, onProgress)
            val history = fetchTable<RemoteHistory>(baseUrl, anonKey, accessToken, "history", userId, sinceIso, onProgress)
            val animes = fetchTable<RemoteAnime>(baseUrl, anonKey, accessToken, "animes", userId, sinceIso, onProgress)
            val episodes = fetchTable<RemoteEpisode>(baseUrl, anonKey, accessToken, "episodes", userId, sinceIso, onProgress)
            val animeHistory = fetchTable<RemoteAnimeHistory>(baseUrl, anonKey, accessToken, "anime_history", userId, sinceIso, onProgress)
            val mangaCategories = fetchTable<RemoteCategory>(baseUrl, anonKey, accessToken, "categories", userId, sinceIso, onProgress)
            val mangaCategoryAssignments = fetchTable<RemoteMangaCategory>(baseUrl, anonKey, accessToken, "manga_categories", userId, sinceIso, onProgress)
            val animeCategories = fetchTable<RemoteCategory>(baseUrl, anonKey, accessToken, "anime_categories", userId, sinceIso, onProgress)
            val animeCategoryAssignments = fetchTable<RemoteAnimeCategoryAssignment>(baseUrl, anonKey, accessToken, "anime_category_assignments", userId, sinceIso, onProgress)
            val userPreferences = fetchTable<RemoteUserPreferences>(baseUrl, anonKey, accessToken, "user_preferences", userId, sinceIso, onProgress).firstOrNull()

            SyncPayload(
                mangas = mangas,
                chapters = chapters,
                history = history,
                animes = animes,
                episodes = episodes,
                animeHistory = animeHistory,
                mangaCategories = mangaCategories,
                mangaCategoryAssignments = mangaCategoryAssignments,
                animeCategories = animeCategories,
                animeCategoryAssignments = animeCategoryAssignments,
                userPreferences = userPreferences,
            )
        }
    }

    override suspend fun push(
        payload: SyncPayload,
        accessToken: String?,
        onProgress: ((table: String, count: Int) -> Unit)?,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val (baseUrl, anonKey) = requireConfig()

            fun <T> pushBatched(
                items: List<T>,
                table: String,
                onConflict: String,
                encode: (List<T>) -> String,
            ) {
                var pushed = 0
                items.chunked(BATCH_SIZE).forEach { batch ->
                    upsertTable(
                        baseUrl = baseUrl,
                        anonKey = anonKey,
                        accessToken = accessToken,
                        table = table,
                        onConflict = onConflict,
                        body = encode(batch),
                    )
                    pushed += batch.size
                    onProgress?.invoke(table, pushed)
                }
            }

            if (payload.mangas.isNotEmpty()) {
                pushBatched(payload.mangas, "mangas", "user_id,source,url") { json.encodeToString(it) }
            }
            if (payload.chapters.isNotEmpty()) {
                pushBatched(payload.chapters, "chapters", "user_id,source,manga_url,url") { json.encodeToString(it) }
            }
            if (payload.history.isNotEmpty()) {
                pushBatched(payload.history, "history", "user_id,source,manga_url,chapter_url") { json.encodeToString(it) }
            }
            if (payload.animes.isNotEmpty()) {
                pushBatched(payload.animes, "animes", "user_id,source,url") { json.encodeToString(it) }
            }
            if (payload.episodes.isNotEmpty()) {
                pushBatched(payload.episodes, "episodes", "user_id,source,anime_url,url") { json.encodeToString(it) }
            }
            if (payload.animeHistory.isNotEmpty()) {
                pushBatched(payload.animeHistory, "anime_history", "user_id,source,anime_url,episode_url") { json.encodeToString(it) }
            }
            if (payload.mangaCategories.isNotEmpty()) {
                pushBatched(payload.mangaCategories, "categories", "user_id,name") { json.encodeToString(it) }
            }
            if (payload.mangaCategoryAssignments.isNotEmpty()) {
                pushBatched(payload.mangaCategoryAssignments, "manga_categories", "user_id,source,manga_url,category_name") { json.encodeToString(it) }
            }
            if (payload.animeCategories.isNotEmpty()) {
                pushBatched(payload.animeCategories, "anime_categories", "user_id,name") { json.encodeToString(it) }
            }
            if (payload.animeCategoryAssignments.isNotEmpty()) {
                pushBatched(payload.animeCategoryAssignments, "anime_category_assignments", "user_id,source,anime_url,category_name") { json.encodeToString(it) }
            }

            if (payload.userPreferences != null) {
                upsertTable(
                    baseUrl = baseUrl,
                    anonKey = anonKey,
                    accessToken = accessToken,
                    table = "user_preferences",
                    onConflict = "user_id",
                    body = json.encodeToString(listOf(payload.userPreferences)),
                )
                onProgress?.invoke("user_preferences", 1)
            }
        }
    }

    private fun requireConfig(): Pair<String, String> {
        val baseUrl = baseUrlProvider().trim().trimEnd('/')
        val anonKey = anonKeyProvider().trim()
        require(baseUrl.isNotBlank() && anonKey.isNotBlank()) {
            "Supabase is not configured. Add SUPABASE_URL and SUPABASE_ANON_KEY to local.properties and rebuild."
        }
        return baseUrl to anonKey
    }

    private inline fun <reified T> fetchTable(
        baseUrl: String,
        anonKey: String,
        accessToken: String?,
        table: String,
        userId: String,
        sinceIso: String?,
        noinline onProgress: ((table: String, count: Int) -> Unit)? = null,
    ): List<T> {
        val urlBuilder = "$baseUrl/rest/v1/$table".toHttpUrl().newBuilder()
            .addQueryParameter("select", "*")
            .addQueryParameter("user_id", "eq.$userId")
            .addQueryParameter("order", "updated_at.asc")
        if (sinceIso != null) {
            urlBuilder.addQueryParameter("updated_at", "gt.$sinceIso")
        }
        val url = urlBuilder.build()

        val allResults = mutableListOf<T>()
        var offset = 0

        while (true) {
            val rangeEnd = offset + PULL_PAGE_SIZE - 1
            val request = Request.Builder()
                .url(url)
                .header("apikey", anonKey)
                .header("Authorization", "Bearer ${accessToken?.takeIf { it.isNotBlank() } ?: anonKey}")
                .header("Accept", "application/json")
                .header("Range-Unit", "items")
                .header("Range", "$offset-$rangeEnd")
                .get()
                .build()

            val page: List<T> = executeWithRetry(table, request).use { response ->
                val body = response.body.string()
                if (response.code == 416) {
                    // Range Not Satisfiable: exact multiple of page size reached.
                    return@use emptyList()
                }
                if (!response.isSuccessful) {
                    val message = "Pull failed for $table (HTTP ${response.code}): $body"
                    logcat(LogPriority.ERROR) { "CloudSync pull error: $message" }
                    error(message)
                }
                if (body.isBlank()) emptyList() else json.decodeFromString(body)
            }

            allResults.addAll(page)
            onProgress?.invoke(table, allResults.size)
            if (page.size < PULL_PAGE_SIZE) {
                break
            }
            offset += PULL_PAGE_SIZE
        }

        if (allResults.size >= PULL_PAGE_SIZE) {
            logcat(LogPriority.INFO) {
                "CloudSync pulled ${allResults.size} rows from $table across pages"
            }
        }

        return allResults
    }

    private fun upsertTable(
        baseUrl: String,
        anonKey: String,
        accessToken: String?,
        table: String,
        onConflict: String,
        body: String,
    ) {
        val url = "$baseUrl/rest/v1/$table".toHttpUrl().newBuilder()
            .addQueryParameter("on_conflict", onConflict)
            .build()

        val request = Request.Builder()
            .url(url)
            .header("apikey", anonKey)
            .header("Authorization", "Bearer ${accessToken?.takeIf { it.isNotBlank() } ?: anonKey}")
            .header("Content-Type", "application/json")
            .header("Prefer", "resolution=merge-duplicates,return=minimal")
            .post(body.toRequestBody(jsonMediaType))
            .build()

        executeWithRetry(table, request).use { response ->
            if (!response.isSuccessful) {
                val errorBody = response.body.string()
                val message = "Push failed for $table (HTTP ${response.code}): $errorBody"
                logcat(LogPriority.ERROR) { "CloudSync push error: $message" }
                error(message)
            }
        }
    }

    private fun executeWithRetry(table: String, request: Request): Response {
        var attempt = 0
        while (true) {
            try {
                return syncClient.newCall(request).execute()
            } catch (e: IOException) {
                if (attempt >= MAX_NETWORK_RETRIES) {
                    throw e
                }
                attempt++
                val delayMs = INITIAL_RETRY_DELAY_MS * attempt
                logcat(LogPriority.WARN, e) {
                    "CloudSync ${request.method} $table transient failure (${e.javaClass.simpleName}); retrying ($attempt/$MAX_NETWORK_RETRIES) in ${delayMs}ms"
                }
                try {
                    Thread.sleep(delayMs)
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                }
            }
        }
    }

    private companion object {
        const val BATCH_SIZE = 200
        const val PULL_PAGE_SIZE = 1000
        const val CONNECT_TIMEOUT_SECONDS = 30L
        const val READ_TIMEOUT_SECONDS = 60L
        const val WRITE_TIMEOUT_SECONDS = 60L
        const val MAX_NETWORK_RETRIES = 2
        const val INITIAL_RETRY_DELAY_MS = 1000L
        const val CLOUD_LAST_SYNCED_KEY = "__cloud_sync_last_synced_at"
    }
}
