package dev.andreicosovan.tempustrace.sync

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SyncSchedulerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val session = InMemoryAuthSessionStore()
    private lateinit var scheduler: SyncScheduler

    @Before
    fun setUp() {
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(context)
        } catch (_: IllegalStateException) {
            // WorkManager stays initialized for the rest of this test process.
        }
        scheduler = SyncScheduler(context, session)
        scheduler.cancelAll()
    }

    @Test
    fun localEditsScheduleDebouncedConnectedWorkOnlyWhenSignedIn() = runBlocking {
        scheduler.onLocalDataChanged()
        assertTrue(workInfos(SyncScheduler.DEBOUNCED_WORK).isEmpty())

        session.save(sampleAuthResponse())
        scheduler.onLocalDataChanged()

        val info = workInfos(SyncScheduler.DEBOUNCED_WORK).single()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(NetworkType.CONNECTED, info.constraints.requiredNetworkType)
    }

    @Test
    fun signInSchedulesImmediateAndPeriodicConnectedWork() {
        session.save(sampleAuthResponse())

        scheduler.onSignedIn()
        scheduler.onSignedIn()

        val immediate = workInfos(SyncScheduler.IMMEDIATE_WORK).single()
        val periodic = workInfos(SyncScheduler.PERIODIC_WORK).single()
        assertEquals(NetworkType.CONNECTED, immediate.constraints.requiredNetworkType)
        assertEquals(NetworkType.CONNECTED, periodic.constraints.requiredNetworkType)
        assertEquals(TimeUnit.HOURS.toMillis(6), periodic.periodicityInfo!!.repeatIntervalMillis)
    }

    @Test
    fun signOutCancelsScheduledSync() {
        session.save(sampleAuthResponse())
        scheduler.onSignedIn()
        runBlocking { scheduler.onLocalDataChanged() }

        scheduler.cancelAll()

        val states = listOf(
            SyncScheduler.DEBOUNCED_WORK,
            SyncScheduler.IMMEDIATE_WORK,
            SyncScheduler.PERIODIC_WORK
        ).flatMap { workInfos(it) }.map { it.state }
        assertTrue(states.isNotEmpty())
        assertTrue(states.all { it == WorkInfo.State.CANCELLED })
    }

    private fun workInfos(name: String): List<WorkInfo> {
        return WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get()
    }
}
