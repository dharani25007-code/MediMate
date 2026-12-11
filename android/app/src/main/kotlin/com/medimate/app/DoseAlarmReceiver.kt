package com.medimate.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Fires the native notification immediately on AlarmManager wakeup without blocking on cloud HTTP calls. */
class DoseAlarmReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val doseId = intent.getIntExtra(EXTRA_DOSE_ID, 0)
    if (doseId <= 0) return
    val kind = intent.getStringExtra(EXTRA_KIND) ?: "due"
    val title = intent.getStringExtra(EXTRA_TITLE) ?: "Medication reminder"
    val body = intent.getStringExtra(EXTRA_BODY) ?: "Open MediMate to view your dose."
    val dedupeKey = intent.getStringExtra(EXTRA_DEDUPE_KEY) ?: "${kind}_$doseId"

    if (MediMateStore.hasSentKey(context, dedupeKey)) return
    if (MediMateStore.isDoseConfirmedLocally(context, doseId)) return

    NotificationHelper.showDoseNotification(
      context = context,
      doseId = doseId,
      kind = kind,
      title = title,
      body = body,
    )
    MediMateStore.markSentKey(context, dedupeKey)

    if (MediMateStore.getAuthToken(context).isNotBlank()) {
      SyncScheduler.enqueueImmediateSync(context)
    }
  }

  companion object {
    const val EXTRA_DOSE_ID = "dose_id"
    const val EXTRA_KIND = "kind"
    const val EXTRA_TITLE = "title"
    const val EXTRA_BODY = "body"
    const val EXTRA_DEDUPE_KEY = "dedupe_key"
  }
}
