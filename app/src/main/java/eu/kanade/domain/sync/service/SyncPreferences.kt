package eu.kanade.domain.sync.service

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/**
 * Preferences for cloud database sync state.
 * Project URL and anon key are supplied at build time via `BuildConfig` (`local.properties`).
 */
class SyncPreferences(
    private val preferenceStore: PreferenceStore,
) {
    fun syncEnabled() = preferenceStore.getBoolean("cloud_sync_enabled", true)

    fun autoSyncEnabled() = preferenceStore.getBoolean("cloud_sync_auto_enabled", false)

    /**
     * Automatic cloud sync interval in hours (0 = disabled).
     */
    fun syncInterval() = preferenceStore.getInt("cloud_sync_interval", 0)

    fun lastSyncedAtEpochSeconds() = preferenceStore.getLong(
        Preference.appStateKey("cloud_sync_last_synced_at"),
        0L,
    )
}
