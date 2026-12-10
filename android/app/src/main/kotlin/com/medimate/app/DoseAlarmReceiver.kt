package com.medimate.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Wakes up at the scheduled medication time and fires the native heads-up & watch notification. */
class DoseAlarmReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val doseId = intent.getIntExtra(EXTRA_DOSE_ID, 0)
    if (doseId <= 0) return
    val kind = intent.getStringExtra(EXTRA_KIND) ?: "due"
    val title = intent.getStringExtra(EXTRA_TITLE) ?: "Medication reminder"
    val body = intent.getStringExtra(EXTRA_BODY) ?: "Open MediMate to view your dose."
    val dedupeKey = intent.getStringExtra(EXTRA_DEDUPE_KEY) ?: "${kind}_$doseId"

    if (MediMateStore.hasSentKey(context, dedupeKey)) return

    val pendingResult = goAsync()
    Thread {
      try {
        // Quick live check: if the user already marked this dose taken/skipped elsewhere, stay silent.
        if (ApiClient.fetchDoseStillPendingOrUnknown(context, doseId)) {
          NotificationHelper.showDoseNotification(
            context = context,
            doseId = doseId,
            kind = kind,
            title = title,
            body = body,
          )
          MediMateStore.markSentKey(context, dedupeKey)
        }
      } finally {
        pendingResult.finish()
      }
    }.start()
  }

  companion object {
    const val EXTRA_DOSE_ID = "dose_id"
    const val EXTRA_KIND = "kind"
    const val EXTRA_TITLE = "title"
    const val EXTRA_BODY = "body"
    const val EXTRA_DEDUPE_KEY = "dedupe_key"
  }
}
