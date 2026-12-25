package app.parentcare.tablet

import android.media.MediaPlayer
import java.io.File

class Player {
    private var player: MediaPlayer? = null

    fun play(file: File, onStarted: () -> Unit = {}, onFinished: () -> Unit = {}) {
        stop()
        val media = MediaPlayer()
        player = media
        try {
            media.setDataSource(file.absolutePath)
            media.setOnPreparedListener {
                it.start()
                onStarted()
            }
            media.setOnCompletionListener {
                onFinished()
                it.release()
                if (player === it) player = null
            }
            media.setOnErrorListener { failing, _, _ ->
                runCatching { failing.release() }
                if (player === failing) player = null
                onFinished()
                true
            }
            media.prepareAsync()
        } catch (_: Throwable) {
            runCatching { media.release() }
            if (player === media) player = null
            onFinished()
        }
    }

    fun stop() {
        player?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        player = null
    }
}
