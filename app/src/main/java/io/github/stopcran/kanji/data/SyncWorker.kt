package io.github.stopcran.kanji.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.stopcran.kanji.KanjiApp
import java.util.concurrent.TimeUnit

enum class WorkOutcome { Success, Retry, Failure }

/** Only transient failures are retried (with backoff); permanent ones, such as a missing repository, would fail again. */
fun SyncResult.toWorkOutcome(): WorkOutcome = when {
    this is SyncResult.Failed && retryable -> WorkOutcome.Retry
    this is SyncResult.Failed -> WorkOutcome.Failure
    else -> WorkOutcome.Success
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as KanjiApp
        return app.contentSync.syncAutomatically(app.settings.source.value, app.settings.syncIntervalHours.value).toWorkOutcome().let {
            when (it) { WorkOutcome.Success -> Result.success(); WorkOutcome.Retry -> Result.retry(); WorkOutcome.Failure -> Result.failure() }
        }
    }

    companion object {
        private const val PERIODIC = "content-sync-periodic"
        private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun schedulePeriodic(context: Context, intervalHours: Int) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(intervalHours.toLong(), TimeUnit.HOURS)
                .setConstraints(network)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

    }
}
