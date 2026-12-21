package eu.kanade.domain.sync.repository

import eu.kanade.domain.sync.model.RemoteManga
import eu.kanade.tachiyomi.network.NetworkHelper
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test

class SupabaseRestSyncRepositoryTest {

    private val json = Json {
        encodeDefaults = true
    }

    private fun createRepository(
        handler: (Request) -> Response,
    ): SupabaseRestSyncRepository {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain -> handler(chain.request()) }
            .build()
        val networkHelper = mockk<NetworkHelper>()
        every { networkHelper.client } returns client
        return SupabaseRestSyncRepository(
            networkHelper = networkHelper,
            baseUrlProvider = { "https://example.supabase.co" },
            anonKeyProvider = { "test-anon-key" },
        )
    }

    private fun jsonResponse(request: Request, code: Int, body: String): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "Error")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }

    private fun fakeMangas(start: Int, count: Int): List<RemoteManga> {
        return (start until start + count).map { i ->
            RemoteManga(
                userId = "user-123",
                source = 1L,
                url = "/manga/$i",
                title = "Manga $i",
            )
        }
    }

    @Test
    fun `When table has more than 1000 rows expect pull to paginate across all pages`() = runTest {
        val mangaRanges = mutableListOf<String?>()
        val mangaOrders = mutableListOf<String?>()

        val repository = createRepository { request ->
            val table = request.url.pathSegments.last()
            val range = request.header("Range")
            if (table == "mangas") {
                mangaRanges.add(range)
                mangaOrders.add(request.url.queryParameter("order"))
                request.header("Range-Unit") shouldBe "items"
                when (range) {
                    "0-999" -> jsonResponse(request, 200, json.encodeToString(fakeMangas(0, 1000)))
                    "1000-1999" -> jsonResponse(request, 200, json.encodeToString(fakeMangas(1000, 250)))
                    else -> jsonResponse(request, 200, "[]")
                }
            } else {
                jsonResponse(request, 200, "[]")
            }
        }

        val result = repository.pull(userId = "user-123", sinceEpochSeconds = 0L, accessToken = "token")

        result.isSuccess shouldBe true
        result.getOrThrow().mangas.size shouldBe 1250
        mangaRanges shouldBe listOf("0-999", "1000-1999")
        mangaOrders shouldBe listOf("updated_at.asc", "updated_at.asc")
    }

    @Test
    fun `When total rows is exact multiple of 1000 expect HTTP 416 treated as end of pages`() = runTest {
        val mangaRanges = mutableListOf<String?>()

        val repository = createRepository { request ->
            val table = request.url.pathSegments.last()
            val range = request.header("Range")
            if (table == "mangas") {
                mangaRanges.add(range)
                when (range) {
                    "0-999" -> jsonResponse(request, 200, json.encodeToString(fakeMangas(0, 1000)))
                    "1000-1999" -> jsonResponse(request, 416, """{"code":"PGRST103","message":"Range Not Satisfiable"}""")
                    else -> jsonResponse(request, 200, "[]")
                }
            } else {
                jsonResponse(request, 200, "[]")
            }
        }

        val result = repository.pull(userId = "user-123", sinceEpochSeconds = 0L, accessToken = "token")

        result.isSuccess shouldBe true
        result.getOrThrow().mangas.size shouldBe 1000
        mangaRanges shouldBe listOf("0-999", "1000-1999")
    }

    @Test
    fun `When second page returns server error expect pull failure`() = runTest {
        val repository = createRepository { request ->
            val table = request.url.pathSegments.last()
            val range = request.header("Range")
            if (table == "mangas") {
                when (range) {
                    "0-999" -> jsonResponse(request, 200, json.encodeToString(fakeMangas(0, 1000)))
                    else -> jsonResponse(request, 500, "Internal Server Error")
                }
            } else {
                jsonResponse(request, 200, "[]")
            }
        }

        val result = repository.pull(userId = "user-123", sinceEpochSeconds = 0L, accessToken = "token")

        result.isFailure shouldBe true
    }

    @Test
    fun `When pulling multiple pages expect onProgress emits cumulative count per page`() = runTest {
        val progressEvents = mutableListOf<Pair<String, Int>>()

        val repository = createRepository { request ->
            val table = request.url.pathSegments.last()
            val range = request.header("Range")
            if (table == "mangas") {
                when (range) {
                    "0-999" -> jsonResponse(request, 200, json.encodeToString(fakeMangas(0, 1000)))
                    "1000-1999" -> jsonResponse(request, 200, json.encodeToString(fakeMangas(1000, 250)))
                    else -> jsonResponse(request, 200, "[]")
                }
            } else {
                jsonResponse(request, 200, "[]")
            }
        }

        val result = repository.pull(
            userId = "user-123",
            sinceEpochSeconds = 0L,
            accessToken = "token",
            onProgress = { table, count ->
                if (table == "mangas") progressEvents.add(table to count)
            },
        )

        result.isSuccess shouldBe true
        progressEvents shouldBe listOf("mangas" to 1000, "mangas" to 1250)
    }

    @Test
    fun `When pushing more than 200 rows expect onProgress emits cumulative count per batch`() = runTest {
        val progressEvents = mutableListOf<Pair<String, Int>>()

        val repository = createRepository { request ->
            jsonResponse(request, 201, "")
        }

        val result = repository.push(
            payload = eu.kanade.domain.sync.model.SyncPayload(
                mangas = fakeMangas(0, 450),
            ),
            accessToken = "token",
            onProgress = { table, count -> progressEvents.add(table to count) },
        )

        result.isSuccess shouldBe true
        progressEvents shouldBe listOf(
            "mangas" to 200,
            "mangas" to 400,
            "mangas" to 450,
        )
    }

    @Test
    fun `When pull hits transient SocketTimeoutException expect automatic retry and success`() = runTest {
        var mangaAttempts = 0

        val repository = createRepository { request ->
            val table = request.url.pathSegments.last()
            if (table == "mangas") {
                mangaAttempts++
                if (mangaAttempts == 1) {
                    throw java.net.SocketTimeoutException("Read timed out")
                }
                jsonResponse(request, 200, json.encodeToString(fakeMangas(0, 2)))
            } else {
                jsonResponse(request, 200, "[]")
            }
        }

        val result = repository.pull(userId = "user-123", sinceEpochSeconds = 0L, accessToken = "token")

        result.isSuccess shouldBe true
        result.getOrThrow().mangas.size shouldBe 2
        mangaAttempts shouldBe 2
    }

    @Test
    fun `When cloud has __cloud_sync_last_synced_at expect fetchCloudLastSyncedAt returns timestamp`() = runTest {
        val repository = createRepository { request ->
            request.url.pathSegments.last() shouldBe "user_preferences"
            request.url.queryParameter("select") shouldBe "user_id,preferences"
            request.url.queryParameter("user_id") shouldBe "eq.user-123"
            request.url.queryParameter("limit") shouldBe "1"
            jsonResponse(
                request,
                200,
                """[{"user_id":"user-123","preferences":{"__cloud_sync_last_synced_at":1700000123}}]""",
            )
        }

        val result = repository.fetchCloudLastSyncedAt(userId = "user-123", accessToken = "token")

        result.isSuccess shouldBe true
        result.getOrThrow() shouldBe 1_700_000_123L
    }

    @Test
    fun `When user_preferences row is missing expect fetchCloudLastSyncedAt returns 0`() = runTest {
        val repository = createRepository { request ->
            jsonResponse(request, 200, "[]")
        }

        val result = repository.fetchCloudLastSyncedAt(userId = "user-123", accessToken = "token")

        result.isSuccess shouldBe true
        result.getOrThrow() shouldBe 0L
    }

    @Test
    fun `When user_preferences has no __cloud_sync_last_synced_at key expect fetchCloudLastSyncedAt returns 0`() = runTest {
        val repository = createRepository { request ->
            jsonResponse(
                request,
                200,
                """[{"user_id":"user-123","preferences":{"theme":{"type":"string","value":"dark"}}}]""",
            )
        }

        val result = repository.fetchCloudLastSyncedAt(userId = "user-123", accessToken = "token")

        result.isSuccess shouldBe true
        result.getOrThrow() shouldBe 0L
    }

    @Test
    fun `When fetchCloudLastSyncedAt gets HTTP 401 expect failure`() = runTest {
        val repository = createRepository { request ->
            jsonResponse(request, 401, """{"code":"PGRST303","message":"JWT expired"}""")
        }

        val result = repository.fetchCloudLastSyncedAt(userId = "user-123", accessToken = "expired")

        result.isFailure shouldBe true
    }
}
