package dev.andreicosovan.tempustrace.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.andreicosovan.tempustrace.sync.auth.AuthSessionStore
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

fun interface LocalChangeNotifier {
    suspend fun onLocalDataChanged()
}

interface SyncTriggers {
    fun onSignedIn()
    fun onAppLaunch()
    fun cancelAll()
}

@Singleton
class SyncScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessionStore: AuthSessionStore
) : LocalChangeNotifier, SyncTriggers {

    private val workManager: WorkManager by lazy { WorkManager.getInstance(context) }

    override suspend fun onLocalDataChanged() {
        if (!sessionStore.isSignedIn()) return
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(connected())
            .setInitialDelay(DEBOUNCE_SECONDS, TimeUnit.SECONDS)
            .build()
        workManager.enqueueUniqueWork(DEBOUNCED_WORK, ExistingWorkPolicy.REPLACE, request)
    }

    override fun onSignedIn() {
        enqueueImmediate()
        ensurePeriodic()
    }

    override fun onAppLaunch() {
        if (!sessionStore.isSignedIn()) return
        enqueueImmediate()
        ensurePeriodic()
    }

    override fun cancelAll() {
        workManager.cancelUniqueWork(DEBOUNCED_WORK)
        workManager.cancelUniqueWork(IMMEDIATE_WORK)
        workManager.cancelUniqueWork(PERIODIC_WORK)
    }

    private fun enqueueImmediate() {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(connected())
            .build()
        workManager.enqueueUniqueWork(IMMEDIATE_WORK, ExistingWorkPolicy.REPLACE, request)
    }

    private fun ensurePeriodic() {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS)
            .setConstraints(connected())
            .build()
        workManager.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private fun connected(): Constraints {
        return Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
    }

    companion object {
        const val DEBOUNCED_WORK = "tempustrace-sync-debounced"
        const val IMMEDIATE_WORK = "tempustrace-sync-immediate"
        const val PERIODIC_WORK = "tempustrace-sync-periodic"
        const val DEBOUNCE_SECONDS = 5L
    }
}
