package dev.andreicosovan.tempustrace.data

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
        assertEquals(4_000L, preferences.settingsUpdatedAt)
    }
}
