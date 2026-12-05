package app.medicationtracker

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class ReminderPlanTest {
    private val day = LocalDate.parse("2026-12-05")
    private val utc = ZoneId.of("UTC")

    private fun course(time: String, lead: Int, start: LocalDate = day): TrackerData {
        val item = Tracker.newMedication("Тест", "Таблетки", "precise", "таблетки", 0.0)
        val data = Tracker.saveMedication(TrackerData(preferences = Preferences(remindersEnabled = true, reminderLead = lead)),
            item, 10.0)
        return Tracker.saveSchedule(data, null, item.id, "1", 1.0, listOf(time), (1..7).toList(), start.toString(), null)
    }

    @Test fun leadTimeCanCrossMidnight() {
        val data = course("00:05", 10)
        val plan = planReminders(data, Instant.parse("2026-12-04T23:54:30Z"), utc, emptySet(), false)
        assertEquals(Instant.parse("2026-12-04T23:55:00Z"), plan.next)
        assertTrue(plan.due.isEmpty())
    }

    @Test fun dueNotificationIsSkippedAfterConfirmationOrDelivery() {
        val data = course("08:00", 0)
        val event = Tracker.events(data, day).single()
        val now = Instant.parse("2026-12-05T08:01:01Z")
        assertEquals(listOf(event), planReminders(data, now, utc, emptySet(), true).due)
        assertTrue(planReminders(data, now, utc, emptySet(), false).due.isEmpty())
        assertTrue(planReminders(data, now, utc, setOf(event.id), true).due.isEmpty())
        assertTrue(planReminders(Tracker.confirm(data, event), now, utc, emptySet(), true).due.isEmpty())
        assertEquals(Instant.parse("2026-12-06T08:00:00Z"), planReminders(data, now, utc, emptySet(), true).next)
    }

    @Test fun planRecalculatesLocalScheduleInNewTimezone() {
        val data = course("08:00", 10, day.plusDays(15))
        val now = Instant.parse("2026-12-05T00:00:00Z")
        assertEquals(Instant.parse("2026-12-20T07:50:00Z"), planReminders(data, now, utc, emptySet(), false).next)
        assertEquals(Instant.parse("2026-12-20T04:50:00Z"),
            planReminders(data, now, ZoneId.of("Europe/Moscow"), emptySet(), false).next)
    }
}
