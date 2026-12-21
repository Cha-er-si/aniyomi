package eu.kanade.tachiyomi.source.manga

import android.graphics.drawable.Drawable
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.manga.MangaExtensionManager
import eu.kanade.tachiyomi.source.MangaSource
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.manga.model.StubMangaSource
import tachiyomi.source.local.entries.manga.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

fun MangaSource.icon(): Drawable? = Injekt.get<MangaExtensionManager>().getAppIconForSource(this.id)

fun MangaSource.getPreferenceKey(): String = "source_$id"

fun MangaSource.toStubSource(): StubMangaSource = StubMangaSource(id = id, lang = lang, name = name)

fun MangaSource.getNameForMangaInfo(): String {
    val preferences = Injekt.get<SourcePreferences>()
    val enabledLanguages = preferences.enabledLanguages().get()
        .filterNot { it in listOf("all", "other") }
    val hasOneActiveLanguages = enabledLanguages.size == 1
    val isInEnabledLanguages = lang in enabledLanguages
    return when {
        // For edge cases where user disables a source they got manga of in their library.
        hasOneActiveLanguages && !isInEnabledLanguages -> toString()
        // Hide the language tag when only one language is used.
        hasOneActiveLanguages && isInEnabledLanguages -> name
        else -> toString()
    }
}

fun MangaSource.isLocalOrStub(): Boolean = isLocal() || this is StubMangaSource

/**
 * Convenience overload for callers that don't have the stored chapters at hand (library update,
 * metadata update, deeplinks, migration). Chapters are only used by sources as the fallback value
 * when [fetchChapters] is false, and these callers ignore the chapter result in that case.
 */
suspend fun MangaSource.getMangaUpdate(
    manga: SManga,
    fetchDetails: Boolean,
    fetchChapters: Boolean,
): Pair<SManga?, List<SChapter>?> = fetchMangaUpdatePair(manga, emptyList(), fetchDetails, fetchChapters)

suspend fun MangaSource.fetchMangaUpdatePair(
    manga: SManga,
    chapters: List<SChapter>,
    fetchDetails: Boolean,
    fetchChapters: Boolean,
): Pair<SManga?, List<SChapter>?> {
    if (!fetchDetails && !fetchChapters) return null to null

    logcat(LogPriority.DEBUG) {
        val superclasses = generateSequence(this::class.java as Class<*>) { it.superclass }
            .map { it.name }
            .toList()
        val hasGetMangaUpdate = this::class.java.methods.find {
            // 4 declared parameters + 1 synthetic Continuation parameter for suspend function
            it.name == "getMangaUpdate" && it.parameterCount == 5
        }
        "getMangaUpdate dispatch for source: ${this::class.qualifiedName} " +
            "(classLoader: ${this::class.java.classLoader}, superclasses: $superclasses, " +
            "hasGetMangaUpdate: ${hasGetMangaUpdate != null}, method: $hasGetMangaUpdate)"
    }

    val update = getMangaUpdate(manga, chapters, fetchDetails, fetchChapters)
    val updatedManga = if (fetchDetails) update.manga else null
    val chaptersResult = if (fetchChapters) update.chapters else null
    return updatedManga to chaptersResult
}
