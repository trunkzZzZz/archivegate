package de.archivegate.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import de.archivegate.data.DomainRepository
import de.archivegate.data.RefreshOutcome
import java.util.concurrent.TimeUnit

@HiltWorker
class DomainRefreshWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val repository: DomainRepository,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = when (repository.refresh()) {
        is RefreshOutcome.Success -> Result.success()
        is RefreshOutcome.Failure -> if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    companion object {
        private const val MAX_ATTEMPTS = 3
    }
}

object DomainRefreshScheduler {
    private const val WORK_NAME = "domain-refresh"

    /** UPDATE übernimmt ein geändertes Intervall, ohne den laufenden Zeitplan neu zu starten. */
    fun schedule(context: Context, intervalHours: Int) {
        val request = PeriodicWorkRequestBuilder<DomainRefreshWorker>(intervalHours.toLong(), TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}
