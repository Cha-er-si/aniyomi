package eu.kanade.domain.auth.repository

import eu.kanade.domain.auth.model.AuthState
import eu.kanade.domain.auth.service.AuthPreferences
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference

class LocalAuthRepositoryTest {

    private lateinit var repository: LocalAuthRepository
    private lateinit var accountsStore: MutableMap<String, String>
    private var createdAt: Long = 0L

    private fun fakeStringPreference(key: String): Preference<String> {
        val pref = mockk<Preference<String>>()
        every { pref.get() } answers { accountsStore[key].orEmpty() }
        every { pref.set(any()) } answers { accountsStore[key] = firstArg() }
        every { pref.delete() } answers { accountsStore.remove(key) }
        return pref
    }

    private fun fakeLongPreference(): Preference<Long> {
        val pref = mockk<Preference<Long>>()
        every { pref.get() } answers { createdAt }
        every { pref.set(any()) } answers { createdAt = firstArg() }
        every { pref.delete() } answers { createdAt = 0L }
        return pref
    }

    @BeforeEach
    fun beforeEach() {
        accountsStore = mutableMapOf("accounts" to "{}")
        createdAt = 0L

        val authPreferences = mockk<AuthPreferences>()
        every { authPreferences.localAccountsJson() } returns fakeStringPreference("accounts")
        every { authPreferences.currentUserId() } returns fakeStringPreference("userId")
        every { authPreferences.currentUserEmail() } returns fakeStringPreference("email")
        every { authPreferences.currentUserDisplayName() } returns fakeStringPreference("displayName")
        every { authPreferences.currentUserCreatedAt() } returns fakeLongPreference()
        every { authPreferences.sessionToken() } returns fakeStringPreference("sessionToken")
        every { authPreferences.refreshToken() } returns fakeStringPreference("refreshToken")
        every { authPreferences.clearSession() } answers {
            accountsStore.remove("userId")
            accountsStore.remove("email")
            accountsStore.remove("displayName")
            accountsStore.remove("sessionToken")
            accountsStore.remove("refreshToken")
            createdAt = 0L
        }

        repository = LocalAuthRepository(authPreferences)
    }

    @Test
    fun `When signing up with valid credentials expect signed in state`() = runTest {
        val result = repository.signUp("user@example.com", "secret123", "Alice")

        result.isSuccess shouldBe true
        val user = result.getOrThrow()
        user.email shouldBe "user@example.com"
        user.displayName shouldBe "Alice"
        repository.state.value.shouldBeInstanceOf<AuthState.SignedIn>()
    }

    @Test
    fun `When signing up with duplicate email expect failure`() = runTest {
        repository.signUp("user@example.com", "secret123", "Alice")

        val result = repository.signUp("USER@example.com", "otherpass123", "Bob")

        result.isFailure shouldBe true
    }

    @Test
    fun `When signing in with wrong password expect failure`() = runTest {
        repository.signUp("user@example.com", "secret123", "Alice")
        repository.signOut()

        val result = repository.signIn("user@example.com", "wrongpass")

        result.isFailure shouldBe true
        repository.state.value shouldBe AuthState.SignedOut
    }

    @Test
    fun `When signing out expect signed out state`() = runTest {
        repository.signUp("user@example.com", "secret123", "Alice")

        val result = repository.signOut()

        result.isSuccess shouldBe true
        repository.state.value shouldBe AuthState.SignedOut
    }
}
