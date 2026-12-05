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
import java.time.ZoneId

object ReminderPlanner {
    private const val action = "app.medicationtracker.NEXT_REMINDER"
    private const val channel = "medication-reminders"
    private val mutex = Mutex()

    fun canNotify(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) && manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(channel)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun canScheduleExactly(context: Context): Boolean = Build.VERSION.SDK_INT < 31 ||
        context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    suspend fun refresh(context: Context, deliver: Boolean = false) = mutex.withLock {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val alarm = PendingIntent.getBroadcast(context, 1,
            Intent(context, ReminderReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val repository = TrackerRepository.get(context)
        val data = repository.read()
        if (!data.settings.remindersEnabled || !canNotify(context)) {
            alarms.cancel(alarm)
            return@withLock
        }

        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        val earliest = now.atZone(zone).toLocalDate().minusDays(1).toString()
        val sent = repository.reminded(earliest)
        val plan = planReminders(data, now, zone, sent, deliver)
        val trigger = plan.next?.toEpochMilli()
        if (trigger == null) {
            alarms.cancel(alarm)
        } else {
            // Scheduling this PendingIntent replaces the previous alarm.
            try {
                if (canScheduleExactly(context)) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, alarm)
                else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, alarm)
            } catch (_: SecurityException) {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, trigger, alarm)
            }
        }
        for (event in plan.due) {
            show(context, event)
            repository.claimReminder(event, earliest)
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
