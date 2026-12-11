package com.medimate.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/** Schedules and cancels exact on-device AlarmManager alerts from cached backend schedules. */
object AlarmScheduler {

  private fun buildAlarmIntent(context: Context, alert: ScheduledAlert): PendingIntent {
    val intent = Intent(context, DoseAlarmReceiver::class.java).apply {
      putExtra(DoseAlarmReceiver.EXTRA_DOSE_ID, alert.doseId)
      putExtra(DoseAlarmReceiver.EXTRA_KIND, alert.kind)
      putExtra(DoseAlarmReceiver.EXTRA_TITLE, alert.title)
      putExtra(DoseAlarmReceiver.EXTRA_BODY, alert.body)
      putExtra(DoseAlarmReceiver.EXTRA_DEDUPE_KEY, alert.dedupeKey)
    }
    return PendingIntent.getBroadcast(
      context,
      alert.requestCode,
      intent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }

  fun cancelAllAlarms(context: Context) {
    val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    val existing = MediMateStore.getScheduledRequestCodes(context)
    existing.forEach { code ->
      val intent = Intent(context, DoseAlarmReceiver::class.java)
      val pi = PendingIntent.getBroadcast(
        context,
        code,
        intent,
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
      )
      if (pi != null) {
        am.cancel(pi)
        pi.cancel()
      }
    }
    MediMateStore.setScheduledRequestCodes(context, emptySet())
  }

  fun evaluateAndSchedule(context: Context, fireImmediateMissedDuringSync: Boolean = true) {
    val prefsJson = MediMateStore.getPrefsJson(context)
    val dosesJson = MediMateStore.getDosesJson(context)
    val nowMillis = System.currentTimeMillis()
    val (immediate, future) = AlarmScheduleLogic.buildScheduledAlerts(dosesJson, prefsJson, nowMillis)

    cancelAllAlarms(context)
    if (MediMateStore.getAuthToken(context).isBlank()) return

    val prefsObj = try { JSONObject(prefsJson.ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
    if (!prefsObj.optBoolean("enabled", true)) return

    if (fireImmediateMissedDuringSync) {
      immediate.forEach { alert ->
        if (!MediMateStore.hasSentKey(context, alert.dedupeKey)) {
          NotificationHelper.showDoseNotification(
            context = context,
            doseId = alert.doseId,
            kind = alert.kind,
            title = alert.title,
            body = alert.body,
          )
          MediMateStore.markSentKey(context, alert.dedupeKey)
        }
      }

      if (prefsObj.optBoolean("low_stock_reminders", true)) {
        maybeNotifyLowStock(context, prefsObj, nowMillis)
      }
    }

    val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    val scheduledCodes = HashSet<Int>()
    future.forEach { alert ->
      val pi = buildAlarmIntent(context, alert)
      scheduleAlarm(context, am, alert, pi)
      scheduledCodes.add(alert.requestCode)
    }
    MediMateStore.setScheduledRequestCodes(context, scheduledCodes)
  }

  private fun maybeNotifyLowStock(context: Context, prefsObj: JSONObject, nowMillis: Long) {
    try {
      val lowStock = JSONArray(MediMateStore.getLowStockJson(context))
      if (lowStock.length() == 0) return
      val todayKey = "stock_" + Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).toLocalDate()
      if (MediMateStore.hasSentKey(context, todayKey)) return

      val quietEnabled = prefsObj.optBoolean("quiet_hours_enabled", false)
      val quietStart = prefsObj.optString("quiet_start", "22:00")
      val quietEnd = prefsObj.optString("quiet_end", "07:00")
      if (AlarmScheduleLogic.isInsideQuietHours(nowMillis, null, quietEnabled, quietStart, quietEnd)) {
        return
      }

      val names = mutableListOf<String>()
      for (i in 0 until lowStock.length()) {
        val entry = lowStock.optJSONObject(i) ?: continue
        val med = entry.optJSONObject("medication") ?: continue
        val name = med.optString("name", "").trim()
        val bal = entry.optDouble("balance", 0.0)
        val unit = med.optString("dose_unit", "").trim()
        if (name.isNotEmpty()) {
          val balStr = if (bal % 1.0 == 0.0) bal.toInt().toString() else bal.toString()
          names.add("$name ($balStr $unit left)".trim())
        }
      }
      if (names.isNotEmpty()) {
        NotificationHelper.showLowStockNotification(context, "Refill soon: ${names.joinToString(", ")}")
        MediMateStore.markSentKey(context, todayKey)
      }
    } catch (_: Exception) {
    }
  }

  fun canScheduleExact(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
    val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    return am.canScheduleExactAlarms()
  }

  private fun showAppIntent(context: Context): PendingIntent {
    val open = Intent(context, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    return PendingIntent.getActivity(
      context,
      0,
      open,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
  }

  private fun scheduleAlarm(
    context: Context,
    am: AlarmManager,
    alert: ScheduledAlert,
    pi: PendingIntent,
  ) {
    val triggerAtMillis = alert.triggerAtMillis
    val exactAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
    try {
      if (exactAllowed) {
        if (alert.kind == "due" || alert.kind == "overdue") {
          // AlarmClock triggers wake the phone on the exact millisecond even under Doze / OEM battery limits.
          val info = AlarmManager.AlarmClockInfo(triggerAtMillis, showAppIntent(context))
          am.setAlarmClock(info, pi)
        } else {
          am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
        }
      } else {
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
      }
    } catch (_: SecurityException) {
      am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
    }
  }
}
