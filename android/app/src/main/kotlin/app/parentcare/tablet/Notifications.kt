package app.parentcare.tablet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import app.parentcare.core.Keys
import java.time.LocalDate

object Notifications {
    const val CHANNEL_MEDICINE = "medicine"
    const val CHANNEL_MEDICINE_SILENT = "medicine_silent"
    const val CHANNEL_QUESTION = "question"
    const val CHANNEL_QUESTION_SILENT = "question_silent"

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        val audio = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_MEDICINE,
                context.getString(R.string.notif_channel_medicine),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                enableVibration(true)
                setSound(alarmSound, audio)
            },
        )
        // The parent pressed mute: the reminder still appears, silently.
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_MEDICINE_SILENT,
                context.getString(R.string.notif_channel_medicine_silent),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                enableVibration(false)
                setSound(null, null)
            },
        )
        val noticeSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_QUESTION,
                context.getString(R.string.notif_channel_question),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { setSound(noticeSound, audio) },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_QUESTION_SILENT,
                context.getString(R.string.notif_channel_question_silent),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { setSound(null, null) },
        )
    }

    fun enabled(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true

    fun id(reminderId: String): Int {
        var hash = 7
        for (c in reminderId) hash = (hash * 31 + c.code) and 0x3fffffff
        return 1000 + hash % 1000
    }

    fun medicine(
        context: Context,
        title: String,
        reminderId: String,
        localDate: LocalDate,
        silent: Boolean,
    ): Notification {
        val done = PendingIntent.getBroadcast(
            context,
            id(reminderId) * 10 + 1,
            Intent(context, DoneReceiver::class.java)
                .putExtra(Keys.REMINDER_ID, reminderId)
                .putExtra(Keys.LOCAL_DATE, localDate.toString()),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val open = openIntent(context, id(reminderId) * 10 + 2)
        val channel = if (silent) CHANNEL_MEDICINE_SILENT else CHANNEL_MEDICINE
        return Notification.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(context.getString(R.string.notif_medicine_text))
            .setCategory(Notification.CATEGORY_ALARM)
            .setPriority(Notification.PRIORITY_HIGH)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setAutoCancel(false)
            .setOngoing(false)
            .addAction(0, context.getString(R.string.notif_done), done)
            .build()
    }

    fun question(context: Context, silent: Boolean): Notification {
        val open = openIntent(context, 1900)
        val channel = if (silent) CHANNEL_QUESTION_SILENT else CHANNEL_QUESTION
        return Notification.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(context.getString(R.string.notif_question_title))
            .setContentText(context.getString(R.string.notif_question_text))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setPriority(Notification.PRIORITY_HIGH)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setAutoCancel(true)
            .build()
    }

    private fun openIntent(context: Context, code: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            code,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
