package app.medicationtracker

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

object ReminderPlanner {
    private const val action = "app.medicationtracker.NEXT_REMINDER"
    private const val channel = "medication-reminders"
    private val mutex = Mutex()

    fun canNotify(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) && context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    fun canScheduleExactly(context: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
        context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    suspend fun refresh(context: Context, deliver: Boolean = false) = mutex.withLock {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val alarm = PendingIntent.getBroadcast(context, 1,
            Intent(context, ReminderReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        alarms.cancel(alarm)
        val repository = TrackerRepository.get(context)
        val data = repository.read()
        if (!data.settings.remindersEnabled || !canNotify(context)) return@withLock

        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val today = now.atZone(zone).toLocalDate()
        val earliest = today.minusDays(1).toString()
        val sent = repository.reminded(earliest)
        val dates = data.schedules.filter { it.active }.flatMap { schedule ->
            val start = maxOf(today.minusDays(1), LocalDate.parse(schedule.startDate))
            (0L..9L).map(start::plusDays)
        }.toSortedSet()
        val candidates = dates.flatMap { day -> Tracker.events(data, day) }
            .filter { event -> event.record == null && event.id !in sent }
            .map { event ->
                val at = LocalDate.parse(event.date).atTime(LocalTime.parse(event.time)).atZone(zone)
                    .toInstant().minusSeconds(data.settings.reminderLead * 60L)
                event to at
            }.sortedBy { it.second }

        val recent = now.minusSeconds(if (deliver) 7200 else 60)
        for ((event, at) in candidates) {
            if (at > now) break
            if (at >= recent && repository.claimReminder(event, earliest)) {
                show(context, event)
            }
        }
        val next = candidates.firstOrNull { it.second > now } ?: return@withLock
        val trigger = next.second.toEpochMilli()
        try {
            if (canScheduleExactly(context)) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, alarm)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, alarm)
        } catch (_: SecurityException) {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, alarm)
        }
    }

    private fun show(context: Context, event: Event) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, "Напоминания о приёме", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_medication).setContentTitle("Напоминание о приёме")
            .setContentText("${event.snapshot.name} · ${event.time}")
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true).build()
        manager.notify(event.id, 1, notification)
    }

    fun isReminder(intent: Intent) = intent.action == action
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                ReminderPlanner.refresh(context.applicationContext, deliver = ReminderPlanner.isReminder(intent))
            } catch (error: Exception) {
                android.util.Log.e("MedicationReminders", "Could not refresh reminders", error)
            } finally {
                result.finish()
            }
        }
    }
}
