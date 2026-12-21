package eu.kanade.domain.auth.model

import kotlinx.serialization.Serializable

/**
 * Cloud-ready user model matching standard auth providers (e.g., Supabase Auth, Firebase Auth).
 * [id] is a UUID string so rows created locally can map cleanly to remote `user_id` columns.
 */
@Serializable
data class AuthUser(
    val id: String,
    val email: String,
    val displayName: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

sealed interface AuthState {
    data object SignedOut : AuthState

    data class SignedIn(
        val user: AuthUser,
        val sessionToken: String? = null,
    ) : AuthState
}
