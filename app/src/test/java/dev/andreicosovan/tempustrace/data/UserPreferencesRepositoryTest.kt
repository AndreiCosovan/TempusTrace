package dev.andreicosovan.tempustrace.data

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import dev.andreicosovan.tempustrace.sync.SyncStateStore
import dev.andreicosovan.tempustrace.data.WorkTimeCalculator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UserPreferencesRepositoryTest {

    @Test
    fun eachSetterUpdatesSettingsUpdatedAt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "settings-${UUID.randomUUID()}.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(produceFile = { file })
        var now = 1_000L
        val repository = UserPreferencesRepository(dataStore, nowMillis = { now })

        assertEquals(0L, repository.userPreferencesFlow.first().settingsUpdatedAt)

        repository.updateWorkStartTime("08:15")
        var preferences = repository.userPreferencesFlow.first()
        assertEquals("08:15", preferences.defaultWorkStartTime)
        assertEquals(1_000L, preferences.settingsUpdatedAt)

        now = 2_000L
        repository.updateWorkEndTime("16:45")
        preferences = repository.userPreferencesFlow.first()
        assertEquals("16:45", preferences.defaultWorkEndTime)
        assertEquals(2_000L, preferences.settingsUpdatedAt)

        now = 3_000L
        repository.updateFirstBreakDuration(20)
        preferences = repository.userPreferencesFlow.first()
        assertEquals(20, preferences.defaultFirstBreakDuration)
        assertEquals(3_000L, preferences.settingsUpdatedAt)

        now = 4_000L
        repository.updateSecondBreakDuration(30)
        preferences = repository.userPreferencesFlow.first()
        assertEquals(30, preferences.defaultSecondBreakDuration)
        assertEquals("08:15", preferences.defaultWorkStartTime)
        assertEquals("16:45", preferences.defaultWorkEndTime)
        assertEquals(20, preferences.defaultFirstBreakDuration)
        assertEquals(WorkTimeCalculator.DAILY_TARGET_MINUTES, preferences.dailyTargetMinutes)
        assertEquals(4_000L, preferences.settingsUpdatedAt)

        now = 5_000L
        repository.updateDailyTargetMinutes(420)
        preferences = repository.userPreferencesFlow.first()
        assertEquals(420, preferences.dailyTargetMinutes)
        assertEquals(5_000L, preferences.settingsUpdatedAt)
    }

    @Test
    fun localEditsMarkSettingsDirtyAndRemoteApplyDoesNot() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settingsFile = File(context.cacheDir, "settings-dirty-${UUID.randomUUID()}.preferences_pb")
        val syncFile = File(context.cacheDir, "sync-dirty-${UUID.randomUUID()}.preferences_pb")
        val syncState = SyncStateStore.from(PreferenceDataStoreFactory.create { syncFile })
        var notifications = 0
        val repository = UserPreferencesRepository(
            dataStore = PreferenceDataStoreFactory.create { settingsFile },
            nowMillis = { 2_500L },
            syncStateStore = syncState,
            onLocalChange = { notifications++ }
        )

        repository.updateFirstBreakDuration(22)

        assertTrue(syncState.current().settingsDirty)
        assertEquals(1, notifications)
        assertEquals(2_500L, repository.current().settingsUpdatedAt)

        val applied = repository.applyRemoteSettingsIfNewer(
            defaultWorkStartTime = "08:00",
            defaultWorkEndTime = "16:00",
            defaultFirstBreakDuration = 10,
            defaultSecondBreakDuration = 20,
            dailyTargetMinutes = 450,
            updatedAt = 9_000L
        )

        assertTrue(applied)
        assertEquals(1, notifications)
        assertTrue(syncState.current().settingsDirty)
        val remote = repository.current()
        assertEquals("08:00", remote.defaultWorkStartTime)
        assertEquals(10, remote.defaultFirstBreakDuration)
        assertEquals(450, remote.dailyTargetMinutes)
        assertEquals(9_000L, remote.settingsUpdatedAt)

        assertFalse(
            repository.applyRemoteSettingsIfNewer(
                defaultWorkStartTime = "07:00",
                defaultWorkEndTime = "15:00",
                defaultFirstBreakDuration = 1,
                defaultSecondBreakDuration = 2,
                dailyTargetMinutes = 400,
                updatedAt = 9_000L
            )
        )
        assertEquals("08:00", repository.current().defaultWorkStartTime)
    }
}
