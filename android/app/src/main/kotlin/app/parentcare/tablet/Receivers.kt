package app.parentcare.tablet

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.parentcare.core.Keys
import app.parentcare.core.ReminderKey
import java.time.LocalDate

private const val TAG = "ParentCare"

private fun sendRefresh(context: Context) {
    context.sendBroadcast(
        Intent(AlarmActions.REFRESH).setPackage(context.packageName),
    )
}

private fun reminderTitle(context: Context, reminderId: String): String {
    val reminder = AppGraph.plan().reminders.firstOrNull { it.id == reminderId }
    val label = reminder?.label ?: reminderId
    val resId = context.resources.getIdentifier(label, "string", context.packageName)
    return if (resId != 0) context.getString(resId) else label
}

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
                if (Notifications.enabled(context) || AppGraph.appVisible) {
                    service.markReminderShown(reminderId, date)
                }
                if (AppGraph.appVisible) {
                    if (!service.state().muted) Chime.play(context)
                } else {
                    postMedicine(context, reminderId, date)
                }
                AppGraph.scheduler.scheduleRepeat(reminderId, date, 1)
            }
            AlarmActions.REPEAT -> {
                val reminderId = intent.getStringExtra(Keys.REMINDER_ID) ?: return
                val date = intent.getStringExtra(Keys.LOCAL_DATE)?.let(LocalDate::parse) ?: return
                val attempt = intent.getStringExtra(AlarmActions.EXTRA_ATTEMPT)?.toIntOrNull() ?: 1
                val record = service.state().reminders[ReminderKey(reminderId, date)]
                if (record?.doneAt != null || record?.missedAs != null) return
                if (AppGraph.appVisible) {
                    if (!service.state().muted) Chime.play(context)
                } else {
                    postMedicine(context, reminderId, date)
                }
                AppGraph.scheduler.scheduleRepeat(reminderId, date, attempt + 1)
            }
            AlarmActions.QUESTION -> {
                // In front, the app itself shows the question; a banner would
                // cover the parent's own buttons.
                if (!AppGraph.appVisible) {
                    val manager = context.getSystemService(NotificationManager::class.java)
                    manager.notify(2, Notifications.question(context, service.state().muted))
                }
            }
        }
        // A running frame must repaint: no activity lifecycle event follows an alarm.
        sendRefresh(context)
        AppGraph.rearm()
        AppGraph.background { AppGraph.sync.pushEvents() }
    }

    private fun postMedicine(context: Context, reminderId: String, date: LocalDate) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(
            Notifications.id(reminderId),
            Notifications.medicine(
                context,
                reminderTitle(context, reminderId),
                reminderId,
                date,
                AppGraph.service.state().muted,
            ),
        )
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
        sendRefresh(context)
        AppGraph.background { AppGraph.sync.pushEvents() }
        Log.i(TAG, "done pressed for $reminderId $date")
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i(TAG, "boot/update received: ${intent.action}")
        runCatching { AppGraph.service.startIfNeeded() }
        runCatching { AppGraph.recoverOrphans() }
        runCatching { AppGraph.service.retryPendingDeletes(AppGraph.files) }
        runCatching { AppGraph.service.reconcile(AppGraph.plan()) }
        AppGraph.rearm()
        sendRefresh(context)
        AppGraph.background { AppGraph.sync.pushEvents() }
    }
}

class TimeChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i(TAG, "time changed: ${intent.action}")
        runCatching { AppGraph.service.reconcile(AppGraph.plan()) }
        AppGraph.rearm()
        sendRefresh(context)
    }
}
