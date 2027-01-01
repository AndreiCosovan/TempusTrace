package dev.andreicosovan.tempustrace.ui.account

import android.content.Context
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.andreicosovan.tempustrace.data.UserPreferences
import dev.andreicosovan.tempustrace.data.UserPreferencesRepository
import dev.andreicosovan.tempustrace.data.WorkTimeCalculator
import dev.andreicosovan.tempustrace.sync.CloudSyncConfig
import dev.andreicosovan.tempustrace.sync.SyncRepository
import dev.andreicosovan.tempustrace.sync.SyncStateStore
import dev.andreicosovan.tempustrace.sync.auth.AuthRepository
import dev.andreicosovan.tempustrace.sync.auth.AuthResult
import dev.andreicosovan.tempustrace.sync.auth.AuthSessionStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.inject.Inject

data class CloudSyncState(
    val configured: Boolean = false,
    val signedIn: Boolean = false,
    val email: String? = null,
    val plan: String? = null,
    val lastSyncAt: Long? = null,
    val busy: Boolean = false,
    val message: String? = null
)

@HiltViewModel
class AccountViewModel @Inject constructor(
    private val userPreferencesRepository: UserPreferencesRepository,
    private val authRepository: AuthRepository,
    private val authSessionStore: AuthSessionStore,
    private val syncRepository: SyncRepository,
    private val syncStateStore: SyncStateStore,
    private val cloudSyncConfig: CloudSyncConfig
) : ViewModel() {

    private val _preferences = MutableLiveData<UserPreferences>()
    val preferences: LiveData<UserPreferences> = _preferences

    private val _saveStatus = MutableLiveData<SaveResult?>()
    val saveStatus: LiveData<SaveResult?> = _saveStatus

    private val busy = MutableStateFlow(false)
    private val banner = MutableStateFlow<String?>(null)

    val cloudSyncState: LiveData<CloudSyncState> = combine(
        authSessionStore.observeSession(),
        syncStateStore.state,
        syncRepository.status,
        busy,
        banner
    ) { session, metadata, status, isBusy, bannerMessage ->
        CloudSyncState(
            configured = cloudSyncConfig.isConfigured,
            signedIn = session != null,
            email = session?.email,
            plan = session?.plan,
            lastSyncAt = metadata.lastSyncAt,
            busy = isBusy || status.syncing,
            message = bannerMessage ?: status.lastError
        )
    }.asLiveData()

    init {
        viewModelScope.launch {
            userPreferencesRepository.userPreferencesFlow.collect { preferences ->
                _preferences.value = preferences
            }
        }
    }

    fun savePreferences(
        startTime: String,
        endTime: String,
        firstBreakDuration: Int,
        secondBreakDuration: Int,
        dailyTargetMinutes: Int
    ) {
        viewModelScope.launch {
            try {
                if (!isValidTimeFormat(startTime) || !isValidTimeFormat(endTime)) {
                    _saveStatus.value = SaveResult(false, "Invalid time format. Use HH:MM format.")
                    return@launch
                }

                if (!isStartBeforeEnd(startTime, endTime)) {
                    _saveStatus.value = SaveResult(false, "Start time must be before end time.")
                    return@launch
                }

                if (firstBreakDuration < 0 || secondBreakDuration < 0) {
                    _saveStatus.value = SaveResult(false, "Break durations cannot be negative.")
                    return@launch
                }

                if (dailyTargetMinutes < 1 ||
                    dailyTargetMinutes > WorkTimeCalculator.MAX_DAILY_TARGET_MINUTES
                ) {
                    _saveStatus.value = SaveResult(false, "Daily target must be between 1 and 1440 minutes.")
                    return@launch
                }

                userPreferencesRepository.updateWorkStartTime(startTime)
                userPreferencesRepository.updateWorkEndTime(endTime)
                userPreferencesRepository.updateFirstBreakDuration(firstBreakDuration)
                userPreferencesRepository.updateSecondBreakDuration(secondBreakDuration)
                userPreferencesRepository.updateDailyTargetMinutes(dailyTargetMinutes)

                _saveStatus.value = SaveResult(true, "Settings saved successfully")
            } catch (e: Exception) {
                _saveStatus.value = SaveResult(false, "Failed to save settings: ${e.message}")
            }
        }
    }

    fun signIn(context: Context) {
        viewModelScope.launch {
            if (!cloudSyncConfig.isConfigured) {
                banner.value = cloudSyncConfig.missingConfigurationMessage()
                return@launch
            }
            busy.value = true
            banner.value = null
            try {
                when (val result = authRepository.signIn(context)) {
                    is AuthResult.Success -> banner.value = null
                    is AuthResult.Failure -> banner.value = result.message
                }
            } finally {
                busy.value = false
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            busy.value = true
            banner.value = null
            try {
                when (val result = authRepository.signOut()) {
                    is AuthResult.Success -> banner.value =
                        "Signed out. Work history on this device was kept."
                    is AuthResult.Failure -> banner.value = result.message
                }
            } finally {
                busy.value = false
            }
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            banner.value = null
            syncRepository.syncNow()
        }
    }

    fun deleteCloudAccount(deleteLocalWorkHistory: Boolean) {
        viewModelScope.launch {
            busy.value = true
            banner.value = null
            try {
                when (val result = authRepository.deleteAccount(deleteLocalWorkHistory)) {
                    is AuthResult.Success -> banner.value = if (deleteLocalWorkHistory) {
                        "Cloud account deleted, and work history was removed from this device."
                    } else {
                        "Cloud account deleted. Work history on this device was kept."
                    }
                    is AuthResult.Failure -> banner.value = result.message
                }
            } finally {
                busy.value = false
            }
        }
    }

    private fun isValidTimeFormat(timeString: String): Boolean {
        return try {
            LocalTime.parse(timeString, DateTimeFormatter.ofPattern("HH:mm"))
            true
        } catch (_: DateTimeParseException) {
            false
        }
    }

    private fun isStartBeforeEnd(startTime: String, endTime: String): Boolean {
        val start = LocalTime.parse(startTime, DateTimeFormatter.ofPattern("HH:mm"))
        val end = LocalTime.parse(endTime, DateTimeFormatter.ofPattern("HH:mm"))
        return start.isBefore(end)
    }

    fun resetSaveStatus() {
        _saveStatus.value = null
    }

    data class SaveResult(
        val success: Boolean,
        val message: String
    )
}
