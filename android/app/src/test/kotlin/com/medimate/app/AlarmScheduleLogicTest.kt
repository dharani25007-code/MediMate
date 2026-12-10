package com.medimate.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AlarmScheduleLogicTest {

  @Test
  fun testQuietHoursWrapAround() {
    // 23:30 UTC is inside 22:00 - 07:00
    val late = Instant.parse("2026-12-10T23:30:00Z").toEpochMilli()
    assertTrue(AlarmScheduleLogic.isInsideQuietHours(late, "UTC", true, "22:00", "07:00"))

    // 06:45 UTC is inside 22:00 - 07:00
    val morning = Instant.parse("2026-12-11T06:45:00Z").toEpochMilli()
    assertTrue(AlarmScheduleLogic.isInsideQuietHours(morning, "UTC", true, "22:00", "07:00"))

    // 08:00 UTC is outside 22:00 - 07:00
    val awake = Instant.parse("2026-12-11T08:00:00Z").toEpochMilli()
    assertFalse(AlarmScheduleLogic.isInsideQuietHours(awake, "UTC", true, "22:00", "07:00"))
  }

  @Test
  fun testBuildsDueOverdueMissedAlerts() {
    val now = Instant.parse("2026-12-10T10:00:00Z").toEpochMilli()
    val dosesJson = """
      [
        {
          "id": 42,
          "status": "upcoming",
          "scheduled_at": "2026-12-10T11:00:00Z",
          "scheduled_at_local": "2026-12-10T11:00:00+00:00",
          "profile_timezone": "UTC",
          "medication": {
            "name": "Metformin",
            "strength": "500 mg",
            "dose_quantity": 1,
            "dose_unit": "tablet",
            "meal_timing": "After food"
          }
        }
      ]
    """.trimIndent()
    val prefsJson = """
      {
        "enabled": true,
        "due_reminders": true,
        "overdue_reminders": true,
        "missed_reminders": true,
        "lead_minutes": 10,
        "quiet_hours_enabled": false
      }
    """.trimIndent()

    val (immediate, future) = AlarmScheduleLogic.buildScheduledAlerts(dosesJson, prefsJson, now)
    assertEquals(0, immediate.size)
    assertEquals(3, future.size)
    assertEquals("due", future[0].kind)
    assertEquals("Time for Metformin (500 mg)", future[0].title)
    assertTrue(future[0].body.contains("After food"))
    assertEquals(Instant.parse("2026-12-10T10:50:00Z").toEpochMilli(), future[0].triggerAtMillis)
    assertEquals("overdue", future[1].kind)
    assertEquals("missed", future[2].kind)
  }
}
