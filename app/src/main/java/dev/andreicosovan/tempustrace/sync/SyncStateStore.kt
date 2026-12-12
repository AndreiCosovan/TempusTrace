package dev.andreicosovan.tempustrace.sync

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.syncStateDataStore: DataStore<Preferences> by preferencesDataStore(name = "sync_state")

data class SyncMetadata(
    val lastSyncCursor: Long = 0L,
    val lastSyncAt: Long? = null,
    val settingsDirty: Boolean = false,
    val lastPushedSettingsUpdatedAt: Long? = null
)

class SyncStateStore private constructor(
    private val dataStore: DataStore<Preferences>
) {
    val state: Flow<SyncMetadata> = dataStore.data.map { preferences ->
        SyncMetadata(
            lastSyncCursor = preferences[LAST_SYNC_CURSOR] ?: 0L,
            lastSyncAt = preferences[LAST_SYNC_AT],
            settingsDirty = preferences[SETTINGS_DIRTY] ?: false,
            lastPushedSettingsUpdatedAt = if (preferences.contains(LAST_PUSHED_SETTINGS_UPDATED_AT)) {
                preferences[LAST_PUSHED_SETTINGS_UPDATED_AT]
            } else {
                null
            }
        )
    }

    suspend fun current(): SyncMetadata = state.first()

    suspend fun cursor(): Long = current().lastSyncCursor

    suspend fun setCursor(value: Long) {
        dataStore.edit { preferences ->
            preferences[LAST_SYNC_CURSOR] = value
        }
    }

    suspend fun setLastSyncAt(value: Long) {
        dataStore.edit { preferences ->
            preferences[LAST_SYNC_AT] = value
        }
    }

    suspend fun setSettingsDirty(dirty: Boolean) {
        dataStore.edit { preferences ->
            preferences[SETTINGS_DIRTY] = dirty
        }
    }

    suspend fun shouldPushSettings(localUpdatedAt: Long): Boolean {
        val metadata = current()
        if (metadata.settingsDirty) return true
        val pushed = metadata.lastPushedSettingsUpdatedAt ?: return true
        return localUpdatedAt > pushed
    }

    /** Records a settings write the server has accepted, and clears the dirty flag. */
    suspend fun markSettingsPushed(updatedAt: Long) {
        dataStore.edit { preferences ->
            preferences[LAST_PUSHED_SETTINGS_UPDATED_AT] = updatedAt
            preferences[SETTINGS_DIRTY] = false
        }
    }

    /** Drops the cursor after sign-out. Local dirty rows stay dirty so the next account can upload them. */
    suspend fun clearCursor() {
        dataStore.edit { preferences ->
            preferences[LAST_SYNC_CURSOR] = 0L
            preferences.remove(LAST_SYNC_AT)
        }
    }

    companion object {
        private val LAST_SYNC_CURSOR = longPreferencesKey("last_sync_cursor")
        private val LAST_SYNC_AT = longPreferencesKey("last_sync_at")
        private val SETTINGS_DIRTY = booleanPreferencesKey("settings_dirty")
        private val LAST_PUSHED_SETTINGS_UPDATED_AT = longPreferencesKey("last_pushed_settings_updated_at")

        fun from(dataStore: DataStore<Preferences>): SyncStateStore = SyncStateStore(dataStore)

        fun fromContext(context: Context): SyncStateStore = SyncStateStore(context.syncStateDataStore)
    }
}
