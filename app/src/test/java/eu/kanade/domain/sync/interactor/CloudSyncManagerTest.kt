package eu.kanade.domain.sync.interactor

import eu.kanade.domain.auth.model.AuthState
import eu.kanade.domain.auth.model.AuthUser
import eu.kanade.domain.auth.repository.AuthRepository
import eu.kanade.domain.sync.CloudSyncNotifier
import eu.kanade.domain.sync.model.RemoteAnimeCategoryAssignment
import eu.kanade.domain.sync.model.RemoteCategory
import eu.kanade.domain.sync.model.RemoteMangaCategory
import eu.kanade.domain.sync.model.RemoteUserPreferences
import eu.kanade.domain.sync.model.SyncPayload
import eu.kanade.domain.sync.model.SyncStatus
import eu.kanade.domain.sync.repository.CloudSyncRepository
import eu.kanade.domain.sync.service.SyncPreferences
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.data.handlers.anime.AnimeDatabaseHandler
import tachiyomi.data.handlers.manga.MangaDatabaseHandler

class CloudSyncManagerTest {

    private lateinit var authRepository: AuthRepository
    private lateinit var cloudSyncRepository: CloudSyncRepository
    private lateinit var syncPreferences: SyncPreferences
    private lateinit var lastSyncedPreference: Preference<Long>
    private lateinit var mangaHandler: MangaDatabaseHandler
    private lateinit var animeHandler: AnimeDatabaseHandler
    private lateinit var preferenceStore: PreferenceStore
    private lateinit var notifier: CloudSyncNotifier
    private lateinit var authStateFlow: MutableStateFlow<AuthState>
    private lateinit var cloudSyncManager: CloudSyncManager

    private val testUser = AuthUser(
        id = "user-123",
        email = "test@example.com",
        displayName = "Test User",
        createdAt = 1_700_000_000_000L,
    )

    @BeforeEach
    fun beforeEach() {
        authStateFlow = MutableStateFlow(AuthState.SignedIn(testUser, "expired-token"))
        authRepository = mockk()
        every { authRepository.state } returns authStateFlow

        cloudSyncRepository = mockk()
        coEvery { cloudSyncRepository.fetchCloudLastSyncedAt(any(), any()) } returns Result.success(100L)

        lastSyncedPreference = mockk(relaxed = true)
        every { lastSyncedPreference.get() } returns 100L

        syncPreferences = mockk()
        every { syncPreferences.lastSyncedAtEpochSeconds() } returns lastSyncedPreference

        mangaHandler = mockk()
        coEvery { mangaHandler.await<Any>(inTransaction = true, block = any()) } returns Unit
        coEvery { mangaHandler.await<Any>(inTransaction = false, block = any()) } returnsMany listOf(
            SyncPayload(),
            emptyList<RemoteCategory>() to emptyList<RemoteMangaCategory>(),
        )

        animeHandler = mockk()
        coEvery { animeHandler.await<Any>(inTransaction = true, block = any()) } returns Unit
        coEvery { animeHandler.await<Any>(inTransaction = false, block = any()) } returnsMany listOf(
            SyncPayload(),
            emptyList<RemoteCategory>() to emptyList<RemoteAnimeCategoryAssignment>(),
        )

        preferenceStore = mockk(relaxed = true)
        every { preferenceStore.getAll() } returns emptyMap<String, Any>()

        notifier = mockk(relaxed = true)

        cloudSyncManager = CloudSyncManager(
            authRepository = authRepository,
            cloudSyncRepository = cloudSyncRepository,
            syncPreferences = syncPreferences,
            mangaHandler = mangaHandler,
            animeHandler = animeHandler,
            preferenceStore = preferenceStore,
            notifier = notifier,
        )
    }

    @Test
    fun `When signed out expect failure without calling cloud`() = runTest {
        authStateFlow.value = AuthState.SignedOut

        val result = cloudSyncManager.syncNow()

        result.isFailure shouldBe true
        result.exceptionOrNull()?.message shouldBe "Sign in before syncing."
        coVerify(exactly = 0) { cloudSyncRepository.pull(any(), any(), any(), any()) }
        coVerify(exactly = 0) { cloudSyncRepository.push(any(), any(), any()) }
        verify(exactly = 0) { notifier.showProgress(any(), any(), any(), any()) }
    }

