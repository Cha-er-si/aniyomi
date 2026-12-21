package eu.kanade.domain.auth.repository

import eu.kanade.domain.auth.model.AuthState
import eu.kanade.domain.auth.model.AuthUser
import kotlinx.coroutines.flow.StateFlow

/**
 * Provider-agnostic authentication contract.
 * Currently backed by [LocalAuthRepository] for offline/local use; swap the DI binding in
 * `DomainModule` to connect a cloud provider (e.g., Supabase Auth) later without changing callers.
 */
interface AuthRepository {
    val state: StateFlow<AuthState>

    val currentUserId: String?
        get() = (state.value as? AuthState.SignedIn)?.user?.id

    suspend fun signUp(
        email: String,
        password: String,
        displayName: String? = null,
    ): Result<AuthUser>

    suspend fun signIn(
        email: String,
        password: String,
    ): Result<AuthUser>

    suspend fun signOut(): Result<Unit>

    suspend fun updateProfile(displayName: String?): Result<AuthUser>

    suspend fun refreshSession(): Result<String> =
        Result.failure(UnsupportedOperationException("Session refresh is not supported."))
}
