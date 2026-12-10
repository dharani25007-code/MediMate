package com.medimate.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Periodically pulls upcoming doses and preferences so exact local alarms stay fresh. */
class SyncWorker(
  appContext: Context,
  params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

  override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
    if (MediMateStore.getAuthToken(applicationContext).isBlank()) {
      return@withContext Result.success()
    }
    val synced = ApiClient.syncFromServer(applicationContext)
    AlarmScheduler.evaluateAndSchedule(applicationContext, fireImmediateMissedDuringSync = true)
    if (synced || runAttemptCount >= 2) Result.success() else Result.retry()
  }
}

object SyncScheduler {
  private const val PERIODIC_WORK_NAME = "medimate_periodic_sync"
  private const val IMMEDIATE_WORK_NAME = "medimate_immediate_sync"

  fun ensurePeriodicSync(context: Context) {
    val constraints = Constraints.Builder()
      .setRequiredNetworkType(NetworkType.CONNECTED)
      .build()
    val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
      .setConstraints(constraints)
      .build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
      PERIODIC_WORK_NAME,
      ExistingPeriodicWorkPolicy.KEEP,
      request,
    )
  }

  fun enqueueImmediateSync(context: Context) {
    val constraints = Constraints.Builder()
      .setRequiredNetworkType(NetworkType.CONNECTED)
      .build()
    val request = OneTimeWorkRequestBuilder<SyncWorker>()
      .setConstraints(constraints)
      .build()
    WorkManager.getInstance(context).enqueueUniqueWork(
      IMMEDIATE_WORK_NAME,
      ExistingWorkPolicy.REPLACE,
      request,
    )
  }

  fun cancelAll(context: Context) {
    val wm = WorkManager.getInstance(context)
    wm.cancelUniqueWork(PERIODIC_WORK_NAME)
    wm.cancelUniqueWork(IMMEDIATE_WORK_NAME)
    AlarmScheduler.cancelAllAlarms(context)
  }
}
