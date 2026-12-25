package app.parentcare.tablet

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.parentcare.core.Keys
import app.parentcare.core.ParentCareService
import app.parentcare.core.QuestionPlan
import app.parentcare.core.ReminderPlan
import app.parentcare.core.Schedule
import java.time.LocalDate

object AlarmActions {
    const val REMINDER = "app.parentcare.tablet.REMINDER"
    const val QUESTION = "app.parentcare.tablet.QUESTION"
    const val REPEAT = "app.parentcare.tablet.REPEAT"
    const val REFRESH = "app.parentcare.tablet.REFRESH"
    const val EXTRA_ATTEMPT = "attempt"
}

class AlarmScheduler(private val context: Context, private val service: ParentCareService) {
    private val manager = context.getSystemService(AlarmManager::class.java)

    fun rearm(plan: ReminderPlan, questionPlan: QuestionPlan) {
        val now = service.clock.now()
        val zone = service.clock.zone()
        cancelAll(plan)
        plan.reminders.forEachIndexed { index, reminder ->
            val at = Schedule.nextOccurrence(now, zone, reminder.time)
            val date = at.atZone(zone).toLocalDate()
            schedule(
                requestCode = REMINDER_BASE + index,
                action = AlarmActions.REMINDER,
                at = at,
                extras = mapOf(
                    Keys.REMINDER_ID to reminder.id,
                    Keys.LOCAL_DATE to date.toString(),
                    AlarmActions.EXTRA_ATTEMPT to "0",
                ),
            )
        }
        val questionAt = Schedule.nextQuestion(questionPlan, now, zone)
        schedule(REQUEST_QUESTION, AlarmActions.QUESTION, questionAt, emptyMap())
    }

    fun scheduleRepeat(reminderId: String, localDate: LocalDate, attempt: Int) {
        if (attempt > MAX_ATTEMPTS) return
        schedule(
            requestCode = REPEAT_BASE + attempt,
            action = AlarmActions.REPEAT,
            at = service.clock.now().plusSeconds(REPEAT_SECONDS),
            extras = mapOf(
                Keys.REMINDER_ID to reminderId,
                Keys.LOCAL_DATE to localDate.toString(),
                AlarmActions.EXTRA_ATTEMPT to attempt.toString(),
            ),
        )
    }

    fun cancelRepeats() {
        for (attempt in 1..MAX_ATTEMPTS) cancel(REPEAT_BASE + attempt, AlarmActions.REPEAT)
    }

    fun cancelAll(plan: ReminderPlan) {
        plan.reminders.indices.forEach { cancel(REMINDER_BASE + it, AlarmActions.REMINDER) }
        cancel(REQUEST_QUESTION, AlarmActions.QUESTION)
        // Repeats deliberately survive a re-arm; only Done cancels them.
    }

    private fun schedule(
        requestCode: Int,
        action: String,
        at: java.time.Instant,
        extras: Map<String, String>,
    ) {
        val intent = Intent(context, AlarmReceiver::class.java).setAction(action)
        extras.forEach { (key, value) -> intent.putExtra(key, value) }
        val operation = PendingIntent.getBroadcast(
            context, requestCode, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val show = PendingIntent.getActivity(
            context, requestCode,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // setAlarmClock fires in Doze and needs the exact-alarm permission,
        // which the manifest declares for both sides of API 33.
        manager.setAlarmClock(AlarmManager.AlarmClockInfo(at.toEpochMilli(), show), operation)
    }

    private fun cancel(requestCode: Int, action: String) {
        val intent = Intent(context, AlarmReceiver::class.java).setAction(action)
        val pending = PendingIntent.getBroadcast(
            context, requestCode, intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        manager.cancel(pending)
        pending.cancel()
    }

    companion object {
        const val REMINDER_BASE = 100
        const val REQUEST_QUESTION = 200
        const val REPEAT_BASE = 300
        const val MAX_ATTEMPTS = 2 // one initial sound plus two repeats: three in all
        const val REPEAT_SECONDS = 180L
    }
}
