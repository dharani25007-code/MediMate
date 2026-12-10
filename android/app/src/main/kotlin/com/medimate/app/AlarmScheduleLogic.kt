package com.medimate.app

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

data class ScheduledAlert(
  val requestCode: Int,
  val doseId: Int,
  val kind: String, // "due", "overdue", "missed"
  val triggerAtMillis: Long,
  val medName: String,
  val title: String,
  val body: String,
  val dedupeKey: String,
)

/** Pure scheduling and quiet-hours calculator shared by AlarmManager, SyncWorker, and JVM unit tests. */
object AlarmScheduleLogic {

  fun parseIsoInstantMillis(raw: String?): Long? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    return try {
      Instant.parse(text).toEpochMilli()
    } catch (_: Exception) {
      try {
        OffsetDateTime.parse(text).toInstant().toEpochMilli()
      } catch (_: Exception) {
        try {
          LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
            .toInstant(ZoneOffset.UTC)
            .toEpochMilli()
        } catch (_: Exception) {
          null
        }
      }
    }
  }

  fun isInsideQuietHours(
    epochMillis: Long,
    timezoneId: String?,
    quietEnabled: Boolean,
    quietStart: String,
    quietEnd: String,
  ): Boolean {
    if (!quietEnabled) return false
    val start = parseLocalTime(quietStart) ?: return false
    val end = parseLocalTime(quietEnd) ?: return false
    if (start == end) return false
    val zone = try {
      if (!timezoneId.isNullOrBlank()) ZoneId.of(timezoneId) else ZoneId.systemDefault()
    } catch (_: Exception) {
      ZoneId.systemDefault()
    }
    val local = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalTime()
    return if (start < end) {
      !local.isBefore(start) && local.isBefore(end)
    } else {
      !local.isBefore(start) || local.isBefore(end)
    }
  }

  private fun parseLocalTime(raw: String): LocalTime? {
    return try {
      LocalTime.parse(raw.trim(), DateTimeFormatter.ofPattern("H:mm"))
    } catch (_: Exception) {
      try {
        LocalTime.parse(raw.trim())
      } catch (_: Exception) {
        null
      }
    }
  }

  fun formatLocalTime(isoLocalOrUtc: String?, timezoneId: String?): String {
    val millis = parseIsoInstantMillis(isoLocalOrUtc) ?: return ""
    val zone = try {
      if (!timezoneId.isNullOrBlank()) ZoneId.of(timezoneId) else ZoneId.systemDefault()
    } catch (_: Exception) {
      ZoneId.systemDefault()
    }
    return Instant.ofEpochMilli(millis).atZone(zone)
      .format(DateTimeFormatter.ofPattern("h:mm a"))
  }

  fun requestCodeFor(doseId: Int, kind: String): Int {
    val tagOffset = when (kind) {
      "due" -> 1
      "overdue" -> 2
      "missed" -> 3
      else -> 9
    }
    return ((doseId * 31) + tagOffset) and 0x7FFFFFFF
  }

  fun formatDoseBody(med: JSONObject, kind: String, timeLabel: String): String {
    val qtyNum = med.optDouble("dose_quantity", 1.0)
    val qtyStr = if (qtyNum % 1.0 == 0.0) qtyNum.toInt().toString() else qtyNum.toString()
    val unit = med.optString("dose_unit", "dose").trim().ifEmpty { "dose" }
    val meal = med.optString("meal_timing", "").trim()
    val lead = when (kind) {
      "due" -> "Take $qtyStr $unit"
      "overdue" -> "Overdue dose: take $qtyStr $unit"
      "missed" -> "Missed window for $qtyStr $unit"
      else -> "Take $qtyStr $unit"
    }
    val parts = mutableListOf(lead)
    if (meal.isNotEmpty()) parts.add(meal)
    if (timeLabel.isNotEmpty()) parts.add("Scheduled $timeLabel")
    return parts.joinToString(" · ")
  }

  /** Builds future exact alarms plus recently-due alerts (when within trigger window). */
  fun buildScheduledAlerts(
    dosesArrayJson: String,
    prefsJson: String,
    nowMillis: Long,
  ): Pair<List<ScheduledAlert>, List<ScheduledAlert>> {
    val prefs = try {
      JSONObject(prefsJson.ifBlank { "{}" })
    } catch (_: Exception) {
      JSONObject()
    }
    if (!prefs.optBoolean("enabled", true)) {
      return Pair(emptyList(), emptyList())
    }
    val dueEnabled = prefs.optBoolean("due_reminders", true)
    val overdueEnabled = prefs.optBoolean("overdue_reminders", true)
    val missedEnabled = prefs.optBoolean("missed_reminders", true)
    val leadMinutes = prefs.optInt("lead_minutes", 0).coerceIn(0, 120)
    val quietEnabled = prefs.optBoolean("quiet_hours_enabled", false)
    val quietStart = prefs.optString("quiet_start", "22:00")
    val quietEnd = prefs.optString("quiet_end", "07:00")

    val doses = try {
      JSONArray(dosesArrayJson.ifBlank { "[]" })
    } catch (_: Exception) {
      return Pair(emptyList(), emptyList())
    }

    val immediate = mutableListOf<ScheduledAlert>()
    val futureAlarms = mutableListOf<ScheduledAlert>()

    for (i in 0 until doses.length()) {
      val dose = doses.optJSONObject(i) ?: continue
      val doseId = dose.optInt("id", 0)
      if (doseId <= 0) continue
      val status = dose.optString("status", "")
      if (status !in setOf("upcoming", "overdue")) continue

      val dueMillis = parseIsoInstantMillis(dose.optString("scheduled_at", "")) ?: continue
      val tz = dose.optString("profile_timezone", "").ifEmpty { null }
      val timeLabel = formatLocalTime(dose.optString("scheduled_at_local", "").ifEmpty { dose.optString("scheduled_at", "") }, tz)
      val med = dose.optJSONObject("medication") ?: JSONObject()
      val medName = med.optString("name", "Medicine").trim().ifEmpty { "Medicine" }
      val strength = med.optString("strength", "").trim()
      val displayMed = if (strength.isNotEmpty()) "$medName ($strength)" else medName

      fun addCandidate(kind: String, triggerMillis: Long, windowGraceMillis: Long, prefixTitle: String) {
        val dedupe = "${kind}_$doseId"
        val alert = ScheduledAlert(
          requestCode = requestCodeFor(doseId, kind),
          doseId = doseId,
          kind = kind,
          triggerAtMillis = triggerMillis,
          medName = medName,
          title = "$prefixTitle$displayMed",
          body = formatDoseBody(med, kind, timeLabel),
          dedupeKey = dedupe,
        )
        if (triggerMillis <= nowMillis) {
          if (nowMillis - triggerMillis <= windowGraceMillis &&
            !isInsideQuietHours(nowMillis, tz, quietEnabled, quietStart, quietEnd)
          ) {
            immediate.add(alert)
          }
        } else if (!isInsideQuietHours(triggerMillis, tz, quietEnabled, quietStart, quietEnd)) {
          futureAlarms.add(alert)
        }
      }

      if (dueEnabled) {
        val dueTrigger = dueMillis - leadMinutes * 60_000L
        addCandidate("due", dueTrigger, 15 * 60_000L, "Time for ")
      }
      if (overdueEnabled) {
        addCandidate("overdue", dueMillis + 15 * 60_000L, 45 * 60_000L, "Reminder: ")
      }
      if (missedEnabled) {
        addCandidate("missed", dueMillis + 120 * 60_000L, 60 * 60_000L, "Missed window: ")
      }
    }

    return Pair(immediate, futureAlarms)
  }
}
