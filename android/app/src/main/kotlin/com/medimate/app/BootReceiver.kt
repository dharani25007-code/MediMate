package com.medimate.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restores exact AlarmManager reminders immediately after device reboot, app update, or timezone change. */
class BootReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    NotificationHelper.ensureChannels(context)
    AlarmScheduler.evaluateAndSchedule(context, fireImmediateMissedDuringSync = false)
    if (MediMateStore.getAuthToken(context).isNotBlank()) {
      SyncScheduler.ensurePeriodicSync(context)
      SyncScheduler.enqueueImmediateSync(context)
    }
  }
}
