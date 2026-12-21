package eu.kanade.domain.auth.service

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * Stores the active auth session in [PreferenceStore].
 * Keys use [Preference.privateKey] so they are excluded from normal backups
 * unless the user explicitly chooses to back up private settings.
 */
class AuthPreferences(
    private val preferenceStore: PreferenceStore,
) {
    fun localAccountsJson() = preferenceStore.getString(
        Preference.privateKey("auth_local_accounts_json"),
        "{}",
    )

    fun currentUserId() = preferenceStore.getString(
        Preference.privateKey("auth_current_user_id"),
        "",
    )

    fun currentUserEmail() = preferenceStore.getString(
        Preference.privateKey("auth_current_user_email"),
        "",
    )

    fun currentUserDisplayName() = preferenceStore.getString(
        Preference.privateKey("auth_current_user_display_name"),
        "",
    )

    fun currentUserCreatedAt() = preferenceStore.getLong(
        Preference.privateKey("auth_current_user_created_at"),
        0L,
    )

    fun sessionToken() = preferenceStore.getString(
        Preference.privateKey("auth_session_token"),
        "",
    )

    fun refreshToken() = preferenceStore.getString(
        Preference.privateKey("auth_refresh_token"),
        "",
    )

    fun clearSession() {
        currentUserId().delete()
        currentUserEmail().delete()
        currentUserDisplayName().delete()
        currentUserCreatedAt().delete()
        sessionToken().delete()
        refreshToken().delete()
    }
}
