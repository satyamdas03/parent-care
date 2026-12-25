package app.parentcare.tablet

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.parentcare.core.Keys
import app.parentcare.core.MissedAs
import app.parentcare.core.ReminderKey
import java.time.LocalDate

private const val TAG = "ParentCare"

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        Notifications.ensureChannels(context)
        val service = AppGraph.service
        when (action) {
            AlarmActions.REMINDER -> {
                val reminderId = intent.getStringExtra(Keys.REMINDER_ID) ?: return
                val date = intent.getStringExtra(Keys.LOCAL_DATE)?.let(LocalDate::parse) ?: return
                // Only a reminder the parent could actually see counts as shown.
                if (Notifications.enabled(context)) {
                    service.markReminderShown(reminderId, date)
                }
                postMedicine(context, reminderId, date)
                AppGraph.scheduler.scheduleRepeat(reminderId, date, 1)
            }
            AlarmActions.REPEAT -> {
                val reminderId = intent.getStringExtra(Keys.REMINDER_ID) ?: return
                val date = intent.getStringExtra(Keys.LOCAL_DATE)?.let(LocalDate::parse) ?: return
                val attempt = intent.getStringExtra(AlarmActions.EXTRA_ATTEMPT)?.toIntOrNull() ?: 1
                val record = service.state().reminders[ReminderKey(reminderId, date)]
                if (record?.doneAt != null || record?.missedAs != null) return
                postMedicine(context, reminderId, date)
                AppGraph.scheduler.scheduleRepeat(reminderId, date, attempt + 1)
            }
            AlarmActions.QUESTION -> {
                val manager = context.getSystemService(NotificationManager::class.java)
                manager.notify(2, Notifications.question(context))
            }
        }
        AppGraph.rearm()
        AppGraph.background { AppGraph.sync.pushEvents() }
    }

    private fun postMedicine(context: Context, reminderId: String, date: LocalDate) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(Notifications.id(reminderId), Notifications.medicine(context, reminderId, date))
    }
}

class DoneReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val reminderId = intent.getStringExtra(Keys.REMINDER_ID) ?: return
        val date = intent.getStringExtra(Keys.LOCAL_DATE)?.let(LocalDate::parse) ?: return
        AppGraph.service.markReminderDone(reminderId, date)
        context.getSystemService(NotificationManager::class.java).cancel(Notifications.id(reminderId))
        AppGraph.scheduler.cancelRepeats()
        AppGraph.rearm()
        AppGraph.background { AppGraph.sync.pushEvents() }
        Log.i(TAG, "done pressed for $reminderId $date")
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i(TAG, "boot/update received: ${intent.action}")
        runCatching { AppGraph.recoverOrphans() }
        runCatching { AppGraph.service.reconcile(AppGraph.plan()) }
        AppGraph.rearm()
        AppGraph.background { AppGraph.sync.pushEvents() }
    }
}

class TimeChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i(TAG, "time changed: ${intent.action}")
        runCatching { AppGraph.service.reconcile(AppGraph.plan()) }
        AppGraph.rearm()
    }
}
