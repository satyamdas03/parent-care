package app.parentcare.tablet

import android.content.Context
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.util.Log

/** The app is in front, so it rings itself instead of posting a banner over
 *  the parent's buttons. Stops after a few seconds; the panel stays. */
object Chime {
    private var current: Ringtone? = null

    fun play(context: Context, seconds: Int = 5) {
        stop()
        Log.i("ParentCare", "chime")
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            val ringtone = RingtoneManager.getRingtone(context.applicationContext, uri) ?: return
            ringtone.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            current = ringtone
            ringtone.play()
            Handler(Looper.getMainLooper()).postDelayed({ stop() }, seconds * 1_000L)
        }
    }

    fun stop() {
        runCatching { current?.stop() }
        current = null
    }
}