    @Test
    fun `When pull and push succeed expect success status and complete notification`() = runTest {
        authStateFlow.value = AuthState.SignedIn(testUser, "valid-token")
        coEvery { cloudSyncRepository.pull("user-123", 100L, "valid-token", any()) } returns Result.success(SyncPayload())
        coEvery { cloudSyncRepository.push(any(), "valid-token", any()) } returns Result.success(Unit)

        val result = cloudSyncManager.syncNow()

        result.isSuccess shouldBe true
        cloudSyncManager.status.value.shouldBeInstanceOf<SyncStatus.Success>()
        coVerify(exactly = 0) { authRepository.refreshSession() }
        verify { lastSyncedPreference.set(any()) }
        verify { notifier.showComplete(any()) }
    }

    @Test
    fun `When pull returns PGRST303 JWT expired expect refresh and retry with new token`() = runTest {
        coEvery { cloudSyncRepository.pull("user-123", 100L, "expired-token", any()) } returns Result.failure(
            IllegalStateException("Pull failed for mangas (HTTP 401): {\"code\":\"PGRST303\",\"message\":\"JWT expired\"}"),
        )
        coEvery { authRepository.refreshSession() } returns Result.success("fresh-token")
        coEvery { cloudSyncRepository.pull("user-123", 100L, "fresh-token", any()) } returns Result.success(SyncPayload())
        coEvery { cloudSyncRepository.push(any(), "fresh-token", any()) } returns Result.success(Unit)

        val result = cloudSyncManager.syncNow()

        result.isSuccess shouldBe true
        cloudSyncManager.status.value.shouldBeInstanceOf<SyncStatus.Success>()
        coVerify(exactly = 1) { authRepository.refreshSession() }
        coVerify(exactly = 1) { cloudSyncRepository.pull("user-123", 100L, "expired-token", any()) }
        coVerify(exactly = 1) { cloudSyncRepository.pull("user-123", 100L, "fresh-token", any()) }
        coVerify(exactly = 1) { cloudSyncRepository.push(any(), "fresh-token", any()) }
        verify { notifier.showComplete(any()) }
    }

    @Test
    fun `When pull returns 401 and refresh fails expect error without retry`() = runTest {
        coEvery { cloudSyncRepository.pull("user-123", 100L, "expired-token", any()) } returns Result.failure(
            IllegalStateException("Pull failed for mangas (HTTP 401): JWT expired"),
        )
        coEvery { authRepository.refreshSession() } returns Result.failure(
            IllegalStateException("Session expired. Please sign in again."),
        )

        val result = cloudSyncManager.syncNow()

        result.isFailure shouldBe true
        val status = cloudSyncManager.status.value
        status.shouldBeInstanceOf<SyncStatus.Error>()
        status.message shouldBe "Session expired. Please sign in again."
        coVerify(exactly = 1) { authRepository.refreshSession() }
        coVerify(exactly = 1) { cloudSyncRepository.pull("user-123", 100L, "expired-token", any()) }
        coVerify(exactly = 0) { cloudSyncRepository.push(any(), any(), any()) }
        verify { notifier.showError("Session expired. Please sign in again.") }
    }

    @Test
    fun `When push returns JWT expired expect refresh and push retry with new token`() = runTest {
        authStateFlow.value = AuthState.SignedIn(testUser, "almost-expired-token")
        coEvery { cloudSyncRepository.pull("user-123", 100L, "almost-expired-token", any()) } returns Result.success(SyncPayload())
        coEvery { cloudSyncRepository.push(any(), "almost-expired-token", any()) } returns Result.failure(
            IllegalStateException("Push failed for mangas (HTTP 401): JWT expired"),
        )
        coEvery { authRepository.refreshSession() } returns Result.success("fresh-token")
        coEvery { cloudSyncRepository.push(any(), "fresh-token", any()) } returns Result.success(Unit)

        val result = cloudSyncManager.syncNow()

        result.isSuccess shouldBe true
        cloudSyncManager.status.value.shouldBeInstanceOf<SyncStatus.Success>()
        coVerify(exactly = 1) { authRepository.refreshSession() }
        coVerify(exactly = 1) { cloudSyncRepository.push(any(), "almost-expired-token", any()) }
        coVerify(exactly = 1) { cloudSyncRepository.push(any(), "fresh-token", any()) }
        verify { notifier.showComplete(any()) }
    }

    @Test
    fun `When pull returns non-auth error expect no refresh attempt`() = runTest {
        authStateFlow.value = AuthState.SignedIn(testUser, "valid-token")
        coEvery { cloudSyncRepository.pull("user-123", 100L, "valid-token", any()) } returns Result.failure(
            IllegalStateException("Pull failed for mangas (HTTP 500): Internal server error"),
        )

        val result = cloudSyncManager.syncNow()

        result.isFailure shouldBe true
        cloudSyncManager.status.value.shouldBeInstanceOf<SyncStatus.Error>()
        coVerify(exactly = 0) { authRepository.refreshSession() }
        verify { notifier.showError(any()) }
    }

