package eu.kanade.domain.auth.repository

import eu.kanade.domain.auth.model.AuthState
import eu.kanade.domain.auth.model.AuthUser
import eu.kanade.domain.auth.service.AuthPreferences
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import logcat.LogPriority
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.util.system.logcat
import java.time.Instant

/**
 * Supabase Auth (GoTrue REST) implementation of [AuthRepository].
 * Reads `SUPABASE_URL` and `SUPABASE_ANON_KEY` from [BuildConfig] (loaded from `local.properties`).
 */
class SupabaseAuthRepository(
    private val networkHelper: NetworkHelper,
    private val authPreferences: AuthPreferences,
) : AuthRepository {

    private val mutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
    }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val _state = MutableStateFlow(loadInitialState())
    override val state: StateFlow<AuthState> = _state.asStateFlow()

    override suspend fun signUp(
        email: String,
        password: String,
        displayName: String?,
    ): Result<AuthUser> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val (baseUrl, anonKey) = requireConfig()
                val cleanEmail = email.trim()
                require(cleanEmail.isNotBlank() && cleanEmail.contains("@")) {
                    "Enter a valid email address."
                }
                require(password.length >= MIN_PASSWORD_LENGTH) {
                    "Password must be at least $MIN_PASSWORD_LENGTH characters."
                }

                val payload = buildJsonObject {
                    put("email", cleanEmail)
                    put("password", password)
                    val name = displayName?.trim()?.ifBlank { null }
                    if (name != null) {
                        put(
                            "data",
                            buildJsonObject {
                                put("display_name", name)
                            },
                        )
                    }
                }

                val request = Request.Builder()
                    .url("$baseUrl/auth/v1/signup")
                    .header("apikey", anonKey)
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody(jsonMediaType))
                    .build()

                val authResponse = executeAuthRequest(request)
                val remoteUser = authResponse.user
                    ?: error("Account created. Check your email to confirm before signing in.")
                val accessToken = authResponse.accessToken
                    ?: error("Account created. Confirm your email before signing in.")

                val user = remoteUser.toAuthUser()
                persistSession(user, accessToken, authResponse.refreshToken)
                user
            }.onFailure { error ->
                logcat(LogPriority.ERROR, error) {
                    "SupabaseAuth.signUp failed (${error.javaClass.simpleName}): ${error.message}"
                }
            }
        }
    }

    override suspend fun signIn(
        email: String,
        password: String,
    ): Result<AuthUser> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val (baseUrl, anonKey) = requireConfig()
                val cleanEmail = email.trim()
                require(cleanEmail.isNotBlank() && password.isNotEmpty()) {
                    "Email and password are required."
                }

                val payload = buildJsonObject {
                    put("email", cleanEmail)
                    put("password", password)
                }

                val request = Request.Builder()
                    .url("$baseUrl/auth/v1/token?grant_type=password")
                    .header("apikey", anonKey)
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody(jsonMediaType))
                    .build()

                val authResponse = executeAuthRequest(request)
                val remoteUser = authResponse.user ?: error("Sign in failed: missing user data.")
                val accessToken = authResponse.accessToken ?: error("Sign in failed: missing session token.")

                val user = remoteUser.toAuthUser()
                persistSession(user, accessToken, authResponse.refreshToken)
                user
            }.onFailure { error ->
                logcat(LogPriority.ERROR, error) {
                    "SupabaseAuth.signIn failed (${error.javaClass.simpleName}): ${error.message}"
                }
            }
        }
    }

    override suspend fun signOut(): Result<Unit> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val baseUrl = BuildConfig.SUPABASE_URL.trim().trimEnd('/')
                val anonKey = BuildConfig.SUPABASE_ANON_KEY.trim()
                val token = authPreferences.sessionToken().get()

                if (baseUrl.isNotBlank() && anonKey.isNotBlank() && token.isNotBlank()) {
                    val request = Request.Builder()
                        .url("$baseUrl/auth/v1/logout")
                        .header("apikey", anonKey)
                        .header("Authorization", "Bearer $token")
                        .post("{}".toRequestBody(jsonMediaType))
                        .build()
                    runCatching {
                        networkHelper.client.newCall(request).execute().close()
                    }.onFailure { error ->
                        logcat(LogPriority.WARN, error) {
                            "SupabaseAuth.signOut remote logout failed (${error.javaClass.simpleName}): ${error.message}"
                        }
                    }
                }

                authPreferences.clearSession()
                _state.value = AuthState.SignedOut
            }.onFailure { error ->
                logcat(LogPriority.ERROR, error) {
                    "SupabaseAuth.signOut failed (${error.javaClass.simpleName}): ${error.message}"
                }
            }
        }
    }

    override suspend fun updateProfile(displayName: String?): Result<AuthUser> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val (baseUrl, anonKey) = requireConfig()
                val currentState = _state.value as? AuthState.SignedIn
                    ?: error("No user is signed in.")
                val token = currentState.sessionToken?.takeIf { it.isNotBlank() }
                    ?: error("Session expired. Please sign in again.")

                val cleanName = displayName?.trim()?.ifBlank { null }
                val payload = buildJsonObject {
                    put(
                        "data",
                        buildJsonObject {
                            put("display_name", cleanName ?: "")
                        },
                    )
                }

                val request = Request.Builder()
                    .url("$baseUrl/auth/v1/user")
                    .header("apikey", anonKey)
                    .header("Authorization", "Bearer $token")
                    .header("Content-Type", "application/json")
                    .put(payload.toString().toRequestBody(jsonMediaType))
                    .build()

                networkHelper.client.newCall(request).execute().use { response ->
                    val body = response.body.string()
                    if (!response.isSuccessful) {
                        error(parseErrorMessage(body, response.code))
                    }
                    val remoteUser = json.decodeFromString<SupabaseUser>(body)
                    val updatedUser = remoteUser.toAuthUser()
                    persistSession(
                        user = updatedUser,
                        accessToken = token,
                        refreshToken = authPreferences.refreshToken().get().ifBlank { null },
                    )
                    updatedUser
                }
            }.onFailure { error ->
                logcat(LogPriority.ERROR, error) {
                    "SupabaseAuth.updateProfile failed (${error.javaClass.simpleName}): ${error.message}"
                }
            }
        }
    }

    override suspend fun refreshSession(): Result<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val (baseUrl, anonKey) = requireConfig()
                val refreshToken = authPreferences.refreshToken().get().trim()
                require(refreshToken.isNotBlank()) {
                    "Session expired. Please sign in again."
                }

                val payload = buildJsonObject {
                    put("refresh_token", refreshToken)
                }

                val request = Request.Builder()
                    .url("$baseUrl/auth/v1/token?grant_type=refresh_token")
                    .header("apikey", anonKey)
                    .header("Content-Type", "application/json")
                    .post(payload.toString().toRequestBody(jsonMediaType))
                    .build()

                val authResponse = executeAuthRequest(request)
                val newAccessToken = authResponse.accessToken
                    ?: error("Session refresh failed: missing access token.")

                val currentUser = (state.value as? AuthState.SignedIn)?.user
                val user = authResponse.user?.toAuthUser()
                    ?: currentUser
                    ?: error("Session refresh failed: missing user data.")

                persistSession(user, newAccessToken, authResponse.refreshToken)
                newAccessToken
            }.onFailure { error ->
                logcat(LogPriority.ERROR, error) {
                    "SupabaseAuth.refreshSession failed (${error.javaClass.simpleName}): ${error.message}"
                }
            }
        }
    }

    private fun requireConfig(): Pair<String, String> {
        val baseUrl = BuildConfig.SUPABASE_URL.trim().trimEnd('/')
        val anonKey = BuildConfig.SUPABASE_ANON_KEY.trim()
        require(baseUrl.isNotBlank() && anonKey.isNotBlank()) {
            "Supabase is not configured. Add SUPABASE_URL and SUPABASE_ANON_KEY to local.properties and rebuild."
        }
        return baseUrl to anonKey
    }

    private fun executeAuthRequest(request: Request): SupabaseAuthResponse {
        val path = request.url.encodedPath
        networkHelper.client.newCall(request).execute().use { response ->
            val body = response.body.string()
            if (!response.isSuccessful) {
                val message = parseErrorMessage(body, response.code)
                logcat(LogPriority.ERROR) {
                    "SupabaseAuth $path failed (HTTP ${response.code}): $message"
                }
                error(message)
            }
            return json.decodeFromString(body)
        }
    }

    private fun parseErrorMessage(body: String, code: Int): String {
        return try {
            val error = json.decodeFromString<SupabaseError>(body)
            error.msg ?: error.errorDescription ?: error.message ?: "Authentication failed (HTTP $code)."
        } catch (_: Exception) {
            "Authentication failed (HTTP $code)."
        }
    }

    private fun loadInitialState(): AuthState {
        val id = authPreferences.currentUserId().get()
        val email = authPreferences.currentUserEmail().get()
        if (id.isBlank() || email.isBlank()) {
            return AuthState.SignedOut
        }
        val user = AuthUser(
            id = id,
            email = email,
            displayName = authPreferences.currentUserDisplayName().get().ifBlank { null },
            createdAt = authPreferences.currentUserCreatedAt().get(),
        )
        val token = authPreferences.sessionToken().get().ifBlank { null }
        return AuthState.SignedIn(user, token)
    }

    private fun persistSession(
        user: AuthUser,
        accessToken: String,
        refreshToken: String?,
    ) {
        authPreferences.currentUserId().set(user.id)
        authPreferences.currentUserEmail().set(user.email)
        authPreferences.currentUserDisplayName().set(user.displayName.orEmpty())
        authPreferences.currentUserCreatedAt().set(user.createdAt)
        authPreferences.sessionToken().set(accessToken)
        if (!refreshToken.isNullOrBlank()) {
            authPreferences.refreshToken().set(refreshToken)
        }
        _state.value = AuthState.SignedIn(user, accessToken)
    }

    private fun SupabaseUser.toAuthUser(): AuthUser {
        val createdMillis = runCatching {
            createdAt?.let { Instant.parse(it).toEpochMilli() }
        }.getOrNull() ?: System.currentTimeMillis()
        val name = userMetadata?.get("display_name")?.jsonPrimitive?.contentOrNull?.ifBlank { null }
        return AuthUser(
            id = id,
            email = email.orEmpty(),
            displayName = name,
            createdAt = createdMillis,
        )
    }

    @Serializable
    private data class SupabaseAuthResponse(
        @SerialName("access_token") val accessToken: String? = null,
        @SerialName("refresh_token") val refreshToken: String? = null,
        val user: SupabaseUser? = null,
    )

    @Serializable
    private data class SupabaseUser(
        val id: String,
        val email: String? = null,
        @SerialName("created_at") val createdAt: String? = null,
        @SerialName("user_metadata") val userMetadata: JsonObject? = null,
    )

    @Serializable
    private data class SupabaseError(
        val msg: String? = null,
        val message: String? = null,
        @SerialName("error_description") val errorDescription: String? = null,
    )

    private companion object {
        const val MIN_PASSWORD_LENGTH = 6
    }
}
