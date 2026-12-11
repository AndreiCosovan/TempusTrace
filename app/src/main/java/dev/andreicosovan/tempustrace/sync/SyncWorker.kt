package dev.andreicosovan.tempustrace.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted workerParams: WorkerParameters,
    private val syncRepository: SyncRepository
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        return when (val result = syncRepository.syncNow()) {
            SyncNowResult.Success, SyncNowResult.SignedOut -> Result.success()
            is SyncNowResult.Failed -> if (result.retryable) Result.retry() else Result.failure()
        }
    }
}
