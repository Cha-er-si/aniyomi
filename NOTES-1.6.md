# Notes - Extensions-lib 1.6 (KeiSource) Support & Memo Persistence

## 1. Extensions-lib 1.6 (`KeiSource`) Support
- **`MangaSource.getMangaUpdate` Signature**: Declared 4-argument `suspend fun getMangaUpdate(manga, chapters, fetchDetails, fetchChapters): SMangaUpdate` in `MangaSource` with a default fallback implementation (`getMangaDetails` + `getChapterList`).
- **`SMangaUpdate`**: Added `SMangaUpdate(val manga: SManga, val chapters: List<SChapter>)` (non-nullable fields, no defaults).
- **Virtual Dispatch**: 1.6 sources override `getMangaUpdate` directly, while legacy 1.4 sources inherit the default fallback. `MangaSourceExtensions.fetchMangaUpdatePair` dispatches directly to `getMangaUpdate` and logs the JVM method check with `parameterCount == 5` (4 declared parameters + synthetic `Continuation`).
- **URL Resolution**: `absoluteUrl` in `HttpSource` handles absolute `http://`/`https://` URLs, leading-slash paths, and raw IDs/relative paths (preventing malformed hosts like `www.mangaread.org4212`).

## 2. Manga, Chapter, Anime & Episode Memo Persistence
- **Schema & Migration**: Added migration `33.sqm` adding `memo BLOB NOT NULL DEFAULT X'7B7D'` to both `mangas` and `chapters` tables (matching the `BLOB AS JsonObject` column declarations in `mangas.sq` and `chapters.sq`).
- **Source, Domain & Data Mappers**: Added `memo: JsonObject` to `Manga`, `MangaUpdate`, `Chapter`, `ChapterUpdate`, `SManga`, and `SChapter` (KDoc `@since extensions-lib 17`, copied in `copy()` / `copyFrom()`). Updated SQLDelight queries, `MangaMapper`, `MangaRepositoryImpl`, and `ChapterRepositoryImpl`. `MemoColumnAdapter` is also wired into `AnimeRepositoryImpl` and `EpisodeRepositoryImpl`.
- **Update Sync Paths**:
  - `ShouldUpdateDbChapter`: Added `dbChapter.memo != sourceChapter.memo` so memo-only changes trigger an update.
  - `SyncChaptersWithSource`: Copies `memo = chapter.memo` onto `toChangeChapter` when updating existing chapters.
  - `UpdateManga`: Passes `memo = remoteManga.memo` in `MangaUpdate(...)` inside `awaitUpdateFromSource`.
  - `Manga.toSManga()`: Copies `update_strategy = updateStrategy` alongside `memo`.
- **Backup & Restore**: Added `memo: ByteArray = JsonObjectEmptyBytes` with `MemoColumnAdapter` encode/decode to `BackupManga` (`@ProtoNumber(112)`), `BackupChapter` (`@ProtoNumber(13)`), and `MangaBackupCreator`, matching `BackupAnime`, `BackupEpisode`, `AnimeBackupCreator`, `AnimeRestorer`, and `MangaRestorer`.
- **Robust `MemoColumnAdapter`**: Configured lenient JSON parsing (`ignoreUnknownKeys = true`, `isLenient = true`), trimmed trailing null/space padding (`'\u0000'`, `' '`), and added a safe fallback returning `JsonObject(emptyMap())` on decode failure to prevent deserialization crashes.

## 3. Verification
- **Note**: Earlier build (`assembleDebug`) and unit tests (`testDebugUnitTest`) passed prior to the latest memo update and backup fixes; re-run them to verify the new changes.