    @Test
    fun `When pulling remote preferences expect non-private keys applied and private or auth keys skipped`() = runTest {
        authStateFlow.value = AuthState.SignedIn(testUser, "valid-token")
        val remotePrefs = RemoteUserPreferences(
            userId = "user-123",
            preferences = buildJsonObject {
                put(
                    "show_badges",
                    buildJsonObject {
                        put("type", "boolean")
                        put("value", true)
                    },
                )
                put(
                    "theme",
                    buildJsonObject {
                        put("type", "string")
                        put("value", "dark")
                    },
                )
                put(
                    Preference.privateKey("secret"),
                    buildJsonObject {
                        put("type", "string")
                        put("value", "nope")
                    },
                )
                put(
                    Preference.appStateKey("last_check"),
                    buildJsonObject {
                        put("type", "long")
                        put("value", 999L)
                    },
                )
                put(
                    "auth_session_token",
                    buildJsonObject {
                        put("type", "string")
                        put("value", "hijack")
                    },
                )
                put(
                    "cloud_sync_last_synced_at",
                    buildJsonObject {
                        put("type", "long")
                        put("value", 999L)
                    },
                )
            },
        )
        val boolPref = mockk<Preference<Boolean>>(relaxed = true)
        val stringPref = mockk<Preference<String>>(relaxed = true)
        every { preferenceStore.getBoolean("show_badges", any()) } returns boolPref
        every { preferenceStore.getString("theme", any()) } returns stringPref

        coEvery { cloudSyncRepository.pull("user-123", 100L, "valid-token", any()) } returns Result.success(
            SyncPayload(userPreferences = remotePrefs),
        )
        coEvery { cloudSyncRepository.push(any(), "valid-token", any()) } returns Result.success(Unit)

        val result = cloudSyncManager.syncNow()

        result.isSuccess shouldBe true
        verify { boolPref.set(true) }
        verify { stringPref.set("dark") }
        verify(exactly = 0) { preferenceStore.getString(Preference.privateKey("secret"), any()) }
        verify(exactly = 0) { preferenceStore.getLong(Preference.appStateKey("last_check"), any()) }
        verify(exactly = 0) { preferenceStore.getString("auth_session_token", any()) }
        verify(exactly = 0) { preferenceStore.getLong("cloud_sync_last_synced_at", any()) }
    }

    @Test
    fun `When pushing local preferences expect private, appState, and auth keys excluded`() = runTest {
        authStateFlow.value = AuthState.SignedIn(testUser, "valid-token")
        every { preferenceStore.getAll() } returns mapOf(
            "theme" to "dark",
            "font_size" to 14,
            Preference.privateKey("secret") to "hidden",
            Preference.appStateKey("state") to 42L,
            "auth_refresh_token" to "tok",
            "cloud_sync_last_synced_at" to 123L,
        )

        val payloadSlot = slot<SyncPayload>()
        coEvery { cloudSyncRepository.pull("user-123", 100L, "valid-token", any()) } returns Result.success(SyncPayload())
        coEvery { cloudSyncRepository.push(capture(payloadSlot), "valid-token", any()) } returns Result.success(Unit)

        val result = cloudSyncManager.syncNow()

        result.isSuccess shouldBe true
        val encoded = payloadSlot.captured.userPreferences?.preferences ?: error("Expected userPreferences")
        encoded.keys shouldBe setOf("__cloud_sync_last_synced_at", "theme", "font_size")
        encoded["theme"]?.jsonObject?.get("type")?.jsonPrimitive?.content shouldBe "string"
        encoded["theme"]?.jsonObject?.get("value")?.jsonPrimitive?.content shouldBe "dark"
        encoded["font_size"]?.jsonObject?.get("type")?.jsonPrimitive?.content shouldBe "int"
        encoded["font_size"]?.jsonObject?.get("value")?.jsonPrimitive?.content shouldBe "14"
    }

    @Test
    fun `When pulling remote categories expect category counts recorded in SyncResult`() = runTest {
        authStateFlow.value = AuthState.SignedIn(testUser, "valid-token")
        coEvery { cloudSyncRepository.pull("user-123", 100L, "valid-token", any()) } returns Result.success(
            SyncPayload(
                mangaCategories = listOf(RemoteCategory(userId = "user-123", name = "Favorites")),
                animeCategories = listOf(
                    RemoteCategory(userId = "user-123", name = "Watching"),
                    RemoteCategory(userId = "user-123", name = "Completed"),
                ),
            ),
        )
        coEvery { cloudSyncRepository.push(any(), "valid-token", any()) } returns Result.success(Unit)

        val result = cloudSyncManager.syncNow()

        result.isSuccess shouldBe true
        val syncResult = (cloudSyncManager.status.value as SyncStatus.Success).result
        syncResult.pulledMangaCategories shouldBe 1
        syncResult.pulledAnimeCategories shouldBe 2
        syncResult.preferencesSynced shouldBe true
    }

