package eu.kanade.domain.sync.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import mihon.core.common.extensions.EMPTY

@Serializable
data class RemoteManga(
    @SerialName("user_id") val userId: String,
    val source: Long,
    val url: String,
    val title: String,
    val artist: String? = null,
    val author: String? = null,
    val description: String? = null,
    val genre: List<String>? = null,
    val status: Long = 0L,
    @SerialName("thumbnail_url") val thumbnailUrl: String? = null,
    val favorite: Boolean = false,
    @SerialName("viewer_flags") val viewerFlags: Long = 0L,
    @SerialName("chapter_flags") val chapterFlags: Long = 0L,
    @SerialName("update_strategy") val updateStrategy: Int = 0,
    @SerialName("fetch_interval") val fetchInterval: Int = 0,
    @SerialName("date_added") val dateAdded: Long = 0L,
    @SerialName("last_modified_at") val lastModifiedAt: Long = 0L,
    @SerialName("favorite_modified_at") val favoriteModifiedAt: Long? = null,
    val version: Long = 0L,
    val memo: JsonObject = JsonObject.EMPTY,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class RemoteChapter(
    @SerialName("user_id") val userId: String,
    val source: Long,
    @SerialName("manga_url") val mangaUrl: String,
    val url: String,
    val name: String,
    val scanlator: String? = null,
    val read: Boolean = false,
    val bookmark: Boolean = false,
    @SerialName("last_page_read") val lastPageRead: Long = 0L,
    @SerialName("chapter_number") val chapterNumber: Double = -1.0,
    @SerialName("source_order") val sourceOrder: Long = 0L,
    @SerialName("date_fetch") val dateFetch: Long = 0L,
    @SerialName("date_upload") val dateUpload: Long = 0L,
    @SerialName("last_modified_at") val lastModifiedAt: Long = 0L,
    val version: Long = 0L,
    val memo: JsonObject = JsonObject.EMPTY,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class RemoteHistory(
    @SerialName("user_id") val userId: String,
    val source: Long,
    @SerialName("manga_url") val mangaUrl: String,
    @SerialName("chapter_url") val chapterUrl: String,
    @SerialName("last_read") val lastRead: Long = 0L,
    @SerialName("time_read") val timeRead: Long = 0L,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class RemoteAnime(
    @SerialName("user_id") val userId: String,
    val source: Long,
    val url: String,
    val title: String,
    val artist: String? = null,
    val author: String? = null,
    val description: String? = null,
    val genre: List<String>? = null,
    val status: Long = 0L,
    @SerialName("thumbnail_url") val thumbnailUrl: String? = null,
    @SerialName("background_url") val backgroundUrl: String? = null,
    val favorite: Boolean = false,
    @SerialName("viewer_flags") val viewerFlags: Long = 0L,
    @SerialName("episode_flags") val episodeFlags: Long = 0L,
    @SerialName("update_strategy") val updateStrategy: Int = 0,
    @SerialName("fetch_interval") val fetchInterval: Int = 0,
    @SerialName("fetch_type") val fetchType: Int = 1,
    @SerialName("season_flags") val seasonFlags: Long = 0L,
    @SerialName("season_number") val seasonNumber: Double = -1.0,
    @SerialName("season_source_order") val seasonSourceOrder: Long = 0L,
    @SerialName("date_added") val dateAdded: Long = 0L,
    @SerialName("last_modified_at") val lastModifiedAt: Long = 0L,
    @SerialName("favorite_modified_at") val favoriteModifiedAt: Long? = null,
    val version: Long = 0L,
    val memo: JsonObject = JsonObject.EMPTY,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class RemoteEpisode(
    @SerialName("user_id") val userId: String,
    val source: Long,
    @SerialName("anime_url") val animeUrl: String,
    val url: String,
    val name: String,
    val scanlator: String? = null,
    val seen: Boolean = false,
    val bookmark: Boolean = false,
    @SerialName("last_second_seen") val lastSecondSeen: Long = 0L,
    @SerialName("total_seconds") val totalSeconds: Long = 0L,
    @SerialName("episode_number") val episodeNumber: Double = -1.0,
    @SerialName("source_order") val sourceOrder: Long = 0L,
    @SerialName("date_fetch") val dateFetch: Long = 0L,
    @SerialName("date_upload") val dateUpload: Long = 0L,
    val summary: String? = null,
    @SerialName("preview_url") val previewUrl: String? = null,
    val fillermark: Boolean = false,
    @SerialName("last_modified_at") val lastModifiedAt: Long = 0L,
    val version: Long = 0L,
    val memo: JsonObject = JsonObject.EMPTY,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class RemoteAnimeHistory(
    @SerialName("user_id") val userId: String,
    val source: Long,
    @SerialName("anime_url") val animeUrl: String,
    @SerialName("episode_url") val episodeUrl: String,
    @SerialName("last_seen") val lastSeen: Long = 0L,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class RemoteCategory(
    @SerialName("user_id") val userId: String,
    val name: String,
    val sort: Long = 0L,
    val flags: Long = 0L,
    val hidden: Boolean = false,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class RemoteMangaCategory(
    @SerialName("user_id") val userId: String,
    val source: Long,
    @SerialName("manga_url") val mangaUrl: String,
    @SerialName("category_name") val categoryName: String,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class RemoteAnimeCategoryAssignment(
    @SerialName("user_id") val userId: String,
    val source: Long,
    @SerialName("anime_url") val animeUrl: String,
    @SerialName("category_name") val categoryName: String,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class RemoteUserPreferences(
    @SerialName("user_id") val userId: String,
    val preferences: JsonObject = JsonObject.EMPTY,
)

data class SyncPayload(
    val mangas: List<RemoteManga> = emptyList(),
    val chapters: List<RemoteChapter> = emptyList(),
    val history: List<RemoteHistory> = emptyList(),
    val animes: List<RemoteAnime> = emptyList(),
    val episodes: List<RemoteEpisode> = emptyList(),
    val animeHistory: List<RemoteAnimeHistory> = emptyList(),
    val mangaCategories: List<RemoteCategory> = emptyList(),
    val mangaCategoryAssignments: List<RemoteMangaCategory> = emptyList(),
    val animeCategories: List<RemoteCategory> = emptyList(),
    val animeCategoryAssignments: List<RemoteAnimeCategoryAssignment> = emptyList(),
    val userPreferences: RemoteUserPreferences? = null,
)

data class SyncResult(
    val pulledMangas: Int,
    val pulledChapters: Int,
    val pulledHistory: Int,
    val pulledAnimes: Int,
    val pulledEpisodes: Int,
    val pulledAnimeHistory: Int,
    val pushedMangas: Int,
    val pushedChapters: Int,
    val pushedHistory: Int,
    val pushedAnimes: Int,
    val pushedEpisodes: Int,
    val pushedAnimeHistory: Int,
    val syncedAtEpochSeconds: Long,
    val pulledMangaCategories: Int = 0,
    val pulledAnimeCategories: Int = 0,
    val pushedMangaCategories: Int = 0,
    val pushedAnimeCategories: Int = 0,
    val preferencesSynced: Boolean = false,
) {
    val totalPulled: Int
        get() = pulledMangas + pulledChapters + pulledHistory +
            pulledAnimes + pulledEpisodes + pulledAnimeHistory +
            pulledMangaCategories + pulledAnimeCategories

    val totalPushed: Int
        get() = pushedMangas + pushedChapters + pushedHistory +
            pushedAnimes + pushedEpisodes + pushedAnimeHistory +
            pushedMangaCategories + pushedAnimeCategories +
            if (preferencesSynced) 1 else 0
}

sealed interface SyncStatus {
    data object Idle : SyncStatus
    data object Syncing : SyncStatus
    data class Success(val result: SyncResult) : SyncStatus
    data class Error(val message: String) : SyncStatus
}
