package eu.kanade.domain.sync.interactor

import eu.kanade.domain.auth.model.AuthState
import eu.kanade.domain.auth.repository.AuthRepository
import eu.kanade.domain.sync.CloudSyncNotifier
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
import eu.kanade.domain.sync.model.SyncResult
import eu.kanade.domain.sync.model.SyncStatus
import eu.kanade.domain.sync.repository.CloudSyncRepository
import eu.kanade.domain.sync.service.SyncPreferences
import eu.kanade.tachiyomi.animesource.model.AnimeUpdateStrategy
import eu.kanade.tachiyomi.animesource.model.FetchType
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import logcat.LogPriority
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.StringListColumnAdapter
import tachiyomi.data.handlers.anime.AnimeDatabaseHandler
import tachiyomi.data.handlers.manga.MangaDatabaseHandler
import java.time.Instant
import java.util.Date

/**
 * Coordinates Pull -> Merge -> Push between the cloud database and local SQLite caches
 * for manga, anime, categories, and non-private app preferences.
 * Uses SQLite's `is_syncing = 1` flag during merge so triggers do not re-bump `version`.
 */
class CloudSyncManager(
    private val authRepository: AuthRepository,
    private val cloudSyncRepository: CloudSyncRepository,
    private val syncPreferences: SyncPreferences,
    private val mangaHandler: MangaDatabaseHandler,
    private val animeHandler: AnimeDatabaseHandler,
    private val preferenceStore: PreferenceStore,
    private val notifier: CloudSyncNotifier,
) {
    private val mutex = Mutex()

    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    suspend fun syncNow(): Result<SyncResult> = mutex.withLock {
        val signedIn = authRepository.state.value as? AuthState.SignedIn
            ?: return@withLock Result.failure(IllegalStateException("Sign in before syncing."))

        _status.value = SyncStatus.Syncing
        notifier.showProgress("Pulling cloud changes...", progress = 10, max = 100)

        val userId = signedIn.user.id
        var accessToken = signedIn.sessionToken
        val localLastSyncedAt = syncPreferences.lastSyncedAtEpochSeconds().get()
        val syncStartedAt = Instant.now().epochSecond

        // Check cloud last synced timestamp to detect wiped cloud DB or another device syncing.
        var cloudLastSyncedResult = cloudSyncRepository.fetchCloudLastSyncedAt(userId, accessToken)
        if (cloudLastSyncedResult.isFailure && isJwtExpiredError(cloudLastSyncedResult.exceptionOrNull())) {
            logcat(LogPriority.WARN, cloudLastSyncedResult.exceptionOrNull()) {
                "CloudSync timestamp check hit expired JWT; attempting session refresh"
            }
            notifier.showProgress("Refreshing session...", progress = 5, max = 100)
            val refreshed = authRepository.refreshSession()
            if (refreshed.isSuccess) {
                accessToken = refreshed.getOrThrow()
                cloudLastSyncedResult = cloudSyncRepository.fetchCloudLastSyncedAt(userId, accessToken)
            } else {
                val refreshError = refreshed.exceptionOrNull()
                val msg = refreshError?.message ?: "Session expired. Please sign in again."
                logcat(LogPriority.ERROR, refreshError) {
                    "CloudSync session refresh failed before timestamp check (${refreshError?.javaClass?.simpleName}): $msg"
                }
                _status.value = SyncStatus.Error(msg)
                notifier.showError(msg)
                return@withLock Result.failure(refreshError ?: IllegalStateException(msg))
            }
        }

        val cloudLastSyncedAt = cloudLastSyncedResult.getOrElse { error ->
            val msg = error.message ?: "Failed to check cloud sync timestamp."
            logcat(LogPriority.ERROR, error) {
                "CloudSync timestamp check failed (${error.javaClass.simpleName}): $msg"
            }
            _status.value = SyncStatus.Error(msg)
            notifier.showError(msg)
            return@withLock Result.failure(error)
        }

        val isFullSyncRequired = localLastSyncedAt <= 0L ||
            cloudLastSyncedAt <= 0L ||
            localLastSyncedAt != cloudLastSyncedAt
        val sinceEpochSeconds = if (isFullSyncRequired) {
            logcat(LogPriority.INFO) {
                "CloudSync timestamp mismatch (local=$localLastSyncedAt, cloud=$cloudLastSyncedAt); forcing full sync (pull + push)"
            }
            0L
        } else {
            localLastSyncedAt
        }

        val pulledByTable = mutableMapOf<String, Int>()
        val onPullProgress: (String, Int) -> Unit = { table, count ->
            pulledByTable[table] = count
            val totalPulled = pulledByTable.values.sum()
            val tableProgress = (10 + (pulledByTable.size.coerceAtMost(11) * 14 / 11)).coerceIn(10, 24)
            notifier.showProgress(
                message = "Pulling $table... ($totalPulled pulled)",
                progress = tableProgress,
                max = 100,
            )
        }

        var pullResult = cloudSyncRepository.pull(userId, sinceEpochSeconds, accessToken, onPullProgress)
        if (pullResult.isFailure && isJwtExpiredError(pullResult.exceptionOrNull())) {
            logcat(LogPriority.WARN, pullResult.exceptionOrNull()) {
                "CloudSync pull hit expired JWT; attempting session refresh"
            }
            notifier.showProgress("Refreshing session...", progress = 10, max = 100)
            val refreshed = authRepository.refreshSession()
            if (refreshed.isSuccess) {
                accessToken = refreshed.getOrThrow()
                pulledByTable.clear()
                notifier.showProgress("Pulling cloud changes...", progress = 15, max = 100)
                pullResult = cloudSyncRepository.pull(userId, sinceEpochSeconds, accessToken, onPullProgress)
            } else {
                val refreshError = refreshed.exceptionOrNull()
                val msg = refreshError?.message ?: "Session expired. Please sign in again."
                logcat(LogPriority.ERROR, refreshError) {
                    "CloudSync session refresh failed before pull (${refreshError?.javaClass?.simpleName}): $msg"
                }
                _status.value = SyncStatus.Error(msg)
                notifier.showError(msg)
                return@withLock Result.failure(refreshError ?: IllegalStateException(msg))
            }
        }

        val pulled = pullResult.getOrElse { error ->
            val msg = error.message ?: "Failed to pull cloud changes."
            logcat(LogPriority.ERROR, error) {
                "CloudSync pull failed (${error.javaClass.simpleName}): $msg"
            }
            _status.value = SyncStatus.Error(msg)
            notifier.showError(msg)
            return@withLock Result.failure(error)
        }

        val outcome = runCatching {
            notifier.showProgress("Merging manga library & history...", progress = 25, max = 100)
            applyPulledMangaChanges(pulled)
            applyPulledMangaCategories(pulled)

            notifier.showProgress("Merging anime library & history...", progress = 45, max = 100)
            applyPulledAnimeChanges(pulled)
            applyPulledAnimeCategories(pulled)

            notifier.showProgress("Merging app preferences...", progress = 60, max = 100)
            applyPulledUserPreferences(pulled.userPreferences)

            notifier.showProgress("Collecting local changes...", progress = 75, max = 100)
            val localMangaPayload = collectLocalMangaChanges(userId, sinceEpochSeconds)
            val syncedMangaKeys = localMangaPayload.mangas.mapTo(mutableSetOf()) { it.source to it.url }
            val (localMangaCategories, localMangaCategoryAssignments) = collectLocalMangaCategories(userId, syncedMangaKeys)
            val localAnimePayload = collectLocalAnimeChanges(userId, sinceEpochSeconds)
            val syncedAnimeKeys = localAnimePayload.animes.mapTo(mutableSetOf()) { it.source to it.url }
            val (localAnimeCategories, localAnimeCategoryAssignments) = collectLocalAnimeCategories(userId, syncedAnimeKeys)
            val localPreferences = collectLocalUserPreferences(userId, syncStartedAt)
            val outgoing = SyncPayload(
                mangas = localMangaPayload.mangas,
                chapters = localMangaPayload.chapters,
                history = localMangaPayload.history,
                animes = localAnimePayload.animes,
                episodes = localAnimePayload.episodes,
                animeHistory = localAnimePayload.animeHistory,
                mangaCategories = localMangaCategories,
                mangaCategoryAssignments = localMangaCategoryAssignments,
                animeCategories = localAnimeCategories,
                animeCategoryAssignments = localAnimeCategoryAssignments,
                userPreferences = localPreferences,
            )

            val totalToPush = outgoing.mangas.size +
                outgoing.chapters.size +
                outgoing.history.size +
                outgoing.animes.size +
                outgoing.episodes.size +
                outgoing.animeHistory.size +
                outgoing.mangaCategories.size +
                outgoing.mangaCategoryAssignments.size +
                outgoing.animeCategories.size +
                outgoing.animeCategoryAssignments.size +
                if (outgoing.userPreferences != null) 1 else 0

            val pushedByTable = mutableMapOf<String, Int>()
            val onPushProgress: (String, Int) -> Unit = { table, count ->
                pushedByTable[table] = count
                val totalPushed = pushedByTable.values.sum()
                val pct = if (totalToPush > 0) {
                    85 + ((totalPushed * 14) / totalToPush).coerceIn(0, 14)
                } else {
                    95
                }
                notifier.showProgress(
                    message = "Pushing $table... ($totalPushed / $totalToPush pushed)",
                    progress = pct,
                    max = 100,
                )
            }

            notifier.showProgress("Pushing local changes... (0 / $totalToPush)", progress = 85, max = 100)
            var pushResult = cloudSyncRepository.push(outgoing, accessToken, onPushProgress)
            if (pushResult.isFailure && isJwtExpiredError(pushResult.exceptionOrNull())) {
                logcat(LogPriority.WARN, pushResult.exceptionOrNull()) {
                    "CloudSync push hit expired JWT; attempting session refresh"
                }
                notifier.showProgress("Refreshing session...", progress = 90, max = 100)
                val refreshed = authRepository.refreshSession()
                if (refreshed.isSuccess) {
                    accessToken = refreshed.getOrThrow()
                    pushedByTable.clear()
                    notifier.showProgress("Pushing local changes... (0 / $totalToPush)", progress = 85, max = 100)
                    pushResult = cloudSyncRepository.push(outgoing, accessToken, onPushProgress)
                } else {
                    val refreshError = refreshed.exceptionOrNull()
                    logcat(LogPriority.ERROR, refreshError) {
                        "CloudSync session refresh failed before push (${refreshError?.javaClass?.simpleName}): ${refreshError?.message}"
                    }
                    throw refreshError ?: IllegalStateException("Session expired. Please sign in again.")
                }
            }
            pushResult.getOrThrow()

            syncPreferences.lastSyncedAtEpochSeconds().set(syncStartedAt)

            SyncResult(
                pulledMangas = pulled.mangas.size,
                pulledChapters = pulled.chapters.size,
                pulledHistory = pulled.history.size,
                pulledAnimes = pulled.animes.size,
                pulledEpisodes = pulled.episodes.size,
                pulledAnimeHistory = pulled.animeHistory.size,
                pushedMangas = outgoing.mangas.size,
                pushedChapters = outgoing.chapters.size,
                pushedHistory = outgoing.history.size,
                pushedAnimes = outgoing.animes.size,
                pushedEpisodes = outgoing.episodes.size,
                pushedAnimeHistory = outgoing.animeHistory.size,
                syncedAtEpochSeconds = syncStartedAt,
                pulledMangaCategories = pulled.mangaCategories.size,
                pulledAnimeCategories = pulled.animeCategories.size,
                pushedMangaCategories = outgoing.mangaCategories.size,
                pushedAnimeCategories = outgoing.animeCategories.size,
                preferencesSynced = true,
            )
        }

        outcome.onSuccess { result ->
            _status.value = SyncStatus.Success(result)
            val prefsNote = if (result.preferencesSynced) ", prefs" else ""
            notifier.showComplete(
                "Pulled ${result.totalPulled} records · Pushed ${result.totalPushed} records " +
                    "(Manga ${result.pulledMangas}/${result.pulledChapters}/${result.pulledHistory}, " +
                    "Anime ${result.pulledAnimes}/${result.pulledEpisodes}/${result.pulledAnimeHistory}, " +
                    "Categories ${result.pulledMangaCategories + result.pulledAnimeCategories}$prefsNote)",
            )
        }.onFailure { error ->
            val msg = error.message ?: "Cloud sync failed."
            logcat(LogPriority.ERROR, error) {
                "CloudSync failed during merge/push (${error.javaClass.simpleName}): $msg"
            }
            _status.value = SyncStatus.Error(msg)
            notifier.showError(msg)
        }

        outcome
    }

    private suspend fun applyPulledMangaChanges(payload: SyncPayload) {
        try {
            mangaHandler.await(inTransaction = true) {
                payload.mangas.forEach { remote ->
                    val existing = mangasQueries
                        .getMangaByUrlAndSource(remote.url, remote.source)
                        .executeAsOneOrNull()

                    val strategy = UpdateStrategy.entries.getOrElse(remote.updateStrategy) {
                        UpdateStrategy.ALWAYS_UPDATE
                    }

                    if (existing == null) {
                        if (remote.deletedAt == null) {
                            mangasQueries.insert(
                                source = remote.source,
                                url = remote.url,
                                artist = remote.artist,
                                author = remote.author,
                                description = remote.description,
                                genre = remote.genre,
                                title = remote.title,
                                status = remote.status,
                                thumbnailUrl = remote.thumbnailUrl,
                                favorite = remote.favorite,
                                lastUpdate = 0L,
                                nextUpdate = 0L,
                                initialized = false,
                                viewerFlags = remote.viewerFlags,
                                chapterFlags = remote.chapterFlags,
                                coverLastModified = 0L,
                                dateAdded = remote.dateAdded,
                                updateStrategy = strategy,
                                calculateInterval = remote.fetchInterval.toLong(),
                                version = remote.version,
                                memo = remote.memo,
                            )
                        }
                    } else if (remote.lastModifiedAt >= existing.last_modified_at) {
                        mangasQueries.update(
                            source = remote.source,
                            url = remote.url,
                            artist = remote.artist,
                            author = remote.author,
                            description = remote.description,
                            genre = remote.genre?.let(StringListColumnAdapter::encode),
                            title = remote.title,
                            status = remote.status,
                            thumbnailUrl = remote.thumbnailUrl,
                            favorite = if (remote.deletedAt != null) false else remote.favorite,
                            lastUpdate = null,
                            nextUpdate = null,
                            initialized = null,
                            viewer = remote.viewerFlags,
                            chapterFlags = remote.chapterFlags,
                            coverLastModified = null,
                            dateAdded = remote.dateAdded,
                            updateStrategy = strategy.ordinal.toLong(),
                            calculateInterval = remote.fetchInterval.toLong(),
                            version = maxOf(existing.version, remote.version),
                            isSyncing = 1L,
                            memo = MemoColumnAdapter.encode(remote.memo),
                            mangaId = existing._id,
                        )
                    }
                }

                payload.chapters.forEach { remote ->
                    val manga = mangasQueries
                        .getMangaByUrlAndSource(remote.mangaUrl, remote.source)
                        .executeAsOneOrNull() ?: return@forEach

                    val existing = chaptersQueries
                        .getChapterByUrlAndMangaId(remote.url, manga._id)
                        .executeAsOneOrNull()

                    if (existing == null) {
                        if (remote.deletedAt == null) {
                            chaptersQueries.insert(
                                mangaId = manga._id,
                                url = remote.url,
                                name = remote.name,
                                scanlator = remote.scanlator,
                                read = remote.read,
                                bookmark = remote.bookmark,
                                lastPageRead = remote.lastPageRead,
                                chapterNumber = remote.chapterNumber,
                                sourceOrder = remote.sourceOrder,
                                dateFetch = remote.dateFetch,
                                dateUpload = remote.dateUpload,
                                version = remote.version,
                                memo = remote.memo,
                            )
                        }
                    } else {
                        val isRemoteNewer = remote.lastModifiedAt >= existing.last_modified_at
                        chaptersQueries.update(
                            mangaId = null,
                            url = null,
                            name = if (isRemoteNewer) remote.name else null,
                            scanlator = if (isRemoteNewer) remote.scanlator else null,
                            read = existing.read || remote.read,
                            bookmark = if (isRemoteNewer) remote.bookmark else null,
                            lastPageRead = maxOf(existing.last_page_read, remote.lastPageRead),
                            chapterNumber = if (isRemoteNewer) remote.chapterNumber else null,
                            sourceOrder = if (isRemoteNewer) remote.sourceOrder else null,
                            dateFetch = null,
                            dateUpload = if (isRemoteNewer && remote.dateUpload != 0L) remote.dateUpload else null,
                            version = maxOf(existing.version, remote.version),
                            isSyncing = 1L,
                            memo = if (isRemoteNewer) MemoColumnAdapter.encode(remote.memo) else null,
                            chapterId = existing._id,
                        )
                    }
                }

                payload.history.forEach { remote ->
                    if (remote.deletedAt != null) return@forEach
                    val manga = mangasQueries
                        .getMangaByUrlAndSource(remote.mangaUrl, remote.source)
                        .executeAsOneOrNull() ?: return@forEach
                    val chapter = chaptersQueries
                        .getChapterByUrlAndMangaId(remote.chapterUrl, manga._id)
                        .executeAsOneOrNull() ?: return@forEach

                    val existingHistory = historyQueries
                        .getHistoryByMangaId(manga._id)
                        .executeAsList()
                        .find { it.chapter_id == chapter._id }

                    val localLastRead = existingHistory?.last_read?.time ?: 0L
                    val localTimeRead = existingHistory?.time_read ?: 0L
                    val mergedLastRead = maxOf(localLastRead, remote.lastRead)
                    val timeDelta = maxOf(0L, remote.timeRead - localTimeRead)

                    if (existingHistory == null || mergedLastRead > localLastRead || timeDelta > 0L) {
                        historyQueries.upsert(
                            chapterId = chapter._id,
                            readAt = Date(mergedLastRead),
                            time_read = timeDelta,
                        )
                    }
                }
            }
        } finally {
            mangaHandler.await(inTransaction = true) {
                mangasQueries.resetIsSyncing()
                chaptersQueries.resetIsSyncing()
            }
        }
    }

    private suspend fun applyPulledAnimeChanges(payload: SyncPayload) {
        try {
            animeHandler.await(inTransaction = true) {
                payload.animes.forEach { remote ->
                    val existing = animesQueries
                        .getAnimeByUrlAndSource(remote.url, remote.source)
                        .executeAsOneOrNull()

                    val strategy = AnimeUpdateStrategy.entries.getOrElse(remote.updateStrategy) {
                        AnimeUpdateStrategy.ALWAYS_UPDATE
                    }
                    val fetchType = FetchType.entries.getOrElse(remote.fetchType) {
                        FetchType.Episodes
                    }

                    if (existing == null) {
                        if (remote.deletedAt == null) {
                            animesQueries.insert(
                                source = remote.source,
                                url = remote.url,
                                artist = remote.artist,
                                author = remote.author,
                                description = remote.description,
                                genre = remote.genre,
                                title = remote.title,
                                status = remote.status,
                                thumbnailUrl = remote.thumbnailUrl,
                                favorite = remote.favorite,
                                lastUpdate = 0L,
                                nextUpdate = 0L,
                                initialized = false,
                                viewerFlags = remote.viewerFlags,
                                episodeFlags = remote.episodeFlags,
                                coverLastModified = 0L,
                                dateAdded = remote.dateAdded,
                                updateStrategy = strategy,
                                calculateInterval = remote.fetchInterval.toLong(),
                                version = remote.version,
                                fetchType = fetchType,
                                parentId = null,
                                seasonFlags = remote.seasonFlags,
                                seasonNumber = remote.seasonNumber,
                                seasonSourceOrder = remote.seasonSourceOrder,
                                backgroundUrl = remote.backgroundUrl,
                                backgroundLastModified = 0L,
                                memo = remote.memo,
                            )
                        }
                    } else if (remote.lastModifiedAt >= existing.last_modified_at) {
                        animesQueries.update(
                            source = remote.source,
                            url = remote.url,
                            artist = remote.artist,
                            author = remote.author,
                            description = remote.description,
                            genre = remote.genre?.let(StringListColumnAdapter::encode),
                            title = remote.title,
                            status = remote.status,
                            thumbnailUrl = remote.thumbnailUrl,
                            favorite = if (remote.deletedAt != null) false else remote.favorite,
                            lastUpdate = null,
                            nextUpdate = null,
                            initialized = null,
                            viewer = remote.viewerFlags,
                            episodeFlags = remote.episodeFlags,
                            coverLastModified = null,
                            dateAdded = remote.dateAdded,
                            updateStrategy = strategy.ordinal.toLong(),
                            calculateInterval = remote.fetchInterval.toLong(),
                            version = maxOf(existing.version, remote.version),
                            isSyncing = 1L,
                            fetchType = fetchType.ordinal.toLong(),
                            parentId = null,
                            seasonFlags = remote.seasonFlags,
                            seasonNumber = remote.seasonNumber,
                            seasonSourceOrder = remote.seasonSourceOrder,
                            backgroundUrl = remote.backgroundUrl,
                            backgroundLastModified = null,
                            memo = MemoColumnAdapter.encode(remote.memo),
                            animeId = existing._id,
                        )
                    }
                }

                payload.episodes.forEach { remote ->
                    val anime = animesQueries
                        .getAnimeByUrlAndSource(remote.animeUrl, remote.source)
                        .executeAsOneOrNull() ?: return@forEach

                    val existing = episodesQueries
                        .getEpisodeByUrlAndAnimeId(remote.url, anime._id)
                        .executeAsOneOrNull()

                    if (existing == null) {
                        if (remote.deletedAt == null) {
                            episodesQueries.insert(
                                animeId = anime._id,
                                url = remote.url,
                                name = remote.name,
                                scanlator = remote.scanlator,
                                seen = remote.seen,
                                bookmark = remote.bookmark,
                                lastSecondSeen = remote.lastSecondSeen,
                                totalSeconds = remote.totalSeconds,
                                episodeNumber = remote.episodeNumber,
                                sourceOrder = remote.sourceOrder,
                                dateFetch = remote.dateFetch,
                                dateUpload = remote.dateUpload,
                                version = remote.version,
                                summary = remote.summary,
                                previewUrl = remote.previewUrl,
                                fillermark = remote.fillermark,
                                memo = remote.memo,
                            )
                        }
                    } else {
                        val isRemoteNewer = remote.lastModifiedAt >= existing.last_modified_at
                        episodesQueries.update(
                            animeId = null,
                            url = null,
                            name = if (isRemoteNewer) remote.name else null,
                            scanlator = if (isRemoteNewer) remote.scanlator else null,
                            seen = existing.seen || remote.seen,
                            bookmark = if (isRemoteNewer) remote.bookmark else null,
                            lastSecondSeen = maxOf(existing.last_second_seen, remote.lastSecondSeen),
                            totalSeconds = maxOf(existing.total_seconds, remote.totalSeconds),
                            episodeNumber = if (isRemoteNewer) remote.episodeNumber else null,
                            sourceOrder = if (isRemoteNewer) remote.sourceOrder else null,
                            dateFetch = null,
                            dateUpload = if (isRemoteNewer && remote.dateUpload != 0L) remote.dateUpload else null,
                            version = maxOf(existing.version, remote.version),
                            isSyncing = 1L,
                            summary = if (isRemoteNewer) remote.summary else null,
                            previewUrl = if (isRemoteNewer) remote.previewUrl else null,
                            fillermark = if (isRemoteNewer) remote.fillermark else null,
                            memo = if (isRemoteNewer) MemoColumnAdapter.encode(remote.memo) else null,
                            episodeId = existing._id,
                        )
                    }
                }

                payload.animeHistory.forEach { remote ->
                    if (remote.deletedAt != null) return@forEach
                    val anime = animesQueries
                        .getAnimeByUrlAndSource(remote.animeUrl, remote.source)
                        .executeAsOneOrNull() ?: return@forEach
                    val episode = episodesQueries
                        .getEpisodeByUrlAndAnimeId(remote.episodeUrl, anime._id)
                        .executeAsOneOrNull() ?: return@forEach

                    val existingHistory = animehistoryQueries
                        .getHistoryByAnimeId(anime._id)
                        .executeAsList()
                        .find { it.episode_id == episode._id }

                    val localLastSeen = existingHistory?.last_seen?.time ?: 0L
                    val mergedLastSeen = maxOf(localLastSeen, remote.lastSeen)

                    if (existingHistory == null || mergedLastSeen > localLastSeen) {
                        animehistoryQueries.upsert(
                            episodeId = episode._id,
                            seenAt = Date(mergedLastSeen),
                        )
                    }
                }
            }
        } finally {
            animeHandler.await(inTransaction = true) {
                animesQueries.resetIsSyncing()
                episodesQueries.resetIsSyncing()
            }
        }
    }

    private suspend fun collectLocalMangaChanges(
        userId: String,
        sinceEpochSeconds: Long,
    ): SyncPayload {
        return mangaHandler.await {
            val allMangas = mangasQueries.getAllManga().executeAsList()
            val mangasToPush = mutableListOf<RemoteManga>()
            val chaptersToPush = mutableListOf<RemoteChapter>()
            val historyToPush = mutableListOf<RemoteHistory>()

            val isInitialSync = sinceEpochSeconds <= 0L
            var skippedSyncingCount = 0

            allMangas.forEach { manga ->
                val mangaChapters = chaptersQueries
                    .getChaptersByMangaId(manga._id, applyScanlatorFilter = 0L)
                    .executeAsList()
                val mangaHistory = historyQueries
                    .getHistoryByMangaId(manga._id)
                    .executeAsList()

                val changedChapters = mangaChapters.filter {
                    isInitialSync || (it.is_syncing == 0L && it.last_modified_at > sinceEpochSeconds)
                }
                val changedHistory = mangaHistory.filter {
                    val lastReadSec = (it.last_read?.time ?: 0L) / 1000L
                    isInitialSync || lastReadSec > sinceEpochSeconds
                }

                if (!isInitialSync && manga.is_syncing != 0L) {
                    skippedSyncingCount++
                }

                val shouldPushManga = isInitialSync ||
                    (manga.is_syncing == 0L && manga.last_modified_at > sinceEpochSeconds) ||
                    changedChapters.isNotEmpty() ||
                    changedHistory.isNotEmpty()

                if (shouldPushManga) {
                    mangasToPush.add(
                        RemoteManga(
                            userId = userId,
                            source = manga.source,
                            url = manga.url,
                            title = manga.title,
                            artist = manga.artist,
                            author = manga.author,
                            description = manga.description,
                            genre = manga.genre,
                            status = manga.status,
                            thumbnailUrl = manga.thumbnail_url,
                            favorite = manga.favorite,
                            viewerFlags = manga.viewer,
                            chapterFlags = manga.chapter_flags,
                            updateStrategy = manga.update_strategy.ordinal,
                            fetchInterval = manga.calculate_interval.toInt(),
                            dateAdded = manga.date_added,
                            lastModifiedAt = manga.last_modified_at,
                            favoriteModifiedAt = manga.favorite_modified_at,
                            version = manga.version,
                            memo = manga.memo,
                        ),
                    )
                }

                val historyChapterIds = changedHistory.mapTo(mutableSetOf()) { it.chapter_id }
                val chaptersNeeded = (changedChapters + mangaChapters.filter { it._id in historyChapterIds })
                    .distinctBy { it._id }

                chaptersNeeded.forEach { chapter ->
                    chaptersToPush.add(
                        RemoteChapter(
                            userId = userId,
                            source = manga.source,
                            mangaUrl = manga.url,
                            url = chapter.url,
                            name = chapter.name,
                            scanlator = chapter.scanlator,
                            read = chapter.read,
                            bookmark = chapter.bookmark,
                            lastPageRead = chapter.last_page_read,
                            chapterNumber = chapter.chapter_number,
                            sourceOrder = chapter.source_order,
                            dateFetch = chapter.date_fetch,
                            dateUpload = chapter.date_upload,
                            lastModifiedAt = chapter.last_modified_at,
                            version = chapter.version,
                            memo = chapter.memo,
                        ),
                    )
                }

                val chaptersById = mangaChapters.associateBy { it._id }
                changedHistory.forEach { h ->
                    val chapter = chaptersById[h.chapter_id] ?: return@forEach
                    historyToPush.add(
                        RemoteHistory(
                            userId = userId,
                            source = manga.source,
                            mangaUrl = manga.url,
                            chapterUrl = chapter.url,
                            lastRead = h.last_read?.time ?: 0L,
                            timeRead = h.time_read,
                        ),
                    )
                }
            }

            logcat(LogPriority.INFO) {
                "CloudSync collectLocalMangaChanges: localMangas=${allMangas.size}, " +
                    "toPush=${mangasToPush.size}, chapters=${chaptersToPush.size}, " +
                    "history=${historyToPush.size}, isFullSync=$isInitialSync, " +
                    "skippedSyncing=$skippedSyncingCount"
            }

            SyncPayload(
                mangas = mangasToPush,
                chapters = chaptersToPush,
                history = historyToPush,
            )
        }
    }

    private suspend fun collectLocalAnimeChanges(
        userId: String,
        sinceEpochSeconds: Long,
    ): SyncPayload {
        return animeHandler.await {
            val allAnimes = animesQueries.getAllAnime().executeAsList()
            val animesToPush = mutableListOf<RemoteAnime>()
            val episodesToPush = mutableListOf<RemoteEpisode>()
            val animeHistoryToPush = mutableListOf<RemoteAnimeHistory>()

            val isInitialSync = sinceEpochSeconds <= 0L

            allAnimes.forEach { anime ->
                val animeEpisodes = episodesQueries
                    .getEpisodesByAnimeId(anime._id)
                    .executeAsList()
                val animeHistory = animehistoryQueries
                    .getHistoryByAnimeId(anime._id)
                    .executeAsList()

                val changedEpisodes = animeEpisodes.filter {
                    it.is_syncing == 0L && (isInitialSync || it.last_modified_at > sinceEpochSeconds)
                }
                val changedHistory = animeHistory.filter {
                    val lastSeenSec = (it.last_seen?.time ?: 0L) / 1000L
                    isInitialSync || lastSeenSec > sinceEpochSeconds
                }

                val shouldPushAnime = (anime.is_syncing == 0L && (isInitialSync || anime.last_modified_at > sinceEpochSeconds)) ||
                    changedEpisodes.isNotEmpty() ||
                    changedHistory.isNotEmpty()

                if (shouldPushAnime) {
                    animesToPush.add(
                        RemoteAnime(
                            userId = userId,
                            source = anime.source,
                            url = anime.url,
                            title = anime.title,
                            artist = anime.artist,
                            author = anime.author,
                            description = anime.description,
                            genre = anime.genre,
                            status = anime.status,
                            thumbnailUrl = anime.thumbnail_url,
                            backgroundUrl = anime.background_url,
                            favorite = anime.favorite,
                            viewerFlags = anime.viewer,
                            episodeFlags = anime.episode_flags,
                            updateStrategy = anime.update_strategy.ordinal,
                            fetchInterval = anime.calculate_interval.toInt(),
                            fetchType = anime.fetch_type.ordinal,
                            seasonFlags = anime.season_flags,
                            seasonNumber = anime.season_number,
                            seasonSourceOrder = anime.season_source_order,
                            dateAdded = anime.date_added,
                            lastModifiedAt = anime.last_modified_at,
                            favoriteModifiedAt = anime.favorite_modified_at,
                            version = anime.version,
                            memo = anime.memo,
                        ),
                    )
                }

                val historyEpisodeIds = changedHistory.mapTo(mutableSetOf()) { it.episode_id }
                val episodesNeeded = (changedEpisodes + animeEpisodes.filter { it._id in historyEpisodeIds })
                    .distinctBy { it._id }

                episodesNeeded.forEach { episode ->
                    episodesToPush.add(
                        RemoteEpisode(
                            userId = userId,
                            source = anime.source,
                            animeUrl = anime.url,
                            url = episode.url,
                            name = episode.name,
                            scanlator = episode.scanlator,
                            seen = episode.seen,
                            bookmark = episode.bookmark,
                            lastSecondSeen = episode.last_second_seen,
                            totalSeconds = episode.total_seconds,
                            episodeNumber = episode.episode_number,
                            sourceOrder = episode.source_order,
                            dateFetch = episode.date_fetch,
                            dateUpload = episode.date_upload,
                            summary = episode.summary,
                            previewUrl = episode.preview_url,
                            fillermark = episode.fillermark,
                            lastModifiedAt = episode.last_modified_at,
                            version = episode.version,
                            memo = episode.memo,
                        ),
                    )
                }

                val episodesById = animeEpisodes.associateBy { it._id }
                changedHistory.forEach { h ->
                    val episode = episodesById[h.episode_id] ?: return@forEach
                    animeHistoryToPush.add(
                        RemoteAnimeHistory(
                            userId = userId,
                            source = anime.source,
                            animeUrl = anime.url,
                            episodeUrl = episode.url,
                            lastSeen = h.last_seen?.time ?: 0L,
                        ),
                    )
                }
            }

            SyncPayload(
                animes = animesToPush,
                episodes = episodesToPush,
                animeHistory = animeHistoryToPush,
            )
        }
    }

    private suspend fun applyPulledMangaCategories(payload: SyncPayload) {
        if (payload.mangaCategories.isEmpty() && payload.mangaCategoryAssignments.isEmpty()) return
        mangaHandler.await(inTransaction = true) {
            payload.mangaCategories.forEach { remote ->
                if (remote.name.isBlank()) return@forEach
                val existing = categoriesQueries.getCategories().executeAsList()
                    .firstOrNull { it.id > 0L && it.name == remote.name }
                if (remote.deletedAt != null) {
                    if (existing != null) {
                        categoriesQueries.delete(existing.id)
                    }
                } else if (existing == null) {
                    categoriesQueries.insert(
                        name = remote.name,
                        order = remote.sort,
                        flags = remote.flags,
                    )
                    if (remote.hidden) {
                        val insertedId = categoriesQueries.selectLastInsertedRowId().executeAsOne()
                        categoriesQueries.update(
                            name = null,
                            order = null,
                            flags = null,
                            hidden = 1L,
                            categoryId = insertedId,
                        )
                    }
                } else {
                    categoriesQueries.update(
                        name = null,
                        order = remote.sort,
                        flags = remote.flags,
                        hidden = if (remote.hidden) 1L else 0L,
                        categoryId = existing.id,
                    )
                }
            }

            if (payload.mangaCategoryAssignments.isNotEmpty()) {
                val categoriesByName = categoriesQueries.getCategories().executeAsList()
                    .filter { it.id > 0L && it.name.isNotBlank() }
                    .associateBy { it.name }

                payload.mangaCategoryAssignments.forEach { remote ->
                    if (remote.deletedAt != null) return@forEach
                    val manga = mangasQueries
                        .getMangaByUrlAndSource(remote.mangaUrl, remote.source)
                        .executeAsOneOrNull() ?: return@forEach
                    val category = categoriesByName[remote.categoryName] ?: return@forEach
                    val existingCategories = categoriesQueries
                        .getCategoriesByMangaId(manga._id)
                        .executeAsList()
                    if (existingCategories.none { it.id == category.id }) {
                        mangas_categoriesQueries.insert(
                            mangaId = manga._id,
                            categoryId = category.id,
                        )
                    }
                }
            }
        }
    }

    private suspend fun applyPulledAnimeCategories(payload: SyncPayload) {
        if (payload.animeCategories.isEmpty() && payload.animeCategoryAssignments.isEmpty()) return
        animeHandler.await(inTransaction = true) {
            payload.animeCategories.forEach { remote ->
                if (remote.name.isBlank()) return@forEach
                val existing = categoriesQueries.getCategories().executeAsList()
                    .firstOrNull { it.id > 0L && it.name == remote.name }
                if (remote.deletedAt != null) {
                    if (existing != null) {
                        categoriesQueries.delete(existing.id)
                    }
                } else if (existing == null) {
                    categoriesQueries.insert(
                        name = remote.name,
                        order = remote.sort,
                        flags = remote.flags,
                    )
                    if (remote.hidden) {
                        val insertedId = categoriesQueries.selectLastInsertedRowId().executeAsOne()
                        categoriesQueries.update(
                            name = null,
                            order = null,
                            flags = null,
                            hidden = 1L,
                            categoryId = insertedId,
                        )
                    }
                } else {
                    categoriesQueries.update(
                        name = null,
                        order = remote.sort,
                        flags = remote.flags,
                        hidden = if (remote.hidden) 1L else 0L,
                        categoryId = existing.id,
                    )
                }
            }

            if (payload.animeCategoryAssignments.isNotEmpty()) {
                val categoriesByName = categoriesQueries.getCategories().executeAsList()
                    .filter { it.id > 0L && it.name.isNotBlank() }
                    .associateBy { it.name }

                payload.animeCategoryAssignments.forEach { remote ->
                    if (remote.deletedAt != null) return@forEach
                    val anime = animesQueries
                        .getAnimeByUrlAndSource(remote.animeUrl, remote.source)
                        .executeAsOneOrNull() ?: return@forEach
                    val category = categoriesByName[remote.categoryName] ?: return@forEach
                    val existingCategories = categoriesQueries
                        .getCategoriesByAnimeId(anime._id)
                        .executeAsList()
                    if (existingCategories.none { it.id == category.id }) {
                        animes_categoriesQueries.insert(
                            animeId = anime._id,
                            categoryId = category.id,
                        )
                    }
                }
            }
        }
    }

    private suspend fun collectLocalMangaCategories(
        userId: String,
        syncedMangaKeys: Set<Pair<Long, String>>,
    ): Pair<List<RemoteCategory>, List<RemoteMangaCategory>> {
        return mangaHandler.await {
            val categories = categoriesQueries.getCategories().executeAsList()
                .filter { it.id > 0L && it.name.isNotBlank() }
            val remoteCategories = categories.map {
                RemoteCategory(
                    userId = userId,
                    name = it.name,
                    sort = it.order,
                    flags = it.flags,
                    hidden = it.hidden != 0L,
                )
            }
            val assignments = mutableListOf<RemoteMangaCategory>()
            if (syncedMangaKeys.isNotEmpty()) {
                mangasQueries.getAllManga().executeAsList()
                    .filter { (it.source to it.url) in syncedMangaKeys }
                    .forEach { manga ->
                        categoriesQueries.getCategoriesByMangaId(manga._id).executeAsList()
                            .filter { it.id > 0L && it.name.isNotBlank() }
                            .forEach { category ->
                                assignments.add(
                                    RemoteMangaCategory(
                                        userId = userId,
                                        source = manga.source,
                                        mangaUrl = manga.url,
                                        categoryName = category.name,
                                    ),
                                )
                            }
                    }
            }
            remoteCategories to assignments
        }
    }

    private suspend fun collectLocalAnimeCategories(
        userId: String,
        syncedAnimeKeys: Set<Pair<Long, String>>,
    ): Pair<List<RemoteCategory>, List<RemoteAnimeCategoryAssignment>> {
        return animeHandler.await {
            val categories = categoriesQueries.getCategories().executeAsList()
                .filter { it.id > 0L && it.name.isNotBlank() }
            val remoteCategories = categories.map {
                RemoteCategory(
                    userId = userId,
                    name = it.name,
                    sort = it.order,
                    flags = it.flags,
                    hidden = it.hidden != 0L,
                )
            }
            val assignments = mutableListOf<RemoteAnimeCategoryAssignment>()
            if (syncedAnimeKeys.isNotEmpty()) {
                animesQueries.getAllAnime().executeAsList()
                    .filter { (it.source to it.url) in syncedAnimeKeys }
                    .forEach { anime ->
                        categoriesQueries.getCategoriesByAnimeId(anime._id).executeAsList()
                            .filter { it.id > 0L && it.name.isNotBlank() }
                            .forEach { category ->
                                assignments.add(
                                    RemoteAnimeCategoryAssignment(
                                        userId = userId,
                                        source = anime.source,
                                        animeUrl = anime.url,
                                        categoryName = category.name,
                                    ),
                                )
                            }
                    }
            }
            remoteCategories to assignments
        }
    }

    private fun applyPulledUserPreferences(remote: RemoteUserPreferences?) {
        val entries = remote?.preferences ?: return
        entries.forEach { (key, element) ->
            if (!shouldSyncPreferenceKey(key)) return@forEach
            val obj = runCatching { element.jsonObject }.getOrNull() ?: return@forEach
            val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val value = obj["value"] ?: return@forEach
            runCatching {
                when (type) {
                    "int" -> value.jsonPrimitive.intOrNull?.let { preferenceStore.getInt(key).set(it) }
                    "long" -> value.jsonPrimitive.longOrNull?.let { preferenceStore.getLong(key).set(it) }
                    "float" -> value.jsonPrimitive.floatOrNull?.let { preferenceStore.getFloat(key).set(it) }
                    "string" -> value.jsonPrimitive.contentOrNull?.let { preferenceStore.getString(key).set(it) }
                    "boolean" -> value.jsonPrimitive.booleanOrNull?.let { preferenceStore.getBoolean(key).set(it) }
                    "string_set" -> {
                        val set = value.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull }.toSet()
                        preferenceStore.getStringSet(key).set(set)
                    }
                }
            }.onFailure { error ->
                logcat(LogPriority.WARN, error) {
                    "CloudSync failed to apply preference '$key' (${error.javaClass.simpleName}): ${error.message}"
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun collectLocalUserPreferences(
        userId: String,
        syncStartedAt: Long,
    ): RemoteUserPreferences {
        val encoded = buildJsonObject {
            put(CLOUD_LAST_SYNCED_KEY, JsonPrimitive(syncStartedAt))
            preferenceStore.getAll().forEach { (key, value) ->
                if (!shouldSyncPreferenceKey(key)) return@forEach
                val entry: JsonObject? = when (value) {
                    is Int -> buildJsonObject {
                        put("type", "int")
                        put("value", value)
                    }
                    is Long -> buildJsonObject {
                        put("type", "long")
                        put("value", value)
                    }
                    is Float -> buildJsonObject {
                        put("type", "float")
                        put("value", value)
                    }
                    is String -> buildJsonObject {
                        put("type", "string")
                        put("value", value)
                    }
                    is Boolean -> buildJsonObject {
                        put("type", "boolean")
                        put("value", value)
                    }
                    is Set<*> -> {
                        val strings = (value as? Set<String>) ?: return@forEach
                        buildJsonObject {
                            put("type", "string_set")
                            put(
                                "value",
                                buildJsonArray {
                                    strings.forEach { add(JsonPrimitive(it)) }
                                },
                            )
                        }
                    }
                    else -> null
                }
                if (entry != null) {
                    put(key, entry)
                }
            }
        }
        return RemoteUserPreferences(userId = userId, preferences = encoded)
    }

    private fun shouldSyncPreferenceKey(key: String): Boolean {
        return !Preference.isPrivate(key) &&
            !Preference.isAppState(key) &&
            !key.startsWith("auth_") &&
            !key.startsWith("__cloud_sync_") &&
            key != "cloud_sync_last_synced_at"
    }

    private fun isJwtExpiredError(error: Throwable?): Boolean {
        val message = error?.message ?: return false
        return message.contains("PGRST303", ignoreCase = true) ||
            message.contains("JWT expired", ignoreCase = true) ||
            message.contains("401", ignoreCase = true)
    }

    private companion object {
        const val CLOUD_LAST_SYNCED_KEY = "__cloud_sync_last_synced_at"
    }
}
