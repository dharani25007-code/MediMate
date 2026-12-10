package com.medimate.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat

/** Handles one-tap Mark Taken / Skip actions from phone notifications and paired smartwatches. */
class DoseActionReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != ACTION_DOSE) return
    val doseId = intent.getIntExtra(EXTRA_DOSE_ID, 0)
    val status = intent.getStringExtra(EXTRA_STATUS) ?: return
    val notifId = intent.getIntExtra(EXTRA_NOTIF_ID, 0)
    if (doseId <= 0) return

    if (notifId != 0) {
      NotificationManagerCompat.from(context).cancel(notifId)
    }

    MediMateStore.updateCachedDoseStatus(context, doseId, status)
    MediMateStore.markSentKey(context, "due_$doseId")
    MediMateStore.markSentKey(context, "overdue_$doseId")
    MediMateStore.markSentKey(context, "missed_$doseId")

    val pendingResult = goAsync()
    Thread {
      try {
        val ok = ApiClient.postDoseStatus(context, doseId, status)
        if (!ok) {
          MediMateStore.enqueuePendingAction(context, doseId, status, "Confirmed from MediMate notification")
        }
        AlarmScheduler.evaluateAndSchedule(context, fireImmediateMissedDuringSync = false)
        SyncScheduler.enqueueImmediateSync(context)
        context.sendBroadcast(Intent(ACTION_DOSE_UPDATED).setPackage(context.packageName))
      } finally {
        pendingResult.finish()
      }
    }.start()
  }

  companion object {
    const val ACTION_DOSE = "com.medimate.app.ACTION_DOSE"
    const val ACTION_DOSE_UPDATED = "com.medimate.app.DOSE_UPDATED"
    const val EXTRA_DOSE_ID = "dose_id"
    const val EXTRA_STATUS = "status"
    const val EXTRA_NOTIF_ID = "notif_id"
  }
}
