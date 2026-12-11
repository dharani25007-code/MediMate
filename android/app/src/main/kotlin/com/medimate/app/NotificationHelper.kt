package com.medimate.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** Builds native Android & Wear OS / Galaxy Watch medication notifications directly from MediMate. */
object NotificationHelper {
  const val CHANNEL_DUE = "medimate_due"
  const val CHANNEL_URGENT = "medimate_urgent"
  const val CHANNEL_STOCK = "medimate_stock"

  fun ensureChannels(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    val due = NotificationChannel(
      CHANNEL_DUE,
      "Dose Due Reminders",
      NotificationManager.IMPORTANCE_HIGH,
    ).apply {
      description = "Alerts when a medication dose is coming up or due."
      enableVibration(true)
      vibrationPattern = longArrayOf(0L, 260L, 140L, 260L)
      setShowBadge(true)
    }

    val urgent = NotificationChannel(
      CHANNEL_URGENT,
      "Overdue & Missed Doses",
      NotificationManager.IMPORTANCE_HIGH,
    ).apply {
      description = "Follow-up reminders if a scheduled dose stays unconfirmed."
      enableVibration(true)
      vibrationPattern = longArrayOf(0L, 320L, 140L, 320L)
      setShowBadge(true)
    }

    val stock = NotificationChannel(
      CHANNEL_STOCK,
      "Low-Stock Refill Alerts",
      NotificationManager.IMPORTANCE_DEFAULT,
    ).apply {
      description = "Daily reminders when medication stock drops below threshold."
    }

    nm.createNotificationChannels(listOf(due, urgent, stock))
  }

  private fun canPost(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
    }
    return true
  }

  private fun openAppIntent(context: Context, targetPath: String, requestCode: Int): PendingIntent {
    val intent = Intent(context, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      putExtra("target_path", targetPath)
    }
    return PendingIntent.getActivity(
      context,
      requestCode,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }

  private fun doseActionPendingIntent(
    context: Context,
    doseId: Int,
    status: String,
    notifId: Int,
    offset: Int,
  ): PendingIntent {
    val intent = Intent(context, DoseActionReceiver::class.java).apply {
      action = DoseActionReceiver.ACTION_DOSE
      putExtra(DoseActionReceiver.EXTRA_DOSE_ID, doseId)
      putExtra(DoseActionReceiver.EXTRA_STATUS, status)
      putExtra(DoseActionReceiver.EXTRA_NOTIF_ID, notifId)
    }
    return PendingIntent.getBroadcast(
      context,
      (doseId * 17 + offset) and 0x7FFFFFFF,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }

  fun showDoseNotification(
    context: Context,
    doseId: Int,
    kind: String,
    title: String,
    body: String,
  ) {
    if (!canPost(context)) return
    ensureChannels(context)
    val channelId = if (kind == "due") CHANNEL_DUE else CHANNEL_URGENT
    val notifId = (doseId * 10 + 7) and 0x7FFFFFFF

    val takenAction = NotificationCompat.Action.Builder(
      R.drawable.ic_stat_medimate,
      "Mark Taken",
      doseActionPendingIntent(context, doseId, "taken", notifId, 1),
    ).build()

    val skipAction = NotificationCompat.Action.Builder(
      R.drawable.ic_stat_medimate,
      "Skip",
      doseActionPendingIntent(context, doseId, "skipped", notifId, 2),
    ).build()

    val wearableExtender = NotificationCompat.WearableExtender()
      .addAction(takenAction)
      .addAction(skipAction)

    val builder = NotificationCompat.Builder(context, channelId)
      .setSmallIcon(R.drawable.ic_stat_medimate)
      .setColor(0xFF0F8B8D.toInt())
      .setContentTitle(title)
      .setContentText(body)
      .setStyle(NotificationCompat.BigTextStyle().bigText(body))
      .setCategory(NotificationCompat.CATEGORY_ALARM)
      .setPriority(NotificationCompat.PRIORITY_MAX)
      .setDefaults(NotificationCompat.DEFAULT_ALL)
      .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
      .setAutoCancel(true)
      .setContentIntent(openAppIntent(context, "/schedule", notifId))
      .addAction(takenAction)
      .addAction(skipAction)
      .extend(wearableExtender)

    NotificationManagerCompat.from(context).notify(notifId, builder.build())
  }

  fun showLowStockNotification(context: Context, summaryBody: String) {
    if (!canPost(context)) return
    ensureChannels(context)
    val builder = NotificationCompat.Builder(context, CHANNEL_STOCK)
      .setSmallIcon(R.drawable.ic_stat_medimate)
      .setColor(0xFF0F8B8D.toInt())
      .setContentTitle("Low medication stock")
      .setContentText(summaryBody)
      .setStyle(NotificationCompat.BigTextStyle().bigText(summaryBody))
      .setCategory(NotificationCompat.CATEGORY_REMINDER)
      .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
      .setAutoCancel(true)
      .setContentIntent(openAppIntent(context, "/stock", 9001))

    NotificationManagerCompat.from(context).notify(9001, builder.build())
  }

  fun showTestNotification(context: Context) {
    if (!canPost(context)) return
    ensureChannels(context)
    val builder = NotificationCompat.Builder(context, CHANNEL_DUE)
      .setSmallIcon(R.drawable.ic_stat_medimate)
      .setColor(0xFF0F8B8D.toInt())
      .setContentTitle("MediMate reminders are active")
      .setContentText("Notifications come directly from MediMate on your phone and smartwatch.")
      .setStyle(
        NotificationCompat.BigTextStyle()
          .bigText("Notifications come directly from MediMate on your phone and paired smartwatch — with exact offline alarms and Mark Taken / Skip actions."),
      )
      .setCategory(NotificationCompat.CATEGORY_ALARM)
      .setPriority(NotificationCompat.PRIORITY_MAX)
      .setDefaults(NotificationCompat.DEFAULT_ALL)
      .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
      .setAutoCancel(true)
      .setContentIntent(openAppIntent(context, "/settings", 9002))

    NotificationManagerCompat.from(context).notify(9002, builder.build())
  }
}
