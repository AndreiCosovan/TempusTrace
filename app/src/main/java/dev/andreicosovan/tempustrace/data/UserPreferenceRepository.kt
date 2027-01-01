package dev.andreicosovan.tempustrace.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dev.andreicosovan.tempustrace.sync.SyncStateStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

// Extension property for Context that creates a single DataStore instance
private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/**
 * Repository that stores user preferences such as theme settings, work times, etc.
 */
class UserPreferencesRepository(
    private val dataStore: DataStore<Preferences>,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val syncStateStore: SyncStateStore? = null,
    private val onLocalChange: suspend () -> Unit = {}
) {
    constructor(
        context: Context,
        syncStateStore: SyncStateStore? = null,
        onLocalChange: suspend () -> Unit = {},
        nowMillis: () -> Long = { System.currentTimeMillis() }
    ) : this(context.dataStore, nowMillis, syncStateStore, onLocalChange)

    // Define your preference keys
    companion object {
        val DEFAULT_WORK_START_TIME = stringPreferencesKey("default_work_start_time")
        val DEFAULT_WORK_END_TIME = stringPreferencesKey("default_work_end_time")
        val DEFAULT_FIRST_BREAK_DURATION = intPreferencesKey("default_first_break_duration")
        val DEFAULT_SECOND_BREAK_DURATION = intPreferencesKey("default_second_break_duration")
        val DAILY_TARGET_MINUTES = intPreferencesKey("daily_target_minutes")
        val SETTINGS_UPDATED_AT = longPreferencesKey("settings_updated_at")
    }

    // Get all settings as a Flow
    val userPreferencesFlow: Flow<UserPreferences> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            UserPreferences(
                defaultWorkStartTime = preferences[DEFAULT_WORK_START_TIME] ?: "09:00",
                defaultWorkEndTime = preferences[DEFAULT_WORK_END_TIME] ?: "17:00",
                defaultFirstBreakDuration = preferences[DEFAULT_FIRST_BREAK_DURATION] ?: 18,
                defaultSecondBreakDuration = preferences[DEFAULT_SECOND_BREAK_DURATION] ?: 36,
                dailyTargetMinutes = WorkTimeCalculator.resolvedTargetMinutes(
                    preferences[DAILY_TARGET_MINUTES]
                ),
                settingsUpdatedAt = preferences[SETTINGS_UPDATED_AT] ?: 0L
            )
        }

    // Update individual settings
    suspend fun updateWorkStartTime(startTime: String) {
        editSettings { preferences ->
            preferences[DEFAULT_WORK_START_TIME] = startTime
        }
    }

    suspend fun updateWorkEndTime(endTime: String) {
        editSettings { preferences ->
            preferences[DEFAULT_WORK_END_TIME] = endTime
        }
    }

    suspend fun updateFirstBreakDuration(minutes: Int) {
        editSettings { preferences ->
            preferences[DEFAULT_FIRST_BREAK_DURATION] = minutes
        }
    }

    suspend fun updateSecondBreakDuration(minutes: Int) {
        editSettings { preferences ->
            preferences[DEFAULT_SECOND_BREAK_DURATION] = minutes
        }
    }

    suspend fun updateDailyTargetMinutes(minutes: Int) {
        editSettings { preferences ->
            preferences[DAILY_TARGET_MINUTES] = WorkTimeCalculator.resolvedTargetMinutes(minutes)
        }
    }

    suspend fun current(): UserPreferences = userPreferencesFlow.first()

    /**
     * Applies a remote settings snapshot when it is strictly newer.
     * Does not mark settings dirty and does not schedule another sync.
     */
    suspend fun applyRemoteSettingsIfNewer(
        defaultWorkStartTime: String,
        defaultWorkEndTime: String,
        defaultFirstBreakDuration: Int,
        defaultSecondBreakDuration: Int,
        dailyTargetMinutes: Int,
        updatedAt: Long
    ): Boolean {
        var applied = false
        dataStore.edit { preferences ->
            val localUpdatedAt = preferences[SETTINGS_UPDATED_AT] ?: 0L
            if (updatedAt > localUpdatedAt) {
                preferences[DEFAULT_WORK_START_TIME] = defaultWorkStartTime
                preferences[DEFAULT_WORK_END_TIME] = defaultWorkEndTime
                preferences[DEFAULT_FIRST_BREAK_DURATION] = defaultFirstBreakDuration
                preferences[DEFAULT_SECOND_BREAK_DURATION] = defaultSecondBreakDuration
                preferences[DAILY_TARGET_MINUTES] = WorkTimeCalculator.resolvedTargetMinutes(dailyTargetMinutes)
                preferences[SETTINGS_UPDATED_AT] = updatedAt
                applied = true
            }
        }
        return applied
    }

    private suspend fun editSettings(block: (MutablePreferences) -> Unit) {
        dataStore.edit { preferences ->
            block(preferences)
            preferences[SETTINGS_UPDATED_AT] = nowMillis()
        }
        syncStateStore?.setSettingsDirty(true)
        onLocalChange()
    }
}

// Data class representing user preferences
data class UserPreferences(
    val defaultWorkStartTime: String,
    val defaultWorkEndTime: String,
    val defaultFirstBreakDuration: Int,
    val defaultSecondBreakDuration: Int,
    val dailyTargetMinutes: Int = WorkTimeCalculator.DAILY_TARGET_MINUTES,
    val settingsUpdatedAt: Long = 0L
)