    @Test
    fun `When pull and push emit progress expect notification shows live counts`() = runTest {
        authStateFlow.value = AuthState.SignedIn(testUser, "valid-token")
        coEvery { cloudSyncRepository.pull("user-123", 100L, "valid-token", any()) } answers {
            val onProgress = arg<((String, Int) -> Unit)?>(3)
            onProgress?.invoke("mangas", 200)
            onProgress?.invoke("chapters", 1000)
            Result.success(SyncPayload())
        }
        coEvery { cloudSyncRepository.push(any(), "valid-token", any()) } answers {
            val onProgress = arg<((String, Int) -> Unit)?>(2)
            onProgress?.invoke("user_preferences", 1)
            Result.success(Unit)
        }

        val result = cloudSyncManager.syncNow()

        result.isSuccess shouldBe true
        verify { notifier.showProgress("Pulling mangas... (200 pulled)", any(), 100, false) }
        verify { notifier.showProgress("Pulling chapters... (1200 pulled)", any(), 100, false) }
        verify { notifier.showProgress("Pushing user_preferences... (1 / 1 pushed)", any(), 100, false) }
    }

    @Test
    fun `When cloud last synced timestamp differs from local expect full sync from epoch zero`() = runTest {
        authStateFlow.value = AuthState.SignedIn(testUser, "valid-token")
        every { lastSyncedPreference.get() } returns 100L
        coEvery { cloudSyncRepository.fetchCloudLastSyncedAt("user-123", "valid-token") } returns Result.success(250L)
        coEvery { cloudSyncRepository.pull("user-123", 0L, "valid-token", any()) } returns Result.success(SyncPayload())
        coEvery { cloudSyncRepository.push(any(), "valid-token", any()) } returns Result.success(Unit)

        val result = cloudSyncManager.syncNow()

        result.isSuccess shouldBe true
        coVerify(exactly = 1) { cloudSyncRepository.pull("user-123", 0L, "valid-token", any()) }
        verify { notifier.showComplete(any()) }
    }

    @Test
    fun `When cloud last synced timestamp is zero expect full sync from epoch zero`() = runTest {
        authStateFlow.value = AuthState.SignedIn(testUser, "valid-token")
        every { lastSyncedPreference.get() } returns 100L
        coEvery { cloudSyncRepository.fetchCloudLastSyncedAt("user-123", "valid-token") } returns Result.success(0L)
        coEvery { cloudSyncRepository.pull("user-123", 0L, "valid-token", any()) } returns Result.success(SyncPayload())
        coEvery { cloudSyncRepository.push(any(), "valid-token", any()) } returns Result.success(Unit)

        val result = cloudSyncManager.syncNow()

        result.isSuccess shouldBe true
        coVerify(exactly = 1) { cloudSyncRepository.pull("user-123", 0L, "valid-token", any()) }
        verify { notifier.showComplete(any()) }
    }

    @Test
    fun `When fetchCloudLastSyncedAt returns 401 expect token refresh and retry`() = runTest {
        every { lastSyncedPreference.get() } returns 100L
        coEvery { cloudSyncRepository.fetchCloudLastSyncedAt("user-123", "expired-token") } returns Result.failure(
            IllegalStateException("Failed to fetch cloud last synced timestamp (HTTP 401): JWT expired"),
        )
        coEvery { authRepository.refreshSession() } returns Result.success("fresh-token")
        coEvery { cloudSyncRepository.fetchCloudLastSyncedAt("user-123", "fresh-token") } returns Result.success(100L)
        coEvery { cloudSyncRepository.pull("user-123", 100L, "fresh-token", any()) } returns Result.success(SyncPayload())
        coEvery { cloudSyncRepository.push(any(), "fresh-token", any()) } returns Result.success(Unit)

        val result = cloudSyncManager.syncNow()

        result.isSuccess shouldBe true
        coVerify(exactly = 1) { authRepository.refreshSession() }
        coVerify(exactly = 1) { cloudSyncRepository.fetchCloudLastSyncedAt("user-123", "expired-token") }
        coVerify(exactly = 1) { cloudSyncRepository.fetchCloudLastSyncedAt("user-123", "fresh-token") }
        coVerify(exactly = 1) { cloudSyncRepository.pull("user-123", 100L, "fresh-token", any()) }
        coVerify(exactly = 1) { cloudSyncRepository.push(any(), "fresh-token", any()) }
    }
}
