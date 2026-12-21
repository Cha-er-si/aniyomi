package eu.kanade.domain.auth.repository

import eu.kanade.domain.auth.model.AuthState
import eu.kanade.domain.auth.model.AuthUser
import eu.kanade.domain.auth.service.AuthPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.UUID

/**
 * Local implementation of [AuthRepository] backed by [AuthPreferences].
 * Stores salted SHA-256 password hashes instead of plaintext passwords.
 */
class LocalAuthRepository(
    private val authPreferences: AuthPreferences,
) : AuthRepository {

    private val mutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
    }

    private val _state = MutableStateFlow(loadInitialState())
    override val state: StateFlow<AuthState> = _state.asStateFlow()

    override suspend fun signUp(
        email: String,
        password: String,
        displayName: String?,
    ): Result<AuthUser> = mutex.withLock {
        runCatching {
            val normalizedEmail = normalizeEmail(email)
            require(isValidEmail(normalizedEmail)) { "Enter a valid email address." }
            require(password.length >= MIN_PASSWORD_LENGTH) {
                "Password must be at least $MIN_PASSWORD_LENGTH characters."
            }

            val accounts = loadAccounts().toMutableMap()
            if (normalizedEmail in accounts) {
                error("An account with this email already exists.")
            }

            val saltBytes = ByteArray(SALT_BYTE_COUNT).also(SecureRandom()::nextBytes)
            val salt = Base64.getEncoder().encodeToString(saltBytes)
            val hash = hashPassword(password, saltBytes)
            val user = AuthUser(
                id = UUID.randomUUID().toString(),
                email = normalizedEmail,
                displayName = displayName?.trim()?.ifBlank { null },
                createdAt = System.currentTimeMillis(),
            )

            accounts[normalizedEmail] = StoredAccount(
                user = user,
                salt = salt,
                passwordHash = hash,
            )
            saveAccounts(accounts)
            persistSession(user)
            user
        }
    }

    override suspend fun signIn(
        email: String,
        password: String,
    ): Result<AuthUser> = mutex.withLock {
        runCatching {
            val normalizedEmail = normalizeEmail(email)
            require(isValidEmail(normalizedEmail)) { "Enter a valid email address." }
            require(password.isNotEmpty()) { "Password is required." }

            val account = loadAccounts()[normalizedEmail]
                ?: error("Invalid email or password.")

            val saltBytes = Base64.getDecoder().decode(account.salt)
            val expectedHash = Base64.getDecoder().decode(account.passwordHash)
            val actualHash = hashPasswordBytes(password, saltBytes)

            if (!MessageDigest.isEqual(expectedHash, actualHash)) {
                error("Invalid email or password.")
            }

            persistSession(account.user)
            account.user
        }
    }

    override suspend fun signOut(): Result<Unit> = mutex.withLock {
        runCatching {
            authPreferences.clearSession()
            _state.value = AuthState.SignedOut
        }
    }

    override suspend fun updateProfile(displayName: String?): Result<AuthUser> = mutex.withLock {
        runCatching {
            val current = (_state.value as? AuthState.SignedIn)?.user
                ?: error("No user is signed in.")

            val updatedUser = current.copy(displayName = displayName?.trim()?.ifBlank { null })
            val accounts = loadAccounts().toMutableMap()
            val stored = accounts[current.email]
            if (stored != null) {
                accounts[current.email] = stored.copy(user = updatedUser)
                saveAccounts(accounts)
            }

            val token = authPreferences.sessionToken().get().ifBlank { null }
            authPreferences.currentUserDisplayName().set(updatedUser.displayName.orEmpty())
            _state.value = AuthState.SignedIn(updatedUser, token)
            updatedUser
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

    private fun persistSession(user: AuthUser) {
        val token = UUID.randomUUID().toString()
        authPreferences.currentUserId().set(user.id)
        authPreferences.currentUserEmail().set(user.email)
        authPreferences.currentUserDisplayName().set(user.displayName.orEmpty())
        authPreferences.currentUserCreatedAt().set(user.createdAt)
        authPreferences.sessionToken().set(token)
        _state.value = AuthState.SignedIn(user, token)
    }

    private fun loadAccounts(): Map<String, StoredAccount> {
        return try {
            val raw = authPreferences.localAccountsJson().get()
            if (raw.isBlank() || raw == "{}") {
                emptyMap()
            } else {
                json.decodeFromString<Map<String, StoredAccount>>(raw)
            }
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun saveAccounts(accounts: Map<String, StoredAccount>) {
        authPreferences.localAccountsJson().set(json.encodeToString(accounts))
    }

    private fun normalizeEmail(email: String): String = email.trim().lowercase(Locale.ROOT)

    private fun isValidEmail(email: String): Boolean {
        val at = email.indexOf('@')
        val dot = email.lastIndexOf('.')
        return at > 0 && dot > at + 1 && dot < email.lastIndex
    }

    private fun hashPassword(password: String, salt: ByteArray): String {
        return Base64.getEncoder().encodeToString(hashPasswordBytes(password, salt))
    }

    private fun hashPasswordBytes(password: String, salt: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        return digest.digest(password.toByteArray(Charsets.UTF_8))
    }

    @Serializable
    private data class StoredAccount(
        val user: AuthUser,
        val salt: String,
        val passwordHash: String,
    )

    private companion object {
        const val MIN_PASSWORD_LENGTH = 6
        const val SALT_BYTE_COUNT = 16
    }
}
