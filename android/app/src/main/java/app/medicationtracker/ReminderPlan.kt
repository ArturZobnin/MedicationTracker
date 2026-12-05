package app.medicationtracker

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

internal data class ReminderPlan(val next: Instant?, val due: List<Event>)

internal fun planReminders(
    data: TrackerData,
    now: Instant,
    zone: ZoneId,
    sent: Set<String>,
    deliver: Boolean
): ReminderPlan {
    val yesterday = now.atZone(zone).toLocalDate().minusDays(1)
    val reminderLeadSeconds = data.settings.reminderLead * 60L
    val dates = data.schedules.filter { it.active }.flatMap { schedule ->
        val start = maxOf(yesterday, LocalDate.parse(schedule.startDate))
        (0L..9L).map(start::plusDays)
    }.toSortedSet()
    val candidates = dates.flatMap { Tracker.events(data, it) }
        .filter { it.record == null && it.id !in sent }
        .map { event ->
            val scheduledAt = LocalDate.parse(event.date).atTime(LocalTime.parse(event.time)).atZone(zone)
            event to scheduledAt.toInstant().minusSeconds(reminderLeadSeconds)
        }.sortedBy { it.second }
    val recent = now.minusSeconds(if (deliver) 7200 else 60)
    return ReminderPlan(
        next = candidates.firstOrNull { it.second > now }?.second,
        due = candidates.takeWhile { it.second <= now }.filter { it.second >= recent }.map { it.first }
    )
}